"""`python3 scripts/ci.py prepush [--list]` -- LOCAL-ONLY pre-push gate.

Nothing is pushed to GitHub until this gate is green. It fresh-clones the COMMITTED
HEAD of this repo into scratch/prepush/textify (gitignored) and, inside that clone,
runs every locally-runnable workflow step and then the unit test suite once
(scripts/run_tests.py). Remote CI stays build-only, so `prepush` must never appear in
a workflow file: the workflow-lint step fails if it does, and ci.py refuses `prepush`
under GitHub Actions.

Only committed state is checked (that is what a push sends): uncommitted tracked
changes are reported as PREPUSH-UNCOMMITTED lines and are not part of the run.
The clone uses core.autocrlf=false (the committed bytes exactly).

Steps are DERIVED from .github/workflows, never a hand-copied list. Every job is
enumerated; a job is excluded only by an EXCLUDED_JOBS entry stating why. Each
`run: python3 scripts/ci.py ...` line becomes a step; an `abi: [...]` matrix becomes
one step per ABI. `${{ needs.detect.outputs.tag }}` resolves to v<versionName>, which
is what detect outputs for a release.

The test guard in ci.py refuses every test command, so CI build paths can never run
tests. This module is the one sanctioned local path that does: it has its own
process launcher and ci.py only imports it for the `prepush` subcommand.

Local signing: the clone's signing/ is a symlink to this checkout's gitignored
signing/ (keystore.properties + keystore; secrets are never copied, and rmtree
removes only the link); local.properties (sdk.dir) is copied into the clone.

Output: scratch/prepush/logs/<step>.txt (last line `RC=<n>`) and
scratch/prepush/evidence.log (source/clone HEAD, derivation, one PREPUSH-STEP line
per step, PREPUSH-SUMMARY, last line `RC=<n>`), all written by this process. A green
run deletes the clone; a red run keeps it (PREPUSH-KEPT) for inspection.
`--list` derives from the WORKING TREE's workflows, prints the plan, and exits 1 if
the workflows mention prepush or hold an unclassified job.
"""
from __future__ import annotations

import datetime
import re
import shlex
import shutil
import subprocess
import sys
import time
from pathlib import Path

from ci import parse_version_name

REPO_ROOT = Path(__file__).resolve().parent.parent
WORK = REPO_ROOT / "scratch" / "prepush"
CLONE = WORK / "textify"
LOGS = WORK / "logs"
EVIDENCE = WORK / "evidence.log"
WORKFLOWS = Path(".github") / "workflows"
RUN_PREFIX = "python3 scripts/ci.py "

EXCLUDED_JOBS = {
    "detect": "needs a GitHub push event (github.event.before) and queries origin tags; "
              "builds nothing, its tag output is resolved to v<versionName>",
    "publish": "creates the tag and the GitHub Release (writes to GitHub); builds nothing",
}

_JOB_RE = re.compile(r"^  ([\w-]+):\s*$")
_RUN_RE = re.compile(r"^\s*(?:-\s+)?run:\s*(.*?)\s*$")
_ABI_MATRIX_RE = re.compile(r"^\s*abi:\s*\[([^\]]*)\]")


def workflow_files(wf_dir: Path) -> list[Path]:
    return sorted(wf_dir.glob("*.yml")) + sorted(wf_dir.glob("*.yaml"))


def workflow_hits(wf_dir: Path) -> list[str]:
    """Every `file:line` in a workflow that mentions prepush (must be empty)."""
    return [f"{wf.name}:{n}: {line.strip()}" for wf in workflow_files(wf_dir)
            for n, line in enumerate(wf.read_text(encoding="utf-8").splitlines(), start=1) if "prepush" in line]


def workflow_jobs(wf_dir: Path) -> list[tuple[str, str, list[str]]]:
    """[(workflow file, job id, job lines)] in file order."""
    jobs: list[tuple[str, str, list[str]]] = []
    for wf in workflow_files(wf_dir):
        in_jobs = False
        for line in wf.read_text(encoding="utf-8").splitlines():
            if line.startswith("jobs:"):
                in_jobs = True
                continue
            if in_jobs and line and not line.startswith((" ", "#")):
                in_jobs = False
            if not in_jobs:
                continue
            m = _JOB_RE.match(line)
            if m:
                jobs.append((wf.name, m.group(1), []))
            elif jobs and jobs[-1][0] == wf.name:
                jobs[-1][2].append(line)
    return jobs


