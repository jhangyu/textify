#!/usr/bin/env python3
"""Write the GitHub Release body for a tag: docs/release-notes/<tag>.md plus a generated APK table.

    python3 scripts/release_notes.py --tag vX.Y.Z --out <file>

Format: docs/release-notes/FORMAT.md. Exit 0 on success, non-zero with expected/actual on any problem.
"""
import argparse
import re
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ci  # noqa: E402  (asset names and ABI list come from ci.py, the single source)

NOTES_DIR = ci.REPO_ROOT / "docs" / "release-notes"
TAG_PATTERN = re.compile(r"v\d+\.\d+\.\d+")
REQUIRED_HEADINGS = ("## Highlights", "## 版本重點")

ABI_LABEL = {
    "arm64-v8a": ("Most phones and tablets (64-bit ARM)", "大多數手機與平板（64 位元 ARM）"),
    "x86_64": ("Emulators and x86_64 devices", "模擬器與 x86_64 裝置"),
    ci.UNIVERSAL: ("Works on every supported device, larger file", "適用所有支援的裝置，檔案較大"),
}


def asset_table(version: str) -> str:
    rows = []
    for abi in [*ci.shipped_abis(), ci.UNIVERSAL]:
        en, zh = ABI_LABEL.get(abi, (abi, abi))
        rows.append(f"| `{ci.asset_name(version, abi)}` | {en} / {zh} |")
    return "\n".join(["## Downloads / 下載", "", "| APK | Device / 適用裝置 |", "|---|---|", *rows])


def build_body(tag: str) -> str:
    if not TAG_PATTERN.fullmatch(tag):
        raise ValueError(f"expected tag like v1.2.3, got {tag!r}")
    path = NOTES_DIR / f"{tag}.md"
    if not path.is_file():
        raise ValueError(f"expected release notes file {path.relative_to(ci.REPO_ROOT)}, found none")
    text = path.read_text(encoding="utf-8").strip()
    missing = [h for h in REQUIRED_HEADINGS if h not in text]
    if missing:
        raise ValueError(f"expected headings {list(REQUIRED_HEADINGS)} in {path.name}, missing {missing}")
    return f"{text}\n\n---\n\n{asset_table(tag[1:])}\n"


def main() -> int:
    p = argparse.ArgumentParser(description="Write the GitHub Release body for a tag.")
    p.add_argument("--tag", required=True, help="vX.Y.Z")
    p.add_argument("--out", required=True, type=Path, help="file to write the release body to")
    args = p.parse_args()
    try:
        body = build_body(args.tag)
    except ValueError as e:
        print(f"release_notes.py: {e}", file=sys.stderr)
        return 1
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(body, encoding="utf-8")
    print(f"wrote {args.out} ({len(body)} bytes) for {args.tag}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
