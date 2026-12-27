---
layout: default
title: FastMask Privacy Policy
description: Privacy policy for the FastMask Android app
permalink: /privacy.html
---

# Privacy Policy

**Last updated: 2026-12-26**
**Effective date: 2026-12-26**

This Privacy Policy explains how the FastMask Android application ("FastMask", "the app", "we", "our") handles your personal information. FastMask is an unofficial, open‑source client for [Fastmail](https://www.fastmail.com) masked email addresses. It is not affiliated with or endorsed by Fastmail Pty Ltd.

## 1. Data Controller

The data controller responsible for this app is:

- **Paweł Orzech** (sole proprietorship "YesWas")
- Email: [pawel@orzech.me](mailto:pawel@orzech.me)
- Tax ID (NIP): 8741734171
- REGON: 146400491
- Registered in CEIDG (Polish Central Registration and Information on Business)

## 2. What Data the App Processes

FastMask processes only the minimum data needed to function as a Fastmail masked‑email manager, plus optional crash diagnostics.

| Data | Where it is stored | Why it is processed |
|------|-------------------|---------------------|
| **Fastmail API token** | Locally on your device, encrypted via Android `EncryptedSharedPreferences` (AES‑256‑GCM for values, AES‑256‑SIV for keys) | To authenticate JMAP API calls to `api.fastmail.com` on your behalf |
| **Masked email addresses, descriptions, domain/URL associations, activity timestamps** | On Fastmail's servers, which remain the source of truth, plus a snapshot on your device — encrypted with a Keystore‑backed key, the same protection the API token gets — so your list is readable without a network connection. The snapshot answers only to the account that wrote it and is deleted when you log out (see § 6). A CSV export, if you make one, is described below | To display, create, edit, and search your masked emails, and to show them offline |
| **Addresses shown on the home screen widget** (only if you switch the list on, in **Settings → Show addresses in widget** or from the widget itself; off by default) | Up to five recent active masked addresses with their labels, drawn by your launcher (the home screen app). Once drawn, that text is held by Android's widget service and the launcher, outside FastMask's encrypted storage | To show and copy recent masks from the home screen. Without the switch the widget only creates new masks and shows no address. Nothing is shown while app lock is on or after you log out |
| **Pinned and watched masks** (only if you pin or watch a mask) | Locally on your device via Android `DataStore`: the identifiers of those masks and, for watched masks, the time of the last message already seen | To keep pinned masks at the top and to notify you about new mail on watched masks. While you watch at least one mask, the app checks `api.fastmail.com` in the background, every 15 minutes to 3 hours depending on your setting. Nothing is sent to the developer |
| **Settings backup file** (only if you use **Settings → Back up settings**) | A single file, encrypted with a passphrase you choose (AES‑256‑GCM, key derived with PBKDF2‑HMAC‑SHA256), saved in the location you pick. It holds app preferences (accent theme, sort order, swipe actions, language, watch check interval, widget address switch), the identifiers of pinned and watched masks with the time of the last message seen on watched ones, a SHA‑256 digest of your Fastmail account identifier, and the time it was made. It holds no API token and no masked addresses or their descriptions | So you can restore your settings, pins and watches, for example on a new phone. The file is read only when you choose it under **Settings → Restore settings** |
| **Selected language** | Locally on your device via Android `DataStore` | To remember your language preference between sessions |
| **App preferences (accent theme, light or dark theme, app-lock on/off)** | Locally on your device via Android `DataStore` | To remember your personalization choices |
| **FastMask Pro entitlement** | Locally on your device via Android `DataStore` — a status flag plus a SHA‑256 digest of the Google Play purchase token (never the token itself, never payment data) | To keep Pro features working offline; Google Play remains the source of truth and is re-checked at every app start |
| **Crash diagnostics** — technical diagnostics of the app and the device at the moment of a crash: the stack trace, the app and Android version, the device model, and device state such as free memory and storage, battery level or screen orientation, plus the identifiers Firebase generates for the installation (Firebase installation ID and Crashlytics installation UUID). Google defines the exact set it captures — see [Firebase privacy](https://firebase.google.com/support/privacy) | Sent to **Firebase Crashlytics**, a Google service, and to a self‑hosted error tracker (**GlitchTip**, run by the developer at `errors.orzech.me`) when the app crashes. The GlitchTip copy holds only the stack trace, the device model, the Android and app version and the build identifier: the app removes any user and installation identifier before sending it. While reporting is on, the SDK also registers the installation identifier with Google so a crash can be tied to an install. Your on/off choice is stored locally via Android `DataStore` | To find and fix the bugs that make the app crash |

Crash reporting arrives in **FastMask 1.10.0**; version 1.9.0 and every version before it contain no crash‑reporting SDK and send nothing to Google. It is **on by default** and you can switch it off at any time in **Settings → Crash reports**. The choice is stored immediately and FastMask asks Firebase to delete reports still queued on the device. Firebase documents that disabling automatic collection takes effect on the **next app launch**, so close and reopen FastMask to stop collection for the new process.

A crash report never contains your masked addresses, mask descriptions, associated domains, Fastmail API token, email address, or message content: the app's only calls to the Crashlytics SDK are "turn collection on/off" and "delete unsent reports", and the GlitchTip client is started with no user data, no breadcrumbs, no screenshots and no tracing, so there is no code path that could attach them. The report itself is only sent when the app actually crashes, but while reporting is on the SDK does two things at app start without any crash involved — it registers the installation with Google (Firebase installation ID) and downloads its own configuration from `firebase-settings.crashlytics.com`, a request that carries the installation ID, your device model, Android version and the app's Firebase ID. Switching the toggle off stops both and therefore stops Crashlytics traffic; FastMask may still contact Fastmail for its core features and Google Play during purchase or restore flows. Debug builds never report at all. Firebase's session‑reporting SDK, which would otherwise post an event to Google every time you open the app, is switched off in the app manifest, so no session event is ever sent.

We do **not** collect or process any of the following:

- Analytics, telemetry, or usage statistics (no Google Analytics, no advertising or attribution SDK, no screen or event tracking, no profiling)
- Hardware and advertising identifiers (advertising ID, IMEI, MAC address). The Firebase installation identifiers described above are random values generated per app installation and deleted when you uninstall — they identify an install, not a device or a person
- Location, contacts, photos, microphone, or any other phone resource
- Your Fastmail account password (the app never sees it — only an API token you generate yourself)
- Payment or card data (purchases are processed entirely by Google Play; the app only receives a purchase confirmation)
- Biometric data (the optional app lock uses Android's system `BiometricPrompt`; authentication happens inside the operating system and the app never accesses fingerprint or face data)

**Sharing into FastMask while signed out:** the app holds what you shared for up to five minutes so you can finish signing in, and sends nothing before you do.

**CSV export** (a Pro feature) is generated locally, on your explicit request, and handed to the app *you* choose in the share sheet — nothing is uploaded anywhere by FastMask.

## 3. Legal Basis for Processing (GDPR)

For users in the European Economic Area, two different legal bases apply, depending on the data:

**a) App functionality — Article 6(1)(b) GDPR, performance of a contract.** The API token, masked‑email data, language and app preferences, and the Pro entitlement are processed because doing so is strictly necessary to provide the masked‑email management functionality you requested by installing the app and logging in.

**b) Crash diagnostics — Article 6(1)(f) GDPR, legitimate interests.** Crash reports are not necessary to perform the contract; they are processed on the basis of our legitimate interest in keeping the app free of defects. You have the right to object at any time under Article 21(1) GDPR, and that right is the switch itself: **Settings → Crash reports → off**.

None of the processing described in this policy involves special categories of data under Article 9 GDPR or automated decision‑making under Article 22 GDPR.

## 4. Data Sharing and Recipients

We never sell or rent your personal data, and we do not share it for advertising or profiling. FastMask sends data off your device only in the three cases below. Files you export yourself (a CSV export or a settings backup) go where you choose to put them; if that is a cloud storage service, that service's own privacy policy applies.

**1. Fastmail.** The app's main network destination is `api.fastmail.com` (Fastmail's JMAP API), reached **directly from your device** over HTTPS/TLS. The app uses Android's Network Security Config to restrict trust for that hostname to the system certificate authority store.

