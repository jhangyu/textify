# Textify

*[English version](README.md)*

Textify 是一款支援 Android 8 以上、不依賴任何廠商的螢幕文字擷取工具：點一下浮動
泡泡，目前畫面上的每一段文字都會變成一顆可複製、可翻譯的膠囊，全程使用裝置端 OCR，
不需要 root、系統 UID 或廠商框架。
<!-- evidence: app/build.gradle.kts:31 minSdk = 26; AndroidManifest.xml:4 SYSTEM_ALERT_WINDOW, :57 foregroundServiceType mediaProjection -->

![首次啟動引導](docs/images/onboarding.webp)

*首次啟動的引導畫面與循環示範*

![擷取畫面](docs/images/session_pills.webp)

*凍結的截圖，辨識出的段落以膠囊呈現*

![翻譯模式](docs/images/translation_mode.webp)

*翻譯模式：每一段文字原地替換為譯文*

![OCR 語言設定](docs/images/settings_ocr.webp)

*OCR 語言設定畫面*

![翻譯模型設定](docs/images/settings_translation.webp)

*翻譯模型與目標語言設定畫面*

### 核心特色

- **任何 Android 8 以上的裝置都能用。** 以 MediaProjection 擷取螢幕，交給 Google ML Kit
  文字辨識處理，不需要 root，也不依賴廠商框架。
  <!-- evidence: app/build.gradle.kts:31; Ocr.kt:12-14 ML Kit Chinese/Japanese/Korean recognizers -->
- **一鍵浮動泡泡。** 可拖曳的泡泡常駐畫面，點一下會凍結目前畫面，拖到底部的目標區
  則會結束服務。
- **段落膠囊。** 點膠囊即可複製整段文字，長按則可部分選取，並使用系統的複製選單。
- **多語言 OCR，完全離線。** 支援繁體與簡體中文、日文、韓文，且皆可辨識拉丁字母／
  英文。選用的模型會平行執行，重疊的段落依信心度合併。
  <!-- evidence: OcrMerge.kt:198 IOU_LIMIT = 0.5f, :204 doc comment -->
- **對漫畫友善的日文辨識。** 看起來像漫畫對話框的段落會交由 Hayai OCR 重新辨識，
  讓多欄直排文字維持正確的閱讀順序。
  <!-- evidence: HayaiOcr.kt; Ocr.kt:34 -->
- **裝置端翻譯。** 由裝置端 LLM（LiteRT-LM，GPU 後端）把每一段文字原地翻譯，輸出
  繁體中文時再搭配 OpenCC 轉換。
  <!-- evidence: Llm.kt:80 Backend.GPU(); OpenCc.kt:6 s2twp -->
- **自選翻譯模型。** 設定頁並列列出可下載的翻譯模型，點選其中一個即成為目前使用的
  翻譯器。
  <!-- evidence: LlmModels.kt MODELS list -->

---

## 運作方式

1. 啟動 Textify 會開啟 `MainActivity`，它只負責導向：若泡泡已在執行，就開啟
   `SettingsActivity`；若缺少「顯示在其他應用程式上層」權限，會顯示單頁引導，附循環
   示範與前往該系統設定的捷徑；否則會請求螢幕擷取同意。同意後 `CaptureService` 啟動、
   應用程式關閉；未同意則關閉並顯示 toast。
2. `CaptureService`（前景服務，類型 `mediaProjection`）在整個生命週期內只維持一組
   VirtualDisplay + ImageReader，並顯示可拖曳的泡泡。點泡泡會使其淡出、取得最新一張
   畫面並開啟 `SessionActivity`。把泡泡拖到底部目標區則結束服務。
3. `SessionActivity` 凍結畫面：截圖在隱藏系統列的狀態下以 1:1 顯示，OCR 執行期間
   邊緣會有光暈，完成後每個辨識出的段落都會變成一顆膠囊。點膠囊複製該段文字（翻譯
   模式下點一下複製的是譯文，若文字框被截斷，則改為開啟底部面板，同時顯示原文與
   譯文）；長按可部分選取，並使用系統複製選單。按 X 或返回鍵會關閉此次擷取並讓泡泡
   回來。X 旁邊的設定按鈕會關閉此次擷取並開啟 `SettingsActivity`。
4. `SettingsActivity` 顯示懸浮視窗權限狀態（附系統設定捷徑）、OCR 語言選擇與翻譯
   設定。開啟期間泡泡會隱藏，離開後恢復。變更從下一次擷取起生效。

## OCR 語言

可複選，至少選一個：中文（繁體與簡體）、日文、韓文，於設定中選擇。每個模型同時也
能辨識拉丁字母／英文。所有選用的模型會對同一張截圖平行執行；兩個段落重疊（IoU > 0.5）
時保留信心度較高者（`OcrMerge.kt`）。OCR 完全離線執行。詳見 `Ocr.kt`。

看起來像漫畫對話框的日文段落（假名、直排或短行）會從裁切圖交由 Hayai OCR
（v2.7 Supernova int4 ONNX，約 176 MB，以 onnxruntime-android 執行；模型卡為
Apache-2.0，部分訓練資料集為 CC BY-NC-SA 4.0）重新辨識，讓多欄直排文字維持閱讀順序；
沒有模型或辨識失敗時，則沿用 ML Kit 的文字。4 個模型檔（prefill、decode、位置嵌入、
tokenizer；固定 Hugging Face 修訂版本）會在首次使用時下載，並列在設定頁的 OCR 語言之下。

## 翻譯

