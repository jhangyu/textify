#!/usr/bin/env python3
"""Builds Textify release APKs and publishes them to a GitHub release.

    python3 scripts/ci.py --abi <abi> [--tag vX.Y.Z]     # build one APK
    python3 scripts/ci.py                                # build every APK (each ABI + universal)
    python3 scripts/ci.py --publish --tag vX.Y.Z         # publish every APK from --dist (creates the tag at HEAD)
    python3 scripts/ci.py --detect-bump --before <sha>   # writes release=true|false and tag= to $GITHUB_OUTPUT
    python3 scripts/ci.py prepush [--list]               # LOCAL ONLY pre-push gate (scripts/prepush.py), never in a workflow

  --abi       arm64-v8a | x86_64 | universal (ABI list: `shippedAbis` in app/build.gradle.kts)
  --tag       release tag; must equal v<versionName in app/build.gradle.kts> (default: that version)
  --dist      APK directory (default build/ci-dist)
  --unsigned  allow an unsigned APK when no release keystore is configured (local checks only;
              publish refuses unsigned APKs, CI never passes this)

Release signing comes from env TEXTIFY_STORE_FILE (or TEXTIFY_KEYSTORE_BASE64, decoded to a temp file) /
TEXTIFY_STORE_PASSWORD / TEXTIFY_KEY_ALIAS / TEXTIFY_KEY_PASSWORD (CI secrets) or, locally, signing/keystore.properties. Password values are
never read here. The release body comes from `scripts/release_notes.py --tag --out`.

This script builds only: the guard below refuses any test command (exit 3).

Exit codes: 0 ok, 1 command/output/publish failure, 2 usage or version gate,
3 test guard. stdlib only; Python >= 3.9.
"""
from __future__ import annotations

import argparse
import atexit
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import NoReturn

if sys.version_info < (3, 9):
    sys.exit(f"ci.py: expected Python >= 3.9, got {sys.version_info[0]}.{sys.version_info[1]}")

# ---- Test guard: CI builds only, no test may run from this script. ----
TEST_GUARD_EXIT = 3
TEST_PATHS = re.compile(r"run_tests\.py|pytest|unittest|androidTest|(^|[\s/\\])src[/\\]test[/\\]")
# A gradle task word: test, check, build (it runs check), verify, lint*, connected*, *Test*, or --tests.
GRADLE_TEST_TASK = re.compile(r"^(:?[\w-]+:)*(test|check|build|verify|lint|connected|androidTest)|Test($|[A-Z])|^--tests?$",
                              re.IGNORECASE)
GRADLE_RUNNERS = {"gradlew", "gradle"}


def is_test_command(line: str) -> bool:
    """Checks every shell segment, so commands nested in shell strings count too."""
    if TEST_PATHS.search(line):
        return True
    for segment in re.split(r"[;&|\n]", line):
        words = [re.sub(r"\.(bat|exe)$", "", re.split(r"[/\\]", w)[-1]) for w in re.findall(r"[^\s'\"]+", segment)]
        for i, word in enumerate(words):
            if word.lower() == "ctest":
                return True
            if word.lower() in GRADLE_RUNNERS and any(GRADLE_TEST_TASK.search(w) for w in words[i + 1:]
                                                       if not w.startswith("-P") and not w.startswith("-D")):
                return True
    return False


def _self_scan() -> None:
    """The process call in run() must stay the only process entry: the module
    name may appear only in its import and that call (no alias, no second call)."""
    src = Path(__file__).read_text(encoding="utf-8")
    calls = src.count("sub" + "process") - 1
    banned = [t for t in ("os." + "system", "os." + "popen",
                          "os." + "exec", "os." + "spawn", "posix" + "_spawn", "pty" + ".")
              if t in src]
    if calls != 1 or banned:
        print(f"test guard: expected exactly 1 process call site and no other process API, "
              f"got {calls} call sites and {banned} in {__file__}", file=sys.stderr)
        sys.exit(TEST_GUARD_EXIT)


