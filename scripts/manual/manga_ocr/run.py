#!/usr/bin/env python3
"""Manual manga-ocr model check (not part of the suite, never committed).

    python3 scripts/manual/manga_ocr/run.py [--repo <checkout>]

Copies MangaOcrModelCheck.kt into the checkout's unit-test tree, runs only that class with Gradle (JDK 17), and
removes the copy again. Needs:
  ~/.cache/textify-models/manga/big/{encoder_model_int8.onnx,decoder_model_int8.onnx,vocab.txt}
  scripts/manual/manga_ocr/data/{page.jpg,symbols.txt,merged_after.txt,expected.txt}
"""
import argparse
import os
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
p = argparse.ArgumentParser()
p.add_argument("--repo", type=Path, default=HERE.parents[2])
repo = p.parse_args().repo.resolve()
sys.path.insert(0, str(repo / "scripts"))
sys.dont_write_bytecode = True
from ci import build_env  # noqa: E402

target = repo / "app/src/test/java/us/jhangy/textify/MangaOcrModelCheck.kt"
shutil.copyfile(HERE / "MangaOcrModelCheck.kt", target)
try:
    rc = subprocess.run(["./gradlew", ":app:testDebugUnitTest", "--rerun", "--tests", "us.jhangy.textify.MangaOcrModelCheck"],
                        cwd=repo, env={**os.environ, **build_env(True), "MANGA_CHECK_DATA": str(HERE / "data")}).returncode
finally:
    target.unlink()
print(f"RC={rc}")
sys.exit(rc)
