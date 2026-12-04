# CI Conventions — textify

MUST/NEVER rules are grep-verifiable; "Verify" lines are the actual check.

## 1. One workflow per role

`.github/workflows/release.yml` is the only workflow: it detects a version
bump, builds every ABI, and publishes a GitHub Release. A new workflow file
MUST carry a header comment `# RATIONALE: <why release.yml cannot be extended>`.

Verify: `ls .github/workflows/*.yml` shows only `release.yml`.

## 2. Triggers

`release.yml` runs on `push` to `main` filtered to `paths: [app/build.gradle.kts]`.
There is no tag trigger and no pull_request trigger: a tag pushed with
`GITHUB_TOKEN` would not start a workflow, so the main push is the one entry.

Verify: `grep -A4 '^on:' .github/workflows/release.yml`.

## 3. CI builds only

CI MUST NOT run tests, lint, or any check task. Every `run:` step is one
`python3 scripts/ci.py ...` line. No gradle call appears in YAML.

Verify: `grep -nEi 'gradlew|gradle |test|lint|check' .github/workflows/*.yml` has no step hits.

## 4. Job graph

`detect` -> `build` (matrix: one runner per ABI: arm64-v8a, x86_64, universal) -> `publish`.
- `detect` runs `ci.py --detect-bump`. It outputs `release=true` only when
  versionName changed in this push AND tag `v<versionName>` is absent on origin.
- `build` runs only when `release=true`. `fail-fast: false` lets sibling ABIs finish; a failed leg still fails the run.
- `publish` needs every build leg green. It creates the tag and the Release (`contents: write`),
  with notes from `scripts/release_notes.py` and the APKs from all ABIs.
  A failed build leaves no tag.

## 5. Secrets (set by the owner in repo Settings -> Secrets and variables -> Actions)

| Secret | Content |
|---|---|
| `TEXTIFY_KEYSTORE_BASE64` | release keystore file, base64 (`base64 -i textify-release.jks`) |
| `TEXTIFY_STORE_PASSWORD` | keystore password |
| `TEXTIFY_KEY_ALIAS` | key alias |
| `TEXTIFY_KEY_PASSWORD` | key password |

NEVER commit a keystore or a password. The workflow does not set secrets.
`GITHUB_TOKEN` (automatic) publishes the Release.

## 6. Action pins

Third-party actions are pinned to exact release tags (checkout v7.0.1,
setup-java v6.3.0, upload-artifact v7.0.2, download-artifact v8.0.2). Java is
temurin 17. Verify a new pin with `gh api repos/<owner>/<repo>/releases/latest --jq .tag_name`.

## 7. How to bump and release

1. Edit `versionName` and `versionCode` in `app/build.gradle.kts`.
2. Add release notes for the new version under `docs/release-notes/` (format: see that folder).
   `release_notes.py` fails the publish if they are missing.
3. Commit and push to `main`. The workflow does the rest.

Re-running: the tag-exists check makes a second push of the same version a no-op.
To redo a failed release, no tag exists yet: re-run the failed workflow run.
To redo a published release, delete the Release and tag first, then re-run.

## 8. Local prepush gate

Nothing is pushed to GitHub until `python3 scripts/ci.py prepush` is green.
It clones the committed HEAD into `scratch/prepush/textify`, runs every
`run: python3 scripts/ci.py ...` step of the workflows (derived, one step per
matrix ABI; `detect` and `publish` are excluded by name with a reason in
`EXCLUDED_JOBS`), then the unit tests once via `scripts/run_tests.py`.
Evidence: `scratch/prepush/evidence.log` (HEAD hash, one line per step, last
line `RC=<n>`). Uncommitted changes are not checked. Signing uses
`signing/keystore.properties`.

The gate is LOCAL ONLY: a workflow MUST NEVER mention `prepush` (the gate's
workflow-lint step fails, and `ci.py prepush` refuses under GitHub Actions).
`scripts/run_tests.py` is the one test entry; `ci.py` itself refuses tests.

Verify: `python3 scripts/ci.py prepush --list` prints the derived steps and exits 0.