def run(argv: list[str], *, capture: bool = False, check: bool = True,
        env: dict[str, str] | None = None):
    """The only process launcher. Rejects test commands, fails loudly on non-zero."""
    line = " ".join(argv)
    if is_test_command(line):
        print(f"test guard: refused `{line}` (CI script builds only, no tests)", file=sys.stderr)
        sys.exit(TEST_GUARD_EXIT)
    exe = shutil.which(argv[0]) if os.sep not in argv[0] else argv[0]
    if exe is None or not os.access(exe, os.X_OK):
        die(f"expected executable `{argv[0]}`, not found (needed for `{line}`)")
    print(f"+ {line}", flush=True)
    with open(os.devnull, "rb") as fin:
        res = subprocess.run([exe, *argv[1:]], cwd=REPO_ROOT, stdin=fin, text=True,
                             capture_output=capture,
                             env=None if env is None else {**os.environ, **env})
    if check and res.returncode != 0:
        detail = f"\n{res.stdout}{res.stderr}" if capture else ""
        die(f"`{line}` exited {res.returncode}, expected 0{detail}")
    return res


# ---- Everything below goes through run(). ----
REPO_ROOT = Path(__file__).resolve().parent.parent
GRADLE_FILE = REPO_ROOT / "app" / "build.gradle.kts"
APK_DIR = REPO_ROOT / "app" / "build" / "outputs" / "apk" / "release"
DIST = REPO_ROOT / "build" / "ci-dist"
UNIVERSAL = "universal"
SIGNING_ENV_KEYS = ("TEXTIFY_STORE_FILE", "TEXTIFY_STORE_PASSWORD", "TEXTIFY_KEY_ALIAS", "TEXTIFY_KEY_PASSWORD")
SIGNING_PROPS = REPO_ROOT / "signing" / "keystore.properties"
SECRET_SUFFIXES = (".jks", ".keystore", ".env")
FALLBACK_JDK = Path("/opt/homebrew/opt/openjdk@17")
JDK_VERSION = re.compile(r'version "(17|21)[."]')


def die(msg: str, code: int = 1) -> NoReturn:
    print(f"ci.py: {msg}", file=sys.stderr)
    sys.exit(code)


def gradle_text() -> str:
    return GRADLE_FILE.read_text(encoding="utf-8")


def parse_version_name(text: str) -> str | None:
    m = re.search(r'^\s*versionName\s*=\s*"([^"]+)"\s*$', text, re.M)
    return m.group(1) if m else None


def version_name() -> str:
    version = parse_version_name(gradle_text())
    if version is None:
        die(f'version gate: expected `versionName = "X.Y"` in {GRADLE_FILE.name}, found none', 2)
    return version


def detect_bump(before: str) -> None:
    """release=true when versionName changed since <before> (all zeros = first push) and tag v<versionName> is absent."""
    version = version_name()
    tag = f"v{version}"
    if set(before) <= {"0"}:
        changed = True
    else:
        if run(["git", "cat-file", "-e", f"{before}^{{commit}}"], check=False).returncode != 0:
            die(f"detect-bump: expected commit {before} to exist locally (fetch-depth too small?), not found")
        old = parse_version_name(run(["git", "show", f"{before}:app/{GRADLE_FILE.name}"], capture=True).stdout)
        if old is None:
            die(f"detect-bump: expected versionName in {GRADLE_FILE.name} at {before}, found none")
        changed = old != version
    local = run(["git", "tag", "--list", tag], capture=True).stdout.strip()
    remote = run(["git", "ls-remote", "--tags", "origin", f"refs/tags/{tag}"], capture=True).stdout.strip()
    release = changed and not local and not remote
    print(f"detect-bump: before={before} version={version} changed={changed} "
          f"tag_exists={bool(local or remote)} release={release}")
    lines = f"release={str(release).lower()}\ntag={tag}\n"
    out = os.environ.get("GITHUB_OUTPUT")
    if out is None:
        print(lines, end="")
    else:
        with open(out, "a", encoding="utf-8") as f:
            f.write(lines)


def decode_keystore() -> None:
    """CI secrets cannot hold a file: decode TEXTIFY_KEYSTORE_BASE64 to a temp file and point TEXTIFY_STORE_FILE at it."""
    b64 = os.environ.get("TEXTIFY_KEYSTORE_BASE64")
    if not b64 or os.environ.get("TEXTIFY_STORE_FILE"):
        return
    fd, path = tempfile.mkstemp(suffix=".jks", dir=os.environ.get("RUNNER_TEMP"))
    atexit.register(os.unlink, path)
    with os.fdopen(fd, "wb") as f:
        f.write(base64.b64decode(b64, validate=True))
    os.environ["TEXTIFY_STORE_FILE"] = path