def derive_plan(wf_dir: Path, tag: str) -> tuple[list[tuple[str, list[str]]], list[str], list[str]]:
    """(steps [(name, argv after scripts/ci.py)], derivation lines, errors)."""
    steps: list[tuple[str, list[str]]] = []
    derivation: list[str] = []
    errors: list[str] = []
    for wf_name, job, lines in workflow_jobs(wf_dir):
        label = f"{wf_name}:{job}"
        if job in EXCLUDED_JOBS:
            derivation.append(f"JOB {label} -> excluded: {EXCLUDED_JOBS[job]}")
            continue
        runs = [m.group(1) for m in map(_RUN_RE.match, lines) if m]
        if not runs:
            errors.append(f"{label}: no `run:` lines found; classify it in EXCLUDED_JOBS")
            continue
        abis = [a.strip() for m in map(_ABI_MATRIX_RE.match, lines) if m for a in m.group(1).split(",") if a.strip()]
        for abi in abis or [None]:
            for raw in runs:
                if "prepush" in raw:
                    errors.append(f"{label}: workflow invokes the local-only prepush gate: {raw!r}")
                    continue
                if not raw.startswith(RUN_PREFIX):
                    errors.append(f"{label}: run line is not `{RUN_PREFIX}...`: {raw!r}")
                    continue
                text = raw[len(RUN_PREFIX):].replace("${{ needs.detect.outputs.tag }}", tag)
                if abi is not None:
                    text = text.replace("${{ matrix.abi }}", abi)
                if "${{" in text:
                    errors.append(f"{label}: unresolvable expression in {raw!r}")
                    continue
                name = job if abi is None else f"{job}-{abi}"
                steps.append((name, shlex.split(text)))
                derivation.append(f"JOB {label}{'' if abi is None else f'[{abi}]'} -> step {name}: "
                                  f"scripts/ci.py {text}")
    return steps, derivation, errors


def version_tag(repo: Path) -> str:
    gradle = repo / "app" / "build.gradle.kts"
    version = parse_version_name(gradle.read_text(encoding="utf-8"))
    if version is None:
        raise RuntimeError(f'expected `versionName = "X.Y"` in {gradle}, found none')
    return f"v{version}"


