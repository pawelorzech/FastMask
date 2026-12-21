# Release checklist

Steps that live outside this repository and therefore cannot be enforced by a test.
Run through it before uploading an AAB.

## Every release

- [ ] `./gradlew testDebugUnitTest lintDebug bundleRelease` green
- [ ] `versionCode` / `versionName` bumped in `app/build.gradle.kts` (a published `versionCode` cannot be reused)
- [ ] `CHANGELOG.md` entry dated
- [ ] Play release notes and store copy match the shipped behavior; screenshots/icon are current
- [ ] Signed `app-release.aab`, `mapping.txt` and native symbols (when present) are archived; verify the upload-key certificate
- [ ] Install the AAB-generated splits with `bundletool` or use an internal test track, then run `connectedDebugAndroidTest` plus a manual launch/create/archive/restore smoke
- [ ] On a Play test build, exercise Billing approve, decline, pending, restore and acknowledgement with a license tester
- [ ] Test both flexible and immediate in-app updates from a lower `versionCode`, including a previously interrupted immediate update
- [ ] Review the Play pre-launch report and Android vitals; check the final AAB for unexpected native `.so` files and 16 KB page-size compatibility
- [ ] Recheck permissions and Play Data safety, define staged-rollout stop criteria and record the rollback version
- [ ] `docs/privacy.md` names the version any newly disclosed processing starts from — GitHub Pages publishes on merge, so the policy goes live before the build does

## When telemetry or a third-party SDK changes

- [ ] **Play Console → App content → Data safety** matches the privacy policy. Since 1.10.0 the app collects *Crash logs* and *Device or other IDs*: collected, not shared, optional (the user can switch it off), purpose "Analytics" (the standard purpose for Crashlytics; *Diagnostics* is declared the same way). The listing also declares *Email address* for App functionality and Account management, which over-discloses rather than contradicts the policy. Crash reports also go to a self-hosted GlitchTip run by the developer (errors.orzech.me): same data, no third party, so the declaration above does not change, but the privacy policy and the in-app text name it (2026-12-21); do not ship the GlitchTip build before the policy page is published. Last checked against the live listing on 2026-12-01. A listing that contradicts the policy it links to is a Play policy violation, not just a documentation gap.
- [ ] `app/google-services.json` is present locally before building the release AAB. It is **not** in the repository (`.gitignore`), and the build now skips the Firebase plugins when it is missing — so a release built without it would ship with crash reporting silently inert rather than failing loudly. Confirm the release build log does *not* contain "building without Firebase Crashlytics".
- [ ] **Google Cloud Console → project `fastmask-c03e3` → Credentials**: the Android API key in your local `app/google-services.json` has an Application restriction of "Android apps" for package `com.fastmask` with the release *and* upload signing SHA-1, and an API restriction covering only the Firebase Installations / Crashlytics APIs. The key is public by design (it ships inside the APK); the restriction is the only thing stopping it from being used against this project's billing, and it lives in the console, not in this repo. Set on 2026-12-01 to the Play app signing SHA-1 `2E:27:6E:41:3F:26:D2:41:A0:77:8F:20:A4:46:0F:2F:BF:0F:55:04` and the upload SHA-1 `B4:2F:FF:DA:EE:96:94:2E:95:39:66:2D:76:F3:41:39:BC:2B:C8:16`; check with `gcloud services api-keys describe` that both are still listed, and add the new one if a key is ever rotated.
- [ ] No billable API (Maps, Places, Translate) is enabled on the Firebase project. On 2026-12-01 billing was off for `fastmask-c03e3`, so nothing on it can bill.