def shipped_abis() -> list[str]:
    m = re.search(r"^val shippedAbis = listOf\(([^)]*)\)", gradle_text(), re.M)
    abis = re.findall(r'"([^"]+)"', m.group(1)) if m else []
    if not abis:
        die(f"expected `val shippedAbis = listOf(...)` in {GRADLE_FILE.name}, found none", 2)
    return abis


def asset_name(version: str, abi: str, *, signed: bool = True) -> str:
    return f"textify-{version}-{abi}{'' if signed else '-unsigned'}.apk"


def signing_configured() -> bool:
    """True when a release keystore file exists. Only key names and the path are inspected."""
    store = os.environ.get("TEXTIFY_STORE_FILE")
    if store is None and SIGNING_PROPS.is_file():
        m = re.search(r"^TEXTIFY_STORE_FILE=(.*)$", SIGNING_PROPS.read_text(encoding="utf-8"), re.M)
        store = m.group(1).strip() if m else None
    return bool(store) and (REPO_ROOT / Path(store).expanduser()).is_file()


def build_env(signed: bool) -> dict[str, str]:
    """JDK 17/21 for Gradle (newer default JDKs break it); blank signing env = unsigned build."""
    env: dict[str, str] = {}
    home = os.environ.get("JAVA_HOME", "")
    java = Path(home) / "bin" / "java"
    if not (home and JDK_VERSION.search(run([str(java), "-version"], capture=True, check=False).stderr
                                        if java.is_file() else "")):
        if not (FALLBACK_JDK / "bin" / "java").is_file():
            die(f"expected JAVA_HOME at JDK 17 or 21, got {home or 'unset'} (fallback {FALLBACK_JDK} missing)")
        env["JAVA_HOME"] = str(FALLBACK_JDK)
    if not signed:
        env.update({k: "" for k in SIGNING_ENV_KEYS})
    return env


def check_apk(apk: Path, abi: str, abis: list[str]) -> None:
    """The APK must carry exactly the expected native ABIs and no secret files."""
    expected = set(abis if abi == UNIVERSAL else [abi])
    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
    got = {n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2}
    if got != expected:
        die(f"expected lib/ ABIs {sorted(expected)} in {apk.name}, got {sorted(got)}")
    bad = [n for n in names if n.endswith(SECRET_SUFFIXES) and not n.startswith("lib/")]
    if bad:
        die(f"secret check: expected no {SECRET_SUFFIXES} files in {apk.name}, got {bad}")


def build(version: str, abi: str, abis: list[str], dist: Path, unsigned_ok: bool) -> Path:
    """Build one APK with Gradle and copy it into dist/."""
    signed = signing_configured()
    if not signed and not unsigned_ok:
        die("expected a release keystore (env TEXTIFY_STORE_FILE or signing/keystore.properties pointing at "
            "an existing file), got none; pass --unsigned for a local unsigned build")
    if APK_DIR.exists():
        shutil.rmtree(APK_DIR)
    run(["./gradlew", "assembleRelease", f"-Ptextify.abi={abi}"], env=build_env(signed))
    # Gradle names: app-<abi>-release[-unsigned].apk, or app-release[-unsigned].apk for universal.
    stem = "app-release" if abi == UNIVERSAL else f"app-{abi}-release"
    product = APK_DIR / f"{stem}{'' if signed else '-unsigned'}.apk"
    if not product.is_file():
        die(f"expected {product.relative_to(REPO_ROOT)} after assembleRelease, found {sorted(p.name for p in APK_DIR.glob('*'))}")
    check_apk(product, abi, abis)
    dist.mkdir(parents=True, exist_ok=True)
    asset = dist / asset_name(version, abi, signed=signed)
    shutil.copyfile(product, asset)
    print(f"asset: {asset.name} ({asset.stat().st_size} bytes)")
    return asset