**2. Google — crash diagnostics (processor).** If crash reporting is on, crash reports are sent to **Firebase Crashlytics**, operated by **Google LLC** (1600 Amphitheatre Parkway, Mountain View, CA 94043, USA) and, for users in the EEA, **Google Ireland Limited** (Gordon House, Barrow Street, Dublin 4, Ireland). Google acts as our **processor** under the [Firebase Data Processing and Security Terms](https://firebase.google.com/terms/data-processing-terms); see also [Firebase privacy](https://firebase.google.com/support/privacy) and the [Google privacy policy](https://policies.google.com/privacy). No other third‑party SDK sends data anywhere.

**2a. GlitchTip — crash diagnostics (self‑hosted).** If crash reporting is on, a crash report is also sent to a GlitchTip server that the developer (Paweł Orzech) runs himself at `errors.orzech.me`, on his own server in Germany (EU), only to find and fix bugs. The report holds the stack trace, the device model, the Android and app version and the build identifier; the app removes any user and installation identifier before sending it, and the server does not store your IP address. It is not a third party, uses no third‑party cloud, and nothing is sold or shared. The same Settings switch turns it off: when you switch crash reporting off, the app stops the GlitchTip client too.

**3. Google Play — purchases (independent controller).** If you buy the optional **FastMask Pro** in-app purchase, the transaction is handled by **Google Play** (Google LLC / Google Ireland Ltd.), acting as an independent data controller under its own privacy policy: <https://policies.google.com/privacy>. FastMask receives only a purchase confirmation — never your payment details. Update offers and rating prompts inside the app are also handled by Google Play, under the same policy.

Your Fastmail account, including all masked emails, is governed by Fastmail's own privacy policy: <https://www.fastmail.com/about/privacy/>.

## 5. International Data Transfers

The only server we run is the self-hosted error tracker in Germany (EU), described below, so we transfer nothing outside the European Economic Area ourselves. Two destinations may nonetheless involve such a transfer:

- **Fastmail.** Where your masked emails and account data are stored is determined entirely by Fastmail's infrastructure and is subject to their privacy practices.
- **Crash diagnostics.** Crash reports may be stored and processed on Google's servers outside the EEA, including in the United States, under the Standard Contractual Clauses incorporated into the [Firebase Data Processing and Security Terms](https://firebase.google.com/terms/data-processing-terms) (Article 46(2)(c) GDPR). Switching crash reports off stops this transfer. The GlitchTip server is run by the developer himself in Germany (EU), so it involves no transfer outside the EEA.

## 6. Data Retention

- **Removed when you log out:** the Fastmail API token, the offline snapshot of your masked addresses, and any CSV export still in the cache. Logging out is meant to end the account's presence on the device, and it does.
- **Kept until you clear the app's data or uninstall it:** your device-local preferences — chosen language, accent, light or dark theme, the app-lock switch, and the crash-reports switch. These describe the app, not the account, so a log-out deliberately leaves them alone; they contain nothing about your Fastmail account or your masked addresses. Clearing the app's data in Android settings, or uninstalling, removes them.
- **Settings backup files** stay where you saved them until you delete them. Logging out or uninstalling FastMask does not remove them.
- Apart from the crash reports described below, we retain no copy of your data ourselves.
- Masked email entries themselves live in your Fastmail account. Their retention is governed by Fastmail.
- **Crash reports:** Google states that "Firebase Crashlytics keeps crash stack traces, extracted minidump data, and associated identifiers (including Crashlytics Installation UUIDs and Firebase installation IDs) for 90 days before starting the process of removing it from live and backup systems" (source: <https://firebase.google.com/support/privacy>). When you switch crash reporting off, FastMask immediately requests deletion of reports that are still queued on the device; Firebase performs that request asynchronously. Reports sent to the self‑hosted GlitchTip are deleted automatically after 30 days and are not tied to an account.

## 7. Your Rights

To the extent applicable law (such as the GDPR or the UK GDPR) grants you rights over your personal data, you have the right to access, rectify, erase, restrict, port, or object to processing of your data, and the right to lodge a complaint with a supervisory authority.

Because your data stays on your device and in your Fastmail account, you can exercise the deletion and rectification rights yourself at any time:

- **Delete locally stored data:** Log out inside FastMask, or uninstall the app, or clear the app's data in Android system settings.
- **Modify, delete, or export your masked emails:** Use Fastmail directly — those entries are stored in your Fastmail account.
- **Object to crash diagnostics (Article 21 GDPR):** switch off **Settings → Crash reports**. No reason is needed. Firebase stores the choice immediately and applies disabled automatic collection from the next app launch; close and reopen FastMask to start that opted-out process.

For any other questions or to exercise your rights regarding the data processed by the app, contact [pawel@orzech.me](mailto:pawel@orzech.me).

## 8. Security

- All network communication uses HTTPS/TLS.
- The Android `EncryptedSharedPreferences` API protects the API token at rest using a hardware‑backed key when available.
- Release builds disable HTTP request/response logging.
- `android:allowBackup="false"` is set in the app manifest — your token cannot be picked up by Android's automatic cloud backup.
- The login and detail screens use `FLAG_SECURE` and `filterTouchesWhenObscured`, so the token is not visible in screenshots, the recent‑apps overview, or screen‑capture flows.
- The home screen is not covered by `FLAG_SECURE`: if you switch on the widget address list, anyone who sees your home screen, and any screenshot or screen recording of it, can read those addresses. The widget is not offered on the lock screen (enforced by Android 16 and newer). Switching the list off, switching app lock on or logging out redraws the widget without addresses. Logging out, or signing in to a different account, also switches the list off, so the next account starts without it. Replacing your API token keeps your choice only when FastMask can confirm the new token belongs to the same account; otherwise the list is switched off too. Restoring a backup of the same account restores the choice saved in it (never while app lock is on).
- The app embeds no third‑party analytics or advertising SDK. The only third‑party SDK that sends anything off the device is Firebase Crashlytics, described in sections 2–6; the Sentry‑compatible client that sends the same crash report to the developer's own GlitchTip server (section 2a) is likewise governed by the Settings switch.

No security measure is perfect. If you believe you have found a vulnerability, please follow the responsible disclosure process described in [`SECURITY.md`](https://github.com/pawelorzech/FastMask/blob/main/SECURITY.md).

## 9. Children's Privacy

FastMask is not directed at children under 18, and we do not knowingly process data from children. The app is rated 18+ on Google Play.

## 10. Changes to This Policy

We may update this policy from time to time. Material changes will be announced through a new app release and reflected in the "Last updated" date at the top of this document. The current version is always available at <https://pawelorzech.github.io/FastMask/privacy.html>.

**Change on 2026-07-27:** crash reporting via Firebase Crashlytics was added, on by default and switchable off in Settings. It applies **from FastMask 1.10.0 onwards**; every earlier version contains no crash‑reporting SDK, so until you update, the previous wording ("no crash reports, no Crashlytics") still describes what is installed on your device.

**Change on 2026-08-01:** correction, not a change in what the app does. The table in section 2 described your masked addresses as living "in memory while the app runs; persisted only on Fastmail's servers", which section 6 already contradicted by promising to delete an offline snapshot at log‑out. The snapshot is real: it has existed since the offline list was added, it is encrypted with a Keystore‑backed key, and it is bound to the account that wrote it. Section 2 now says so. No new data is collected and nothing new leaves your device.

**Change on 2026-12-21:** crash reports are now also sent to a self‑hosted error tracker (GlitchTip) run by the developer at `errors.orzech.me` in Germany (EU), only to find and fix bugs: stack trace, device model, Android and app version and build identifier, no user or installation identifier, no IP address stored, deleted after 30 days. The same Settings switch turns it off. It applies from the FastMask version that ships this change.

**Change on 2026-12-21 (widget):** FastMask gained a home screen widget that creates new masks. An optional list of recent addresses on it is off until you switch it on. No new data leaves your device to the developer or any server. It applies from the FastMask version that ships the widget.

**Change on 2026-12-23 (watched masks):** you can now watch a mask and get a notification when it receives mail. While you watch at least one mask, the app asks `api.fastmail.com` in the background, every 15 minutes to 3 hours, whether new mail arrived. The lists of pinned and watched masks stay on your device. No new data goes to the developer. It applies from FastMask 1.21.0.

**Change on 2026-12-25 (settings backup):** you can now save your preferences, pinned masks and watched masks to a file encrypted with your own passphrase, and restore them from it. The file goes only where you save it, and nothing new goes to the developer. It applies from the FastMask version that ships this change.

## 11. Open Source

FastMask is open source under the [MIT License](https://github.com/pawelorzech/FastMask/blob/main/LICENSE). You can inspect the full source code, the network security config, and the dependency list at <https://github.com/pawelorzech/FastMask>. The Crashlytics SDK is named in exactly one file (`FirebaseCrashlyticsReporter.kt`), and `CrashReportingPrivacyTest` — which reads both the sources and the compiled classes — fails the build if any other class names the SDK, if the crash-reporting interface or that one file gains a way to pass data into a report, or if an analytics dependency appears in the build.

## 12. Contact

- Email: [pawel@orzech.me](mailto:pawel@orzech.me)
- GitHub Issues: <https://github.com/pawelorzech/FastMask/issues>
