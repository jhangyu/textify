#!/usr/bin/env python3
"""Manual Hayai OCR parity check (not part of the suite, never committed).

    python3 scripts/manual/hayai_ocr/run.py --out <preds.jsonl> [--start 0 --count 100] [--repo <checkout>]
    python3 scripts/manual/hayai_ocr/run.py --out <preds.jsonl> --compare

Run mode copies HayaiParityCheck.kt into the checkout's unit-test tree, runs only that class with Gradle (JDK 17) on
crops [start, start+count) of the reference file, appends {"key", "pred"} lines to --out, and removes the copy again.
Compare mode prints the crops whose text differs from the reference, the match count, and both plain CERs
(edit distance / ground-truth characters, no normalisation) against the reference file's "gt".
Needs ~/.cache/textify-models/ocr-eval/hayai-v2.7/ (int4 prefill + decode, pos_embedding.npy, tokenizer.json) and
the reference file (default ~/.cache/textify-models/ocr-eval/hayai-ref-100.jsonl: key, image, pred, gt per line,
made by the official inference_onnx.py).
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
EVAL = Path.home() / ".cache/textify-models/ocr-eval"
p = argparse.ArgumentParser()
p.add_argument("--repo", type=Path, default=HERE.parents[2])
p.add_argument("--ref", type=Path, default=EVAL / "hayai-ref-100.jsonl")
p.add_argument("--model", type=Path, default=EVAL / "hayai-v2.7")
p.add_argument("--out", type=Path, required=True)
p.add_argument("--start", type=int, default=0)
p.add_argument("--count", type=int, default=100)
p.add_argument("--compare", action="store_true")
a = p.parse_args()


def edits(x: str, y: str) -> int:
    row = list(range(len(y) + 1))
    for i, cx in enumerate(x, 1):
        prev, row[0] = row[0], i
        for j, cy in enumerate(y, 1):
            prev, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, prev + (cx != cy))
    return row[-1]


if a.compare:
    ref = [json.loads(l) for l in a.ref.read_text(encoding="utf-8").splitlines() if l.strip()]
    got = {}
    for l in a.out.read_text(encoding="utf-8").splitlines():
        r = json.loads(l)
        if r["key"] in got:
            sys.exit(f"duplicate key {r['key']} in {a.out}")
        got[r["key"]] = r["pred"]
    missing = [r["key"] for r in ref if r["key"] not in got]
    if missing:
        sys.exit(f"{len(missing)} reference crops not in {a.out}, first: {missing[0]}")
    same = 0
    for r in ref:
        if got[r["key"]] == r["pred"]:
            same += 1
        else:
            print(f"DIFF {r['key']}: port={got[r['key']]!r} ref={r['pred']!r} gt={r['gt']!r}")
    chars = sum(len(r["gt"]) for r in ref)
    cer_port = sum(edits(got[r["key"]], r["gt"]) for r in ref) / chars * 100
    cer_ref = sum(edits(r["pred"], r["gt"]) for r in ref) / chars * 100
    print(f"SAME {same}/{len(ref)}")
    print(f"CER_PLAIN port={cer_port:.3f}% ref={cer_ref:.3f}% diff={cer_port - cer_ref:+.3f} points")
    sys.exit(0)

repo = a.repo.resolve()
sys.path.insert(0, str(repo / "scripts"))
sys.dont_write_bytecode = True
from ci import build_env  # noqa: E402

target = repo / "app/src/test/java/us/jhangy/textify/HayaiParityCheck.kt"
shutil.copyfile(HERE / "HayaiParityCheck.kt", target)
try:
    rc = subprocess.run(["./gradlew", ":app:testDebugUnitTest", "--rerun", "--tests", "us.jhangy.textify.HayaiParityCheck"],
                        cwd=repo, env={**os.environ, **build_env(True), "HAYAI_MODEL_DIR": str(a.model),
                                       "HAYAI_CHECK_REF": str(a.ref.resolve()), "HAYAI_CHECK_OUT": str(a.out.resolve()),
                                       "HAYAI_CHECK_START": str(a.start), "HAYAI_CHECK_COUNT": str(a.count)}).returncode
finally:
    target.unlink()
print(f"RC={rc}")
sys.exit(rc)