設定按鈕旁的翻譯按鈕（OCR 找到文字後才會出現）會把每個段落原地替換為翻譯成設定中
所選目標語言（預設繁體中文）的譯文；再按一次則還原為原文。每個段落的語言都在裝置端
偵測（ML Kit 語言辨識）。目標為繁體中文的中文段落只經過 OpenCC（s2twp）；其他語言
則交給目前啟用的裝置端 LLM（輸出繁體中文時再加上 OpenCC）。

### 翻譯模型

設定頁並列列出三個可下載的模型。每個模型都固定在特定的 Hugging Face 修訂版本與精確
檔案大小，可下載也可刪除；點選某一列會讓該模型成為目前使用的翻譯器（必要時會先下載）。
同一時間只會載入一個引擎。
<!-- evidence: LlmModels.kt:38-54 three ModelSpec entries with pinned revisions and sizes -->

| 模型 | 大小 | 說明 |
|---|---|---|
| Hy-MT2 1.8B（預設） | 約 1.8 GB | 速度快約 60%，對短 UI 字串表現較好；支援 36 種語言 |
| Hy-MT3 1.8B | 約 1.8 GB | 較慢；支援約 100 種語言 |
| Gemma 4 E2B | 約 2.6 GB | 通用對話模型；支援所有語言 |

經 OpenCC 轉換後，Hy-MT2 與 Hy-MT3 的繁體中文與英文品質相同。

- 目標語言清單只列出至少有一個已下載模型能翻譯成的語言（尚未下載任何模型時，列出
  目前啟用模型支援的語言）。只有 Hy-MT3 涵蓋的語言會在下載 Hy-MT3 後才出現；刪除
  模型則會移除它額外支援的語言。
  <!-- evidence: TranslateRules.kt:78-84 offeredTargets -->
- 若目前啟用的模型無法處理某段落的語言組合，但另一個已下載的模型可以，就由該模型
  翻譯這個段落。
  <!-- evidence: TranslateRules.kt:87-93 pickModel -->
- 若目前啟用的模型尚未下載，會開始下載（可選擇僅限 Wi-Fi），段落會顯示「下載中」或
  「等待 Wi-Fi」，直到下一次按下翻譯才會翻譯。沒有任何模型涵蓋的語言組合會顯示
  「不支援」；GPU 啟動或推論失敗則顯示「失敗」。沒有其他翻譯引擎，也沒有靜默的
  後備機制。
  <!-- evidence: TranslateRules.kt:52,64-72 route -->

規則：`TranslateRules.kt`、`HyMtRules.kt`、`ChatRules.kt`；模型規格：`LlmModels.kt`；
引擎：`Llm.kt`（所有規格共用一個 LiteRT-LM 引擎）；路由、語言辨識與 OpenCC：
`Translate.kt`。

## 下載

請從 [Releases](https://github.com/jhangyu/textify/releases) 頁面取得適合你裝置的
APK。每當 `main` 上的 `versionName` 更新時，就會自動發布新版本。

| 檔案 | 適用對象 |
|---|---|
| `textify-<version>-arm64-v8a.apk` | 幾乎所有現代手機（64 位元 ARM） |
| `textify-<version>-x86_64.apk` | x86_64 模擬器與 Chromebook |
| `textify-<version>-universal.apk` | 同時包含兩種 ABI；不確定時選這個 |

沒有 32 位元 ARM 版本：LiteRT-LM 執行環境不提供 32 位元 ARM 函式庫。
<!-- evidence: scripts/ci.py:183 apk name textify-{version}-{abi}.apk; app/build.gradle.kts:9-10 shippedAbis -->

## 從原始碼建置

需要 JDK 17 或 21（不可用 25）與含 platform 36 的 Android SDK；`local.properties`
必須以 `sdk.dir` 指向你的 Android SDK。

```bash
# debug APK -> app/build/outputs/apk/debug/app-debug.apk
JAVA_HOME=/opt/homebrew/opt/openjdk@21 ./gradlew assembleDebug

# release APK for one ABI (arm64-v8a | x86_64 | universal); --unsigned when no keystore is set up
python3 scripts/ci.py --abi arm64-v8a [--unsigned]
```

Release 簽署資訊來自 `TEXTIFY_STORE_FILE`（或 `TEXTIFY_KEYSTORE_BASE64`）、
`TEXTIFY_STORE_PASSWORD`、`TEXTIFY_KEY_ALIAS` 與 `TEXTIFY_KEY_PASSWORD`：在 CI 使用
secrets，本機則使用 `signing/keystore.properties`（已 gitignore，相同四個 key，keystore 路徑相對於專案根目錄）。切勿提交 keystore。

發布流程：修改 `app/build.gradle.kts` 中的 `versionName` 與 `versionCode`，在
`docs/release-notes/` 下新增發行說明，再推送到 `main`；workflow 會建置所有 ABI 並
發布 GitHub Release。詳見 `.github/CI-CONVENTIONS.md`。

## 技術堆疊

AGP 8.13.2、Gradle 8.14.6、Kotlin 2.3.21、LiteRT-LM litertlm-android 0.20.1（需要
Kotlin >= 2.3）、ML Kit text-recognition 16.0.1、language-id 17.0.6、opencc4j 1.14.0、
onnxruntime-android（Hayai OCR；版本見 `app/build.gradle.kts`）。
曾嘗試 AGP 9.x 搭配最新 androidx，但 9.x 內建的 Kotlin 外掛與標準 kotlin-android
外掛衝突，因此鎖定在已驗證的 8.13 版本線。