def git(*args: str, cwd: Path = REPO_ROOT) -> str:
    r = subprocess.run(["git", *args], cwd=cwd, capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(f"`git {' '.join(args)}` in {cwd} exited {r.returncode}, expected 0: {r.stderr.strip()}")
    return r.stdout.strip()


def run_logged(argv: list[str], log: Path, cwd: Path) -> int:
    """The gate's only external-step launcher: stdout+stderr to [log], trailer `RC=<n>`."""
    with open(log, "w", encoding="utf-8") as f:
        f.write(f"$ {' '.join(argv)}\n")
        f.flush()
        rc = subprocess.run(argv, cwd=cwd, stdin=subprocess.DEVNULL, stdout=f, stderr=subprocess.STDOUT).returncode
        f.write(f"\nRC={rc}\n")
    return rc


def write_log(log: Path, body: str, rc: int) -> int:
    log.write_text(f"{body}\nRC={rc}\n", encoding="utf-8")
    return rc


def step_clone(log: Path) -> int:
    out = []
    try:
        head = git("rev-parse", "HEAD")
        if CLONE.exists():
            shutil.rmtree(CLONE)
        git("-c", "core.autocrlf=false", "clone", "--quiet", "--config", "core.autocrlf=false",
            str(REPO_ROOT), str(CLONE))
        clone_head = git("rev-parse", "HEAD", cwd=CLONE)
        out += [f"SOURCE-HEAD {head}", f"CLONE-HEAD {clone_head}"]
        if clone_head != head:
            raise RuntimeError("clone HEAD differs from source HEAD")
        local = REPO_ROOT / "local.properties"
        if not local.is_file():
            raise RuntimeError(f"expected {local} (sdk.dir) to copy into the clone, found none")
        shutil.copyfile(local, CLONE / "local.properties")
        out.append("COPIED local.properties")
        signing = REPO_ROOT / "signing"
        if not (signing / "keystore.properties").is_file():
            raise RuntimeError(f"expected {signing / 'keystore.properties'} to link into the clone, found none")
        (CLONE / "signing").symlink_to(signing, target_is_directory=True)
        out.append(f"LINKED signing -> {signing}")
        rc = 0
    except (OSError, RuntimeError) as exc:
        out.append(f"ERROR: {exc}")
        rc = 1
    return write_log(log, "\n".join(out), rc)


def step_workflow_lint(log: Path) -> int:
    wf_dir = CLONE / WORKFLOWS
    hits = workflow_hits(wf_dir)
    _, derivation, errors = derive_plan(wf_dir, version_tag(CLONE))
    body = [f"PREPUSH-IN-WORKFLOW {h}" for h in hits] + derivation + [f"UNCLASSIFIED {e}" for e in errors]
    return write_log(log, "\n".join(body), 1 if hits or errors else 0)


def main(argv: list[str]) -> int:
    if argv not in ([], ["--list"]):
        print(f"usage: python3 scripts/ci.py prepush [--list]; got {argv}", file=sys.stderr)
        return 2
    if argv == ["--list"]:
        wf_dir = REPO_ROOT / WORKFLOWS
        hits = workflow_hits(wf_dir)
        steps, derivation, errors = derive_plan(wf_dir, version_tag(REPO_ROOT))
        print(f"WORKFLOWS {wf_dir}")
        print("\n".join([*derivation, *(f"PREPUSH-IN-WORKFLOW {h}" for h in hits),
                         *(f"UNCLASSIFIED {e}" for e in errors)]))
        print("\n".join(f"STEP {n}" for n in ["clone", "workflow-lint", *(s for s, _ in steps), "tests"]))
        return 1 if hits or errors else 0

    WORK.mkdir(parents=True, exist_ok=True)
    if LOGS.exists():
        shutil.rmtree(LOGS)
    LOGS.mkdir()
    head = git("rev-parse", "HEAD")
    evidence = [f"STARTED {datetime.datetime.now().isoformat(timespec='seconds')}",
                f"SOURCE {REPO_ROOT} HEAD {head}", f"CLONE {CLONE}"]
    evidence += [f"PREPUSH-UNCOMMITTED {line} (not checked: only committed HEAD is)"
                 for line in git("status", "--porcelain", "--untracked-files=no").splitlines()]
    print("\n".join(evidence), flush=True)
    started = time.monotonic()
    failed = 0
    count = 0

    def record(name: str, fn) -> int:
        nonlocal failed, count
        t0 = time.monotonic()
        rc = fn(LOGS / f"{name}.txt")
        line = f"PREPUSH-STEP {name} RC={rc} elapsed={time.monotonic() - t0:.1f}s log={LOGS / f'{name}.txt'}"
        print(line, flush=True)
        evidence.append(line)
        failed += rc != 0
        count += 1
        return rc

    if record("clone", step_clone) == 0:
        # Derive from the FRESH clone's workflows: the committed plan, not the working tree's.
        steps, derivation, _ = derive_plan(CLONE / WORKFLOWS, version_tag(CLONE))
        evidence += derivation
        record("workflow-lint", step_workflow_lint)
        ci_py = str(CLONE / "scripts" / "ci.py")
        for name, tail in steps:
            record(name, lambda log, tail=tail: run_logged([sys.executable, ci_py, *tail], log, CLONE))
        record("tests", lambda log: run_logged([sys.executable, str(CLONE / "scripts" / "run_tests.py")], log, CLONE))
        tests_log = (LOGS / "tests.txt").read_text(encoding="utf-8", errors="replace").splitlines()
        evidence += [line for line in tests_log if line.startswith(("TOTAL:", "FAILED ", "OVER-", "WALL ", "ERROR"))]
    else:
        line = "PREPUSH-STEP workflow-lint, derived steps, tests RC=NOT-RUN (clone failed)"
        print(line)
        evidence.append(line)
        failed += 1

    rc = 1 if failed else 0
    summary = f"PREPUSH-SUMMARY steps={count} failed={failed} elapsed={time.monotonic() - started:.1f}s"
    print(summary)
    evidence += [summary, f"FINISHED {datetime.datetime.now().isoformat(timespec='seconds')}"]
    write_log(EVIDENCE, "\n".join(evidence), rc)
    if rc == 0:
        shutil.rmtree(CLONE)
        print(f"PREPUSH-CLEANUP removed {CLONE}")
    else:
        print(f"PREPUSH-KEPT {CLONE}")
    print(f"PREPUSH-EVIDENCE {EVIDENCE} RC={rc}")
    return rc
