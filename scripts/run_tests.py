#!/usr/bin/env python3
"""Textify unit test entry point: the JVM unit tests (app/src/test) in one Gradle run.

    python3 scripts/run_tests.py

CI runs no tests (scripts/ci.py refuses them), so this script is the one suite-level
test gate; `scripts/ci.py prepush` runs it in a fresh clone of the committed HEAD.
It enforces the test policy mechanically:

  * a sleep-like word or real-clock read under app/src/test exits 1 before anything runs
    (SLEEP_PATTERNS)
  * any single test above PER_TEST_LIMIT_S, or the timed Gradle test run above
    SUITE_BUDGET_S, exits 1; the slowest SLOWEST_LISTED tests are always listed
  * the TOTAL line prints the skip count; no JUnit report at all is a failure

Compilation runs first as an untimed SETUP step, so the suite budget measures the
test task (Gradle configuration + test JVM), not the Kotlin compile of a cold clone.

Final stdout line: `TOTAL: <X> passed, <Y> failed, <S> skipped, RC=<Z>`.
stdlib only; Python >= 3.9.
"""
from __future__ import annotations

import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "scripts"))
sys.dont_write_bytecode = True  # no scripts/__pycache__ in the checkout

from ci import build_env  # noqa: E402  (path bootstrap must precede import)

SUITE_BUDGET_S = 40.0      # timed test run (global test policy)
PER_TEST_LIMIT_S = 1.0     # one test case
SLOWEST_LISTED = 10

TEST_DIR = REPO_ROOT / "app" / "src" / "test"
RESULTS_DIR = REPO_ROOT / "app" / "build" / "test-results" / "testDebugUnitTest"
SETUP_TASK = ":app:compileDebugUnitTestKotlin"
TEST_TASK = ":app:testDebugUnitTest"

# A real-time wait or poll in a test substitutes time for state; a real-clock read makes it non-hermetic.
SLEEP_PATTERNS = [
    re.compile(r"sleep", re.IGNORECASE),
    re.compile(r"\bdelay\("),
    re.compile(r"currentTimeMillis|nanoTime|\b(?:Instant|LocalDateTime|LocalDate|ZonedDateTime)\.now\b"),
]


def sleep_word_violations() -> list[str]:
    """`path:line: text` for every sleep-like hit in files git does not ignore under app/src/test."""
    listing = subprocess.run(["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--", "."],
                             cwd=TEST_DIR, capture_output=True, text=True)
    if listing.returncode != 0:
        raise RuntimeError(f"git ls-files in {TEST_DIR} exited {listing.returncode}, expected 0: {listing.stderr.strip()}")
    hits = []
    for rel in sorted(set(listing.stdout.split("\0")) - {""}):
        path = TEST_DIR / rel
        if not path.is_file():
            continue
        for n, line in enumerate(path.read_text(encoding="utf-8", errors="replace").splitlines(), start=1):
            if any(p.search(line) for p in SLEEP_PATTERNS):
                hits.append(f"{path.relative_to(REPO_ROOT).as_posix()}:{n}: {line.strip()}")
    return hits


def gradle(task: str, *extra: str) -> int:
    argv = ["./gradlew", task, *extra]
    print(f"+ {' '.join(argv)}", flush=True)
    return subprocess.run(argv, cwd=REPO_ROOT, stdin=subprocess.DEVNULL, env={**os.environ, **build_env(True)}).returncode


def results() -> list[tuple[str, float, str]]:
    """[(Class.test, seconds, pass|fail|skip)] from the JUnit XML reports."""
    out = []
    for report in sorted(RESULTS_DIR.glob("TEST-*.xml")):
        for case in ET.parse(report).getroot().iter("testcase"):
            name = f"{case.get('classname', '?').rsplit('.', 1)[-1]}.{case.get('name')}"
            if case.find("failure") is not None or case.find("error") is not None:
                outcome = "fail"
            elif case.find("skipped") is not None:
                outcome = "skip"
            else:
                outcome = "pass"
            out.append((name, float(case.get("time", "0")), outcome))
    return out


def main() -> int:
    hits = sleep_word_violations()
    if hits:
        print(f"ERROR: {len(hits)} sleep-like word(s) under {TEST_DIR.relative_to(REPO_ROOT)} (time is not state):")
        print("\n".join(hits))
        print("TOTAL: 0 passed, 0 failed, 0 skipped, RC=1")
        return 1
    setup_rc = gradle(SETUP_TASK, "-Ptextify.keepBuild")  # else the post-build cleanup wipes the compile
    if setup_rc != 0:
        print(f"SETUP {SETUP_TASK} exited {setup_rc}, expected 0")
        print("TOTAL: 0 passed, 0 failed, 0 skipped, RC=1")
        return 1
    if RESULTS_DIR.exists():
        shutil.rmtree(RESULTS_DIR)
    started = time.monotonic()
    test_rc = gradle(TEST_TASK, "--rerun")
    wall = time.monotonic() - started

    cases = results()
    passed = sum(o == "pass" for _, _, o in cases)
    failed = sum(o == "fail" for _, _, o in cases)
    skipped = sum(o == "skip" for _, _, o in cases)
    for name, _, outcome in cases:
        if outcome == "fail":
            print(f"FAILED {name}")
    print(f"SLOWEST {SLOWEST_LISTED} tests:")
    for name, seconds, _ in sorted(cases, key=lambda c: -c[1])[:SLOWEST_LISTED]:
        print(f"  {seconds:6.3f}s  {name}")
    over = [(n, s) for n, s, _ in cases if s > PER_TEST_LIMIT_S]
    for name, seconds in over:
        print(f"OVER-LIMIT {name}: {seconds:.3f}s > {PER_TEST_LIMIT_S:.1f}s")
    print(f"WALL {wall:.1f}s (budget {SUITE_BUDGET_S:.0f}s)")
    if wall > SUITE_BUDGET_S:
        print(f"OVER-BUDGET: {wall:.1f}s > {SUITE_BUDGET_S:.0f}s")
    if not cases:
        print(f"ERROR: expected JUnit reports in {RESULTS_DIR.relative_to(REPO_ROOT)}, found none (gradle RC={test_rc})")
    rc = 1 if (test_rc != 0 or failed or over or wall > SUITE_BUDGET_S or not cases) else 0
    print(f"TOTAL: {passed} passed, {failed} failed, {skipped} skipped, RC={rc}")
    return rc


if __name__ == "__main__":
    sys.exit(main())
