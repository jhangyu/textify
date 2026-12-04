# Manual manga-ocr model check

These are the two real-inference tests taken out of the unit suite, `realPageBubblesRead` and `readAfterCloseRunsNoInference`. They need a 117 MB model and a real page, so they cannot be hermetic or finish in 1 s.

Before you run the check:

1. Put the model in `~/.cache/textify-models/manga/big/`. The app downloads it the first time it scans a manga page.
2. Fill the `data/` folder with these files:
   - `page.jpg`: a screenshot of the page.
   - `symbols.txt`: the on-device ML Kit capture of `page.jpg`, in the format the old probe used (`LINE ... syms=[字[l,t][r,b], ...]`).
   - `merged_after.txt`: the on-device ML Kit capture of `page.jpg` (`[l,t][r,b] vertical=... text=a|b`).
   - `expected.txt`: one expected bubble text per line. Separate alternatives with ` || `.

To run the check:

    python3 scripts/manual/manga_ocr/run.py

`run.py` copies `MangaOcrModelCheck.kt` into `app/src/test`, runs only that class (JDK 17), and then removes the copy. The last line of the output is `RC=<n>`.

Without the model, both tests fail with `model file missing` (wiring verified 2026-12-04).

