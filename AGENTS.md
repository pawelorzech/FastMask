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
suite against a booted emulator; `./gradlew preCommitCheck` is the full local
pre-commit gate.

## Code Quality & Pre-Commit Hooks

Install the tracked Git pre-commit hook once per clone:

```bash
./gradlew installGitHooks
```

This configures `core.hooksPath` to `.githooks`. On every commit,
`.githooks/pre-commit` runs `gitleaks protect --staged --redact --verbose --no-banner`.
On commits touching Kotlin, Gradle, or Android resource files, it also runs
`./gradlew preCommitCheck` (`ktlintCheck`, `detekt`, strict `lintDebug`, and
`testDebugUnitTest`). Docs-only commits skip Gradle automatically.

```bash
# Auto-format Kotlin files (official Kotlin style, 4 spaces)
./gradlew ktlintFormat

# Run the full local verification gate
./gradlew preCommitCheck
```

## Secret Scanning

Install `gitleaks` (required by `.githooks/pre-commit`):

```bash
# macOS
brew install gitleaks
# Linux: download the release archive from https://github.com/gitleaks/gitleaks/releases
```

Manual scan commands:

```bash
gitleaks protect --staged --redact --verbose
gitleaks detect --source . --redact --verbose
```
