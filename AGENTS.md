# AGENTS.md

Last verified: b93e97c | 2026-11-10

## Build & Test

Requires JDK 17–21 — the Gradle 9.6 wrapper does not run on Java 26, so a machine whose
default `java` is 22+ must point `JAVA_HOME` at a supported JDK (Android Studio's
bundled JBR is one). Machine-specific paths belong in `~/.gradle/gradle.properties`,
never in the repo.

`app/google-services.json` is not in the repository and is not required: without
it the Firebase plugins are skipped and the app builds with crash reporting inert.

```bash
# Build debug APK
./gradlew assembleDebug

# Build release APK (with ProGuard/R8 minification)
./gradlew assembleRelease

# Run unit tests
./gradlew test

# Run instrumented tests (requires emulator/device)
./gradlew connectedAndroidTest

# Clean build
./gradlew clean
```

APK outputs: `app/build/outputs/apk/`

## Development

Open the project in Android Studio and run the `app` configuration on an emulator
or a device (API 26+). Android Studio supplies its own JDK, so no `JAVA_HOME`
setup is needed there.

From the command line, `./gradlew connectedDebugAndroidTest` runs the instrumented
suite against a booted emulator; `./gradlew testDebugUnitTest lintDebug` is the
fast pre-commit gate.

## Secret Scanning

Enable the tracked pre-commit hook (blocks forbidden secret/signing/local-config filenames and runs `gitleaks git --staged --redact --no-banner --config .gitleaks.toml`) once per clone:

```bash
git config core.hooksPath .githooks
```

Install `gitleaks` (required by `.githooks/pre-commit`):

```bash
# macOS
brew install gitleaks
# Linux: download the release archive from https://github.com/gitleaks/gitleaks/releases
```

Manual scan commands (matching `.github/workflows/gitleaks.yml`):

```bash
gitleaks git --staged --redact --no-banner --config .gitleaks.toml
gitleaks git --no-banner --redact --config .gitleaks.toml
```

Run the CI workflow policy and secret-scanning regression tests locally after editing `.github/workflows/` or files under `tools/tests/`:

```bash
python3 -m unittest discover -s tools/tests -p 'test_*.py' -v
python3 -m unittest tools/tests/test_upload_artifact_workflow.py -v
```

