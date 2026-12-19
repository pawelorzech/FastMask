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

Enable the tracked pre-commit hook (runs `gitleaks protect --staged --redact --verbose --no-banner`) once per clone:

```bash
git config core.hooksPath .githooks
```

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

## Site & Release Parity

```bash
# Regenerate marketing site/ from site-src/build.ts and verify zero drift (mirrored in build.yml)
bun site-src/build.ts && git diff --exit-code site/

# Preview Cloudflare Workers site locally without deploying
bunx wrangler deploy --dry-run

# Local release build verification (unsigned unless FASTMASK_KEYSTORE + FASTMASK_PLAY_LICENSE_KEY are set)
./gradlew bundleRelease assembleRelease --console=plain
```

- **Site CD (`.github/workflows/deploy-site.yml`):** Pull requests fail if `site/` drifts from `site-src/build.ts`. Merges to `main` touching `site/**`, `site-src/**`, or `wrangler.jsonc` deploy to `https://fastmask.pnut.pl` via the `cloudflare-production` environment.
- **Release & Play publishing (`.github/workflows/release.yml`):** Pushing a `v<versionName>` tag matching `app/build.gradle.kts` builds the signed AAB and APK, computes `SHA256SUMS.txt`, attaches SLSA provenance via `actions/attest-build-provenance`, publishes a GitHub Release, and gates Google Play upload behind `google-play-production` approval. Use `workflow_dispatch` with `dry_run: true` to validate Play credentials before committing an edit.