def publish(tag: str, version: str, abis: list[str], dist: Path) -> None:
    """Create or update release <tag> (not draft) with one signed APK per ABI plus universal."""
    assets = [dist / asset_name(version, a) for a in [*abis, UNIVERSAL]]
    missing = [a.name for a in assets if not a.is_file()]
    if missing:
        die(f"publish: expected all {len(assets)} signed assets in {dist.name}/, missing {missing}")
    notes = dist / "release-notes.md"
    run([sys.executable, "scripts/release_notes.py", "--tag", tag, "--out", str(notes)])
    files = [str(a) for a in assets]
    view = run(["gh", "release", "view", tag], capture=True, check=False)
    if view.returncode == 0:
        run(["gh", "release", "upload", tag, *files, "--clobber"])
        run(["gh", "release", "edit", tag, "--notes-file", str(notes)])
    elif "release not found" in view.stderr:
        head = run(["git", "rev-parse", "HEAD"], capture=True).stdout.strip()
        run(["gh", "release", "create", tag, *files, "--target", head,
             "--title", f"Textify {version}", "--notes-file", str(notes)])
    else:
        die(f"publish: `gh release view {tag}` exited {view.returncode}, expected 0 or `release not found`:\n{view.stderr}")
    info = json.loads(run(["gh", "release", "view", tag, "--json", "isDraft,tagName,assets"], capture=True).stdout)
    absent = sorted({a.name for a in assets} - {a["name"] for a in info["assets"]})
    if info["isDraft"] or info["tagName"] != tag or absent:
        die(f"publish: expected release {tag} published (not draft) with all assets, got "
            f"isDraft={info['isDraft']} tagName={info['tagName']} missing={absent}")
    print(f"published {tag}: {sorted(a.name for a in assets)}")


def main() -> int:
    _self_scan()
    if sys.argv[1:2] == ["prepush"]:
        # LOCAL ONLY: the one sanctioned path that runs tests (own launcher in prepush.py, see its docstring).
        if os.environ.get("GITHUB_ACTIONS"):
            die("prepush: expected a local run, got GITHUB_ACTIONS set (CI builds only, never runs the gate)", 2)
        sys.dont_write_bytecode = True  # no scripts/__pycache__ in the checkout
        import prepush
        return prepush.main(sys.argv[2:])
    abis = shipped_abis()
    p = argparse.ArgumentParser(description="Build Textify release APKs and publish them to GitHub.")
    p.add_argument("--abi", choices=[*abis, UNIVERSAL], help="build only this APK (default: every ABI + universal)")
    p.add_argument("--publish", action="store_true", help="publish every APK from --dist to release --tag")
    p.add_argument("--detect-bump", action="store_true", help="write release=/tag= to $GITHUB_OUTPUT (needs --before)")
    p.add_argument("--before", help="commit sha before the push, for --detect-bump (all zeros = new branch)")
    p.add_argument("--tag", help="vX.Y.Z, must equal v<versionName in app/build.gradle.kts>")
    p.add_argument("--dist", type=Path, default=DIST, help="APK directory (default build/ci-dist)")
    p.add_argument("--unsigned", action="store_true", help="allow an unsigned APK when no keystore is configured")
    args = p.parse_args()

    version = version_name()
    if args.tag is not None and args.tag != f"v{version}":
        die(f"version gate: expected --tag v{version} ({GRADLE_FILE.name} versionName), got {args.tag!r}", 2)
    dist = args.dist.resolve()

    if args.detect_bump:
        if args.before is None:
            die("--detect-bump: expected --before <sha>, got none", 2)
        detect_bump(args.before)
        return 0
    decode_keystore()
    if args.publish:
        if args.tag is None or args.abi is not None or args.unsigned:
            die(f"--publish: expected --tag and no --abi/--unsigned, got tag={args.tag} abi={args.abi} "
                f"unsigned={args.unsigned}", 2)
        publish(args.tag, version, abis, dist)
        return 0
    targets = (args.abi,) if args.abi else (*abis, UNIVERSAL)
    assets = [build(version, t, abis, dist, args.unsigned) for t in targets]
    print("ASSETS:")
    print("\n".join(a.name for a in assets))
    return 0


if __name__ == "__main__":
    sys.exit(main())
