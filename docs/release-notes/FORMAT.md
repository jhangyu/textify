# Release notes format

Copied from halcyon's GitHub releases `v1.0.12`, `v1.0.17` and `v1.0.21` (`gh release view <tag> -R jhangyu/halcyon`).

One file per release: `docs/release-notes/v<versionName>.md`. The CI release job runs
`python3 scripts/release_notes.py --tag v<versionName> --out <file>`; the output is the GitHub Release body.
The script fails if the file or either required heading is missing.

## Layout of `v<versionName>.md`

Two language blocks, English first, then 繁體中文, separated by `---`. Both blocks have the same sections in the same order:

```
## Highlights
<one or two plain sentences: what a user gains. Optional line "**vA → vB** · N commits" after the heading (halcyon v1.0.21).>

### ✨ Added
- <new user-visible feature>

### 🛠 Fixed & Improved
- <fix or change a user can notice>

### ⚙️ Internal / Build
- <build, test and release-process work, or "no other user-visible changes">

---

## 版本重點
<same content in 繁體中文>

### ✨ 新增
### 🛠 修正與改善
### ⚙️ 內部／建置
```

Rules:
- Short, active sentences. Name Settings items and buttons in **bold**. State defaults.
- Omit a section only if it is empty. Keep headings in both languages identical in structure.
- No APK table in the file: the script appends it.

## Part appended by `release_notes.py`

After a `---` line, a `## Downloads / 下載` table with one row per APK, in this order: `arm64-v8a`, `x86_64`, `universal`.
Names come from `asset_name()` in `scripts/ci.py`, ABIs from `shippedAbis` in `app/build.gradle.kts`:

| APK | Device / 適用裝置 |
|---|---|
| `textify-<version>-arm64-v8a.apk` | Most phones and tablets (64-bit ARM) / 大多數手機與平板（64 位元 ARM） |
| `textify-<version>-x86_64.apk` | Emulators and x86_64 devices / 模擬器與 x86_64 裝置 |
| `textify-<version>-universal.apk` | Works on every supported device, larger file / 適用所有支援的裝置，檔案較大 |

Release title (set by `ci.py`): `Textify <version>`.
