# Textify

*[繁體中文版本 / Traditional Chinese](README.zh-TW.md)*

Textify is a vendor-independent on-screen text extraction app for Android 8+ — tap a
floating bubble, and every paragraph on the current screen becomes a pill you can copy or
translate, with on-device OCR and no root, system UID, or vendor framework.
<!-- evidence: app/build.gradle.kts:31 minSdk = 26; AndroidManifest.xml:4 SYSTEM_ALERT_WINDOW, :57 foregroundServiceType mediaProjection -->

![Onboarding](docs/images/onboarding.webp)

*First-run onboarding with the looping demo*

![Capture session](docs/images/session_pills.webp)

*A frozen screenshot with recognised paragraphs as pills*

![Translation mode](docs/images/translation_mode.webp)

*Translation mode: every paragraph replaced in place*

![OCR language settings](docs/images/settings_ocr.webp)

*OCR language settings*

![Translation model settings](docs/images/settings_translation.webp)

*Translation model and target language settings*

### Key Features

- **Works on any Android 8+ device.** The screen is captured through MediaProjection and
  read by Google ML Kit text recognition — no root and no vendor framework.
  <!-- evidence: app/build.gradle.kts:31; Ocr.kt:12-14 ML Kit Chinese/Japanese/Korean recognizers -->
- **One-tap floating bubble.** A draggable bubble stays on screen; tapping it freezes the
  current frame, and dragging it onto the bottom target stops the service.
- **Paragraph pills.** Tap a pill to copy a paragraph, or long-press for partial selection
  with the system copy menu.
- **Multi-language OCR, fully offline.** Traditional and Simplified Chinese, Japanese and
  Korean, all with Latin/English. Selected models run in parallel and overlapping
  paragraphs are merged by confidence.
  <!-- evidence: OcrMerge.kt:198 IOU_LIMIT = 0.5f, :204 doc comment -->
- **Manga-friendly Japanese.** Paragraphs that look like manga bubbles are re-read by
  Hayai OCR so multi-column vertical text keeps its reading order.
  <!-- evidence: HayaiOcr.kt; Ocr.kt:34 -->
- **On-device translation.** An on-device LLM (LiteRT-LM, GPU backend) translates every
  paragraph in place, plus OpenCC for Traditional Chinese output.
  <!-- evidence: Llm.kt:80 Backend.GPU(); OpenCc.kt:6 s2twp -->
- **Pick your translation model.** Settings lists downloadable translation models side by
  side; tap one to make it the active translator.
  <!-- evidence: LlmModels.kt MODELS list -->

---

## How it works

1. Launching Textify opens `MainActivity`, which only routes: if the bubble is already
   running it opens `SettingsActivity`; if the "display over other apps" permission is
   missing it shows a one-screen onboarding with a looping demo and a shortcut to that
   system setting; otherwise it asks for screen-capture consent. On consent
   `CaptureService` starts and the app closes; without consent it closes with a toast.
2. `CaptureService` (foreground, type `mediaProjection`) keeps one VirtualDisplay +
   ImageReader for its whole lifetime and shows a draggable bubble. Tapping the
   bubble fades it out, takes the latest frame and opens `SessionActivity`.
   Dragging the bubble onto the bottom target ends the service.
3. `SessionActivity` freezes the screen: the screenshot is shown 1:1 under hidden
   system bars with an edge glow while OCR runs, then every recognised paragraph
   becomes a pill. Tap a pill to copy the paragraph (in translation mode a tap copies
   the translation, and a truncated box opens a bottom panel with original and
   translation instead); long-press for partial selection with the system copy menu.
   X or back closes the session and the bubble returns. The settings button next to X
   closes the session and opens `SettingsActivity`.
4. `SettingsActivity` shows the overlay-permission state (with a shortcut to the system
   setting), the OCR language selection and the translation settings. The bubble stays
   hidden while it is open and returns when you leave it. Changes apply from the next
   capture.

## OCR languages

Multi-select, at least one: Chinese (Traditional and Simplified), Japanese, Korean —
chosen in Settings. Every model also reads Latin/English. All selected models run in
parallel on the same screenshot; where two paragraphs overlap (IoU > 0.5) the
higher-confidence one is kept (`OcrMerge.kt`). OCR runs fully offline. See `Ocr.kt`.

Japanese paragraphs that look like manga bubbles (kana, vertical or short lines) are
re-read from a crop by Hayai OCR (v2.7 Supernova int4 ONNX, ~176 MB, run with
onnxruntime-android; model card Apache-2.0, some training datasets CC BY-NC-SA 4.0) so
multi-column vertical text keeps its reading order; without the model, or on failure,
ML Kit's text stays. The 4 model files (prefill, decode, position embedding, tokenizer;
pinned Hugging Face revision) download on first use and are listed in Settings under the
OCR languages.

