# FastMask — Google Play Data safety form

Answers prepared 2026-12-23 from `docs/privacy.md` and `app/src/main/AndroidManifest.xml`. Verify against the current Play Console form before submitting; nothing here submits anything.

| Question | Answer |
|---|---|
| Does your app collect or share any required user data types? | **Yes, collects.** Shared: No (Fastmail and Firebase Crashlytics act as service providers/processors) |
| Is all collected data encrypted in transit? | **Yes** (HTTPS to Fastmail, Crashlytics and GlitchTip) |
| Can users request data deletion? | **Yes.** Masked emails are deleted in Fastmail (source of truth); logging out removes the token and local snapshot from the device |

## Data types

| Type | Collected | Shared | Purpose | Optional |
|---|---|---|---|---|
| Personal info → Email address (masked addresses, descriptions, domain associations) | Yes | No | App functionality | No, core feature |
| App info and performance → Crash logs | Yes | No | App functionality | Yes, Settings → Crash reports switch |
| App info and performance → Diagnostics | Yes | No | App functionality | Yes, same switch |
| Device or other IDs (Crashlytics/Firebase installation IDs) | Yes | No | App functionality | Yes, same switch |

## Notes

- No account creation in the app: the user pastes their own Fastmail API token; the Fastmail account itself is created and deleted with Fastmail.
- No analytics, ads or attribution SDK. Crash reports also go to the developer's self-hosted GlitchTip (errors.orzech.me, Germany), deleted after 30 days — same data types, not sharing with a third party.
- Permissions: INTERNET, POST_NOTIFICATIONS, USE_BIOMETRIC (app lock). No location, contacts, camera or storage access.