## Translation

The translate button next to the settings button (shown once OCR found text) replaces
every paragraph in place with its translation into the target language chosen in
Settings (default 繁體中文); press it again for the original. Each paragraph's language
is detected on device (ML Kit language identification). Chinese paragraphs with target
繁體中文 only go through OpenCC (s2twp); other languages go through the active
on-device LLM (plus OpenCC for 繁體中文).

### Translation models

Settings lists three downloadable models, side by side. Each is pinned to a Hugging Face
revision and exact size, and can be downloaded or deleted; tapping a row makes that
model the active translator (downloading it first if needed). Only one engine is loaded
at a time.
<!-- evidence: LlmModels.kt:38-54 three ModelSpec entries with pinned revisions and sizes -->

| Model | Size | Notes |
|---|---|---|
| Hy-MT2 1.8B (default) | ~1.8 GB | About 60% faster and better on short UI strings; 36 languages |
| Hy-MT3 1.8B | ~1.8 GB | Slower; about 100 languages |
| Gemma 4 E2B | ~2.6 GB | General chat model; every language |

Traditional Chinese and English quality is equal between Hy-MT2 and Hy-MT3 after OpenCC
conversion.

- The target-language list offers only languages that at least one downloaded model can
  translate into (with nothing downloaded, the active model's languages). Languages only
  Hy-MT3 covers appear once Hy-MT3 is downloaded; deleting a model removes its extra
  languages again.
  <!-- evidence: TranslateRules.kt:78-84 offeredTargets -->
- If the active model cannot handle a paragraph's language pair but another downloaded
  model can, that model translates the paragraph.
  <!-- evidence: TranslateRules.kt:87-93 pickModel -->
- If the active model is not downloaded yet, its download starts (optionally only on
  Wi-Fi) and paragraphs show Downloading or Waiting for Wi-Fi until the next press
  translates. A pair no model covers shows Unsupported; a GPU start or inference failure
  shows Failed. There is no other translation engine and no silent fallback.
  <!-- evidence: TranslateRules.kt:52,64-72 route -->

Rules: `TranslateRules.kt`, `HyMtRules.kt`, `ChatRules.kt`; model specs: `LlmModels.kt`;
engine: `Llm.kt` (one LiteRT-LM engine for every spec); routing, language-id and OpenCC:
`Translate.kt`.

## Download

Get the APK for your device from the
[Releases](https://github.com/jhangyu/textify/releases) page. A release is published
automatically whenever `versionName` is bumped on `main`.

| File | For |
|---|---|
| `textify-<version>-arm64-v8a.apk` | Almost every modern phone (64-bit ARM) |
| `textify-<version>-x86_64.apk` | x86_64 emulators and Chromebooks |
| `textify-<version>-universal.apk` | Contains both ABIs; use when unsure |

There is no 32-bit ARM build: the LiteRT-LM runtime ships no 32-bit ARM libraries.
<!-- evidence: scripts/ci.py:183 apk name textify-{version}-{abi}.apk; app/build.gradle.kts:9-10 shippedAbis -->

## Building from source

Needs JDK 17 or 21 (not 25) and the Android SDK with platform 36; `local.properties`
must point `sdk.dir` at your Android SDK.

```bash
# debug APK -> app/build/outputs/apk/debug/app-debug.apk
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew assembleDebug

# release APK for one ABI (arm64-v8a | x86_64 | universal); --unsigned when no keystore is set up
python3 scripts/ci.py --abi arm64-v8a [--unsigned]
```

Release signing comes from `TEXTIFY_STORE_FILE` (or `TEXTIFY_KEYSTORE_BASE64`),
`TEXTIFY_STORE_PASSWORD`, `TEXTIFY_KEY_ALIAS` and `TEXTIFY_KEY_PASSWORD` — CI secrets, or
`signing/keystore.properties` locally (gitignored, same four keys, store path relative to the repo root). Never commit a keystore.

To release: edit `versionName` and `versionCode` in `app/build.gradle.kts`, add the
release notes under `docs/release-notes/`, and push to `main`; the workflow builds every
ABI and publishes the GitHub Release. Details: `.github/CI-CONVENTIONS.md`.

## Stack

AGP 8.13.2, Gradle 8.14.6, Kotlin 2.3.21, LiteRT-LM litertlm-android 0.20.1 (needs
Kotlin >= 2.3), ML Kit text-recognition 16.0.1, language-id 17.0.6, opencc4j 1.14.0,
onnxruntime-android (Hayai OCR; version in `app/build.gradle.kts`).
AGP 9.x + latest androidx were tried but 9.x's built-in Kotlin plugin conflicts with the
standard kotlin-android plugin; pinned to the proven 8.13 line.
