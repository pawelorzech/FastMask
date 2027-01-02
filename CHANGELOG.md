# Changelog

All notable changes to FastMask are documented here.
Versions follow [Semantic Versioning](https://semver.org/).


## [Unreleased]

## [1.25.0] — 2027-01-01

### Added
- Set a default prefix for new masks, including Quick Mask.
- Ask for confirmation before disabling a mask from its details screen.

### Changed
- Bottom sheets stay clear of hinges on foldable phones.
- Search, filter and sort controls stay out of the way when the list is empty.

## [1.24.1] — 2026-12-30

### Changed
- Learn more about sharing opens right where you are, also from Settings.
- Long dialogs scroll, and buttons wrap with large text.

### Fixed
- The Quick Access prompt after your first mask stays when you switch apps.

## [1.24.0] — 2026-12-27

### Added
- **Shares survive sign-in.** Something shared into FastMask while signed out waits up to five minutes and continues after you sign in.
- One sheet in Settings for adding Quick Settings tiles, home screen shortcuts and the widget.
- Settings backups include the theme and what a tap on a mask does.

### Changed
- Simpler top bar on the mask list; Mask hygiene moved to Settings, under Data.
- Pin sits in the top bar of a mask; Full screen, Share, Rotate and Watch are in its menu.
- A mask that cannot be deleted explains why, also when offline.

### Fixed
- Quick masks respect app lock and always belong to the account that started them.
- Lists, shares and pinned masks no longer carry over when you switch Fastmail accounts.

## [1.23.0] — 2026-12-26

### Added
- **Theme setting.** System default, light or dark, in Settings under Appearance.

### Changed
- The mask list shows the saved copy right away while it refreshes.
- Settings backup and restore screens redesigned; restore asks again if the Fastmail account changed in the meantime.
- Targets Android 17 (API 37).

### Fixed
- Sharing an address whose mask is not in the saved list yet checks Fastmail before offering to create one.
- Account switches no longer let changes or tips from the previous account carry over.
- Screen reader labels in watch captions, the hygiene sheet and text fields.

## [1.22.0] — 2026-12-25

### Added
- **Settings backup.** Save preferences, pinned masks and watched masks to a passphrase-encrypted file and restore them, merging with or replacing what is on the phone. The API token is never part of the file. Needs a signed-in account.
- **Permanent delete.** Masks that never received mail can be deleted for good, from the mask screen or in bulk.
- **App lock timeout.** Choose how long FastMask can stay in the background before it asks you to unlock.
- **Tap action.** Tapping a mask opens it (default) or copies the address.
- **Site and share.** Open a mask's website or share the address from its screen.
- **Text selection.** "Open in FastMask" in the text selection menu of other apps.
- Quick Access suggestion and dismissible tips on the list.
- Widget preview in the widget picker.

### Changed
- One notification row in Settings covers Quick Mask Undo and watched mask alerts.
- Larger touch targets and better screen reader states in the widget and dialogs.
- Bulk archive skips the confirmation when no active mask is selected, and offers Undo.

### Fixed
- Watch alerts: delivery, muted channel detection, and watches carried over when a mask is rotated.
- Signing in again to the same account keeps local pins and watches.

### Build
- `versionCode` 48 → 49, `versionName` "1.21.0" → "1.22.0".

## [1.21.0] — 2026-12-23

### Added
- **Home screen widget.** Tap "New mask" to create an address without opening the app; it lands on your clipboard. Turn on "Show addresses in widget" in Settings and make the widget bigger to see recent masks and copy them. Addresses are hidden by default, and always while app lock is on.
- **Watched masks.** Tap "Watch" on a mask and FastMask notifies you when mail arrives on it, so you notice when a shop starts spamming or leaks your address. You can turn the mask off from the notification. FastMask checks every 15 minutes to 3 hours; you choose in Settings. Fastmail seems to record only the first message of the day for each mask, so expect about one alert a day per mask, not one per email.
- **Rotate a mask.** When an address starts getting spam, replace it with a new one that keeps the same site and note. The old one can be paused right away or kept working while you change your address on the site.
- **Full-screen address.** Show a mask in large text, spelled out letter by letter for reading over the phone, or as a QR code someone can scan. Works offline.
- **Pinned masks.** Keep the masks you use most at the top of the list, with a filter that shows only them.
- **Mask hygiene.** Finds masks that never got mail, have no note or site, share a site with another mask, or have been quiet for over 180 days, so you can clean them up together.
- **Swipe actions.** Swipe a mask right to turn it on or off and left to archive it. You can change both in Settings.
- **Custom mask shortcut.** A Quick Settings tile and a home screen shortcut open the create form, so you can choose a prefix first.

### Changed
- Edit a mask's note, site and URL directly on its screen, without a separate edit mode.
- After you turn a mask off or archive it, "Undo" appears once Fastmail has confirmed the change.
- Clearer descriptions for screen readers.

### Build
- `versionCode` 47 → 48, `versionName` "1.20.0" → "1.21.0".

## [1.19.0] — 2026-12-20

### Added
- Multi-select mode in the mask list with batched enable, disable and archive (confirmation, undo, partial-failure report).
- Persisted sort sheet (last activity, last message, created, site, address, status).
- Search shows per-filter counts and offers create-for-query and show-all in empty states; the create screen shows a banner when a mask for the domain already exists.
- Quick Mask notification can label the new mask; Settings has a Quick Access section; the notification prompt waits for first Quick Mask use; the sign-in guide links to Fastmail token settings.

### Changed
- Token and cache storage moved to Android Keystore AES-GCM with migration from the old store.
- Refresh uses JMAP MaskedEmail/changes delta sync; updates are batched.

### Build
- `versionCode` 45 → 46, `versionName` "1.18.3" → "1.19.0".

## [1.18.3] — 2026-12-17

### Fixed
- Sign-out during a CSV export is a cancellation: no error snackbar, nothing written. Back and close do nothing while a mask is being created; the Welcome demo button stays busy until the screen is left. Settings seeds the app-lock switch from storage (no OFF flash).
- Copy confirms (haptic, snackbar, check) only when the clipboard accepted the value.
- `forDomain` accepts IDN hosts by converting them to Punycode.
- The mask list re-reads the clock every minute; `QuickMaskRunner` logs only in debug builds.

### Changed
- Mask rows keep state and time under the address (domain first, note last); the trailing slot is only the copy button, which turns into a check for 1.2 s. A filter with no matches offers All; an empty account shows the text only. The filter row fades at its end while it can scroll, chip counts use locale digit grouping, the create description is capped at 255 characters.
- Motion pass: no looping blob in the create preview, no 35-role colour cross-fade on theme change, icon swaps start from 0.9 scale.

### Removed
- Dead `Create.forDomain` from the workspace detail pane.

### Build
- `versionCode` 44 → 45, `versionName` "1.18.2" → "1.18.3".

## [1.18.2] — 2026-12-07

### Fixed
- Mask avatars and the row's domain line use the site host: a domain stored as an origin (`https://…`) gave every site-bound mask the initial "H".
- Long addresses in the list are cut in the middle, never at the end: the distinguishing suffix and `@domain` stay visible. On rows narrower than 360 dp the time and state move under the address so typical addresses stay whole.
- No motion on frequent and keyboard-driven actions: copying (detail and list), search typing and clearing, the create preview. Repeated row copies replace the snackbar instead of queueing.
- Unlock waits 120 ms for the haptic instead of 550 ms.

### Added
- Debug-only worst-case fixtures (`adb shell am broadcast -n com.fastmask/.debug.FixtureReceiver --es fixture worst`).

### Build
- `versionCode` 43 → 44, `versionName` "1.18.1" → "1.18.2".

## [1.18.1] — 2026-12-07

### Added
- More from the maker: Seam (icon, taglines in all 20 locales, catalog test).

### Build
- `versionCode` 42 → 43, `versionName` "1.18.0" → "1.18.1".

## [1.18.0] — 2026-12-02

### Added
- Settings: Rate on Google Play row. The review prompt now asks once after a Pro purchase is confirmed.

## [1.17.1] — 2026-12-01

### Fixed
- App lock: a rotation during cold start could save an "unlocked" state the next instance trusted, and a Home press before startup finished went unseen; both now fail closed.
- Session: signing in ends a stored demo (the next cold start was booting into demo), entering the demo drops the token and the account's cached masks and exports.
- Pro: a failed PRO→FREE disk write is retried, purchase waits for the cached entitlement, purchase and restore are mutually exclusive, the buy spinner cannot wedge; an acknowledge failure is retried and reported as "finishing activation" instead of "pending".
- Quick masks: each mask has its own notification and Undo; an undo that times out says it could not be confirmed.
- Masks workspace: back/Esc no longer bounces back into the detail, switching masks no longer stacks history, the create draft resets on every way out; X and switching masks confirm before dropping unsaved edits.
- Detail: background reloads no longer end an in-flight save, stale responses are dropped, "Updated" appears only after the reload lands, the archive dialog is bound to its mask.
- Create: a long pasted prefix is truncated instead of blocking Create; no second mask from a late tap after success.
- Language: on Android 13+ the system per-app language is the source of truth.
- Many smaller races: SingleFlight wedge, older refresh overwriting a newer snapshot (now an atomic file move), in-app update double start and stuck restart dialog, review prompt re-arming, crash-reporting opt-out race, settings export/logout double taps, snackbars blocking event handling, held share lost on a non-share intent, shape-morph rotation drift.

### Build
- `versionCode` 40 → 41, `versionName` "1.17.0" → "1.17.1".

## [1.17.0] — 2026-11-30

### Added
- Dialogs blur the screen behind them (16dp, `DialogProperties.blurBehindRadius`) wherever the device allows cross-window blur; battery saver and devices without it keep the plain scrim. Set once in `HingeAwareDialog`, so every dialog gets it.

### Changed
- Compose BOM 2026.09.00 → 2026.11.01 (Compose 1.13); `material3` 1.5.0-beta02 → 1.5.0 stable, now supplied by the BOM; `compileSdk` 37 → 37.2.
- Mask list search field moved from the deprecated value-based `BasicTextField` to `TextFieldState`, keeping the query hoisted in the ViewModel and its 256-character bound.

### Build
- `versionCode` 39 → 40, `versionName` "1.16.1" → "1.17.0".

## [1.16.1] — 2026-11-28

### Added
- BiteNote, our AI calorie counter, in Settings → More from the maker, with its tagline translated for all 20 locales.

### Build
- `versionCode` 38 → 39, `versionName` "1.16.0" → "1.16.1".

## [1.16.0] — 2026-11-26

### Added
- Adaptive two-pane list-detail workspace on foldables and tablets (width ≥ 600dp and height ≥ 480dp) with drag-handle resizing (hidden across vertical separating hinges), in-pane Detail and Create flows, selection highlight, and empty brand placeholder; phones in portrait and landscape keep the stacked single-pane flow.
- Hinge-aware dialogs (`HingeAwareDialog` / `HingeAwareAlertDialog`) that keep confirmation, language picker, licenses, and lock-unavailable dialogs clear of tabletop and book folds.
- Large-screen productivity support: keyboard shortcuts (`Ctrl+N`, `Ctrl+F`, `Ctrl+C`, `Del`, `Esc`, `↑`/`↓`) with Android's system shortcut helper, pointer focus and hover states, right-click context menu on mask rows, `ActionTooltip` on icon buttons, and cross-window drag-out for masked email addresses.
- Translations for all new adaptive strings across all 20 locales and EN/PL foldable Play Store screenshots.

### Fixed
- State continuity across folding, unfolding, rotation, and process death: search query, filter selection, unsaved edit/create drafts, pending banners, and open dialogs survive configuration changes, and app lock no longer re-prompts during configuration changes.

### Build
- `versionCode` 37 → 38, `versionName` "1.15.0" → "1.16.0".

## [1.15.0] — 2026-11-21

### Changed
- Screen navigation reworked around Material 3 Expressive spatial logic: hierarchical screens (`Welcome ↔ Login`, `List ↔ Detail`, `List ↔ Settings`) slide along the X axis with parallax, depth scrim, edge separation, RTL support and full 1:1 predictive back; modal tasks (`Create`, `Pro`, re-authentication `Login`) rise and dismiss vertically along the Y axis; session entry/exit (`resetTo`) and unlocking the app (`LockScreen`) animate along the Z depth axis (while relocking remains instant for privacy).
- Mask detail screen opens synchronously from RAM cache on frame 0 without a loading spinner flash.
- Unified morphing `+` FAB menu replaces crossfading between two FAB variants; animated state transitions across list states, offline/error banners, search result counts, detail read/edit modes, `StateChip`, button loading states, `WelcomeHero` return, `LoginScreen` token visibility/warnings, `ProScreen` layout changes, `TutorialOverlay` steps, and theme accent palette transitions.

### Build
- `versionCode` 36 → 37, `versionName` "1.14.6" → "1.15.0".

## [1.14.6] — 2026-11-19

### Fixed
- App lock: the unlock prompt only auto-opens while the app is in the foreground, no longer loops after cancelling the device PIN screen, and rotating during the unlock animation does not re-lock.
- Mask detail: saving a URL the server normalizes (figma.com → https://figma.com) settles the draft and closes edit mode; inline errors clear when a new action starts.
- Tutorial overlay keeps its step across rotation; demo tutorial state is read once per session.
- FAB menu: the invisible tap-outside target covers the top app bar, and the collapsed button no longer morphs its icon while fading out; keyboard and navigation-bar insets on list, create and login.
- Layout fixes on the lock, sign-in and Pro screens.

### Build
- `versionCode` 35 → 36, `versionName` "1.14.5" → "1.14.6".

## [1.14.5] — 2026-11-18

### Added
- One-time Google Play rating prompt after the third mask created in a real account (never in demo mode).

## [1.14.4] — 2026-11-15

### Added
- "More from the maker" lists PackMeList, Tessera and Gooseneck.

## [1.14.3] — 2026-11-10

### Added
- "More from the maker" lists BibleMe and TimeNudge.

### Changed
- Every app in "More from the maker" shows its icon.

### Build
- `versionCode` 32 → 33, `versionName` "1.14.2" → "1.14.3".

## [1.14.2] — 2026-11-10

### Fixed
- App lock fails closed: a damaged or unreadable lock setting now keeps the app locked instead of silently turning the lock off. The setting moved to its own store and an armed lock is carried over on update.
- When Fastmail refuses the token, the create and detail screens offer "Sign in with Fastmail" instead of a Retry that could not work.
- A failed Undo no longer shows a Retry button that only reloaded the list.
- Demo masks are dated relative to now, so the demo list shows recent activity again instead of everything being months old.
- The quick-mask shortcut icon fits the adaptive-icon safe zone, so launchers no longer clip it.
- The demo banner lines up with the rows in the mask list.

### Changed
- Errors look and behave the same on the list, create and detail screens; confirm dialogs share one button style.
- Second structural clean-up of the codebase (one error presentation, one confirm dialog, version catalog, generic string names), with unused resources removed.

### Build
- `versionCode` 31 → 32, `versionName` "1.14.1" → "1.14.2".
- Dependencies declared in `gradle/libs.versions.toml`.

## [1.14.1] — 2026-11-09

### Added
- "More from the maker" section in Settings linking to the other apps by the same developer.

### Build
- `versionCode` 30 → 31, `versionName` "1.14.0" → "1.14.1".

## [1.14.0] — 2026-11-07

### Fixed
- The crash-reporting opt-out moved to its own DataStore (`crash_reporting`), migrated once from `settings`; a corrupt file now reads as opted out instead of silently re-enabling collection.
- The mask list refreshes on a repository change signal after every create, edit, toggle and archive, so in-app changes show up even inside the 30-second resume throttle; a cold start fetches once instead of twice.
- A mask created from a share opened on top of Settings, Pro or Detail now posts its confirmation to the list entry instead of the screen underneath.
- The detail avatar uses the same initial as the list row.
- The demo repository normalises `forDomain`, clears `url` on `""` and rejects invalid origins like the real account.
- Quick Mask only says the address was copied when the clipboard write succeeded.
- The list never re-shows an archive undo it has just handled.

### Changed
- Internal restructure: one `SessionRepository` owns sign-in, demo and account data; pass-through use cases removed; `JmapApi.call()` and `FastmailEndpoints`; one crash-reporting class; one Pro gate and accent table; typed `UiError`; list and detail screens split by responsibility; shared form fields, toggles and motion primitives.
- The create form trims description, domain and URL like the detail editor, and the prefix field drops characters Fastmail rejects as you type.
- Losing Pro mid-session returns the accent to wallpaper colours immediately.
- Tests: source-text "wiring" tests replaced by behavioural unit and instrumented tests (sharing, clipboard privacy, accessibility, export confirmation, notification channel).

### Build
- `versionCode` 29 → 30, `versionName` "1.13.3" → "1.14.0".

## [1.13.3] — 2026-11-03

### Fixed
- Signing in and signing out now clear the encrypted mask cache, exported CSVs, and stored token on `Dispatchers.IO` instead of the UI thread after the session request returns.
- Quick Mask *Undo* bounds its network call below the 10-second `BroadcastReceiver.goAsync()` window so a hung connection cannot trigger a system ANR, and releases the undo latch on timeout so the action can be retried.
- ViewModel initialization reads the cached `AppMode` in memory once startup has resolved it, avoiding main-thread `runBlocking` calls on DataStore.
- Restoring the saved app language on cold start suspends on `Dispatchers.IO` and applies `AppCompatDelegate.setApplicationLocales` on the main thread only when the locale actually differs.
- The open-source licenses dialog loads and reflows bundled license texts on `Dispatchers.IO` with pre-compiled regular expressions instead of blocking the first frame of composition.
- Clipboard writes in Quick Mask run on the main thread and are guarded against OEM/background clipboard exceptions so a clipboard error after a mask is created can never suppress the confirmation notification or its *Undo* action.
- `JmapApi` ties its cached session and `accountId` to the token that fetched them so a token change re-fetches the session even without an explicit `clearSession()`.
- `DemoMaskedEmailRepositoryImpl` resets its match flag on each `MutableStateFlow.update` CAS retry and performs `destroyMaskedEmail` atomically.
- Launching the system share chooser for a CSV export is guarded inside `runCatching`.

### Changed
- `MaskedEmailCache` lazily reuses its Android Keystore `MasterKey` and keeps an in-memory mirror validated against the cache file's owner, size, and modification time, avoiding full file decryption and JSON parsing every time the detail screen opens.
- The mask list computes per-filter counts in a single remembered pass, filters masks in one pass without intermediate list allocations, caches the ICU `RelativeDateTimeFormatter` per locale, and keys row timestamps on their coarse relative-time bucket so refreshes do not reformat unchanged rows.
- `ProViewModel` fetches product details and refreshes purchase state concurrently; `PurchaseSecurity` caches the decoded RSA `PublicKey`; `MaskAvatar` reuses a static polygon list; `CreateMaskedEmailViewModel` validates ASCII prefixes without recompiling a `Regex` on every keystroke.
- Removed overly broad R8 `-keep` rules for `Companion` objects and `@Composable` functions in `proguard-rules.pro` so release builds can shrink and inline unused code.

### Build
- `versionCode` 28 → 29, `versionName` "1.13.2" → "1.13.3".

## [1.13.2] — 2026-11-02

### Fixed
- Archiving says "archive" in every language. Eighteen translations called it "delete" and warned the action could not be undone; archived masks can always be restored.
- Relative times ("5 months ago") read naturally in every language instead of English abbreviations like "vor 5mo"; they now come from the system's localized formatter.
- Landscape gives the list most of the screen; on tablets and other wide windows, lists and forms keep a readable width.
- The demo banner stays compact at large font sizes.
- The Pro screen celebrates only a purchase made on it, not an existing Pro owner opening it.

### Changed
- The bundled Google Sans Flex font is subset to the axes and scripts the app uses (3.9 MB → 253 KB), shrinking the download.

### Build
- `versionCode` 27 → 28, `versionName` "1.13.1" → "1.13.2".

## [1.13.1] — 2026-11-01

### Fixed
- Mask addresses in the list wrap only before the "@" (1.13.0 could split them inside the name, e.g. "sharp" / ".flame138@…").
- The sign-in screen no longer reads the clipboard on its own. Android 12+ showed "FastMask pasted from your clipboard" every time the screen resumed; the clipboard is now read only when you tap Paste.
- The mask filters always fit on a phone: when the counts do not fit (e.g. Polish), they are dropped instead of cutting off the last filter; only at very large font sizes does the row scroll.
- While scrolling the list, the search and filters sit in one header with the app bar instead of being glued under it.

### Build
- `versionCode` 26 → 27, `versionName` "1.13.0" → "1.13.1".
- `tools/play/PlayListing.ts` reads and replaces the Play store listing over the Play Developer API.

## [1.13.0] — 2026-11-01

### Changed
- Full Material 3 Expressive redesign of every screen: `MaterialExpressiveTheme` with the expressive motion scheme, spring-driven navigation (shared axis, predictive back) and a list-row to detail container transform, connected button groups, segmented lists, flexible app bars, `LoadingIndicator`, a FAB menu, and `MaterialShapes` that morph with state.
- Colors now come from the wallpaper (dynamic color, Android 12+). FastMask Pro's accents are five seed color themes (Amber, Ink, Sage, Plum, Cobalt) with generated tonal schemes; Amber is the fallback below Android 12.
- Typography is Google Sans Flex, bundled as a variable font; emphasized headlines use its rounded axis.
- New Cookie @ launcher icon with a themed (monochrome) layer, matching splash screen in light and dark.
- Masks are grouped by when they were created; filters show counts.

### Added
- "Random mask" in the + menu creates a fresh address in one tap.
- Settings › About › Open-source licenses (Google Sans Flex, SIL OFL 1.1; Material Symbols glyph, Apache 2.0).

### Fixed
- Mask addresses, status toggles and state chips stay readable at large font sizes; the create button's accessible name matches its label.
- A refresh or reload requested while another fetch is running is queued instead of dropped, so new masks and saved edits always appear.
- Free users can pick the wallpaper color option.

### Build
- `versionCode` 25 → 26, `versionName` "1.12.0" → "1.13.0".
- AGP 9.5 (built-in Kotlin), Gradle 9.6 with a pinned distribution checksum, compileSdk 37, Hilt on KSP, Compose BOM 2026.09.00, Material 3 1.5.0-beta02, Navigation 2.9.8.

## [1.12.0] — 2026-08-26

### Changed
- Replaced the launcher, monochrome, round and Quick Mask artwork with a new visual identity and refreshed the Material 3 shape language.
- Updated the stable Compose stack and Material 3 to 1.4.0; experimental Material 3 Expressive APIs remain intentionally excluded from the production build.
- Fastmail metadata now follows the Masked Email contract: domains are sent as HTTP(S) origins, descriptions are explicit, deep links can be cleared with JSON `null`, and partial `/set` responses preserve client-supplied fields.
- Google Play Billing fetches current product details before purchase and reports Billing 8 per-product fetch failures instead of hiding the paywall silently.
- Migrated Crashlytics from the discontinued Firebase KTX artifact to the maintained main module and current Firebase BoM.

### Fixed
- Interrupted immediate Play updates are always resumed, a failed-to-start update flow is not treated as active, and only an explicit user cancellation suppresses that version.
- JMAP `rateLimit` errors now produce a retryable, specific UI error; ambiguous Masked Email account discovery now fails safely.
- Crash-reporting copy now states Firebase's real opt-out behavior: the preference and queued-report deletion request are immediate, while automatic collection is disabled on the next app launch.

### Build
- `versionCode` 24 → 25, `versionName` "1.11.0" → "1.12.0".
- Restored the Gradle 8.11.1 wrapper supported by AGP 8.10.1 and made CI exercise the release AAB path.

## [1.11.0] — 2026-08-24

### Added
- **The app now offers updates itself.** When a new version is on Google Play, the app shows Play's update offer; the download runs in the background and the app stays usable, then a small dialog asks to restart. Declining a version silences exactly that version, never the next one. Urgent releases (publisher-marked, or when the installed build is more than two weeks behind) use Play's blocking update flow instead. Nothing about it is reported anywhere — the only thing remembered, on the device, is which version you said no to.

## [1.10.2] — 2026-08-04

### Fixed
- **The welcome screen crashed on some devices instead of opening.** The app icon on that screen was drawn from the launcher artwork, which ships only as density-specific images. Google Play splits an app bundle by screen density, so a device that ends up without its matching piece — a sideloaded install, an incomplete restore — had nothing to draw and the app died on its first screen. The icon is now a vector that travels with every install, and the splash screen, which had the same dependency, was moved to it as well.

## [1.10.1] — 2026-07-27

Fifth audit pass. 442 → 446 unit tests, 16 → 19 instrumented. Full reports in `AUDIT_REPORT.md`, `UX_RECOMMENDATIONS.md` and `CHANGELOG_AGENT.md`.

### Fixed
- **"Archive mask" destroyed the mask instead of archiving it.** The button sent JMAP `destroy` — permanent removal — while its own confirmation dialog promised "You can restore it later" and the list offered an Undo that could never work. Archiving is now a state change the account keeps, so archived masks appear under the *Archived* filter and can be restored. Quick-create *Undo*, which really does mean "remove the mask I just made by mistake", is the only thing left that destroys.
- **The app lock switched itself off when Pro lapsed** — but only halfway. A cold start came up unlocked while returning from the background still demanded a fingerprint, and Settings drew the switch as off the whole time. A lock you turned on stays on; Pro still gates turning it on.
- **The quick settings tile created a mask per tap.** Three quick taps meant three real masks, one notification, and an Undo for only the last of them.
- **Archiving offered Undo only once per visit to the list.** Every later archive passed in silence, and the stale one could resurface as a snackbar after a rotation.
- **A corrupt settings file crashed the app on every launch** instead of falling back to defaults.
- **The offline snapshot was not tied to an account.** Signing in as someone else without a clean sign-out could show the previous account's masks as your own offline data.
- **Backing out of a screen cancelled the request it had already sent** — a mask created but never shown, or an archive with no Undo.
- Encrypting and writing the whole mask list ran on the UI thread on every refresh, along with the token read.
- A CSV export could sit in the cache indefinitely: the documented one-hour retention only ran on the *next* export.
- A release build with no Play licence key treated every purchase as verified instead of unverified.
- Backup exclusion rules covered the API token but not the offline mask snapshot.
- The privacy policy said log-out removed local preferences; it removes the token, the snapshot and cached exports, and deliberately keeps language and appearance settings.

### Accessibility
- Text fields had no visible border: 1.15:1 against the page in light, 1.04:1 in dark. Field borders now meet the 3:1 WCAG asks of an interactive component, without repainting the rest of the palette.
- Buttons replaced their own label with "…" while working, which a screen reader read as "ellipsis, button". The label stays and progress is announced instead.
- Filter chips, the detail-screen copy button, the tutorial's *Skip* and the Active/Off segment were 30–38dp touch targets; all are 48dp now, with no change to how they look.
- The tutorial overlay blocked touch but not screen readers, which kept walking the list behind it. It is now modal for both.
- Validation errors are attached to the field they describe, so "invalid entry" is announced.
- The offline banner — the app admitting the list may be stale — is announced when it appears.
- Screen titles are marked as headings.
- The counter inside a selected filter chip was 3.27:1 at 10sp, the lowest contrast in the app.
- The language dialog no longer uses a fixed height that can overflow at a 200% font scale.

### Build
- `versionCode` 21 → 22, `versionName` "1.10.0" → "1.10.1".
- `gradle.properties` no longer pins an absolute JDK path from one contributor's machine; the Gradle daemon needs JDK 17–21 via `JAVA_HOME` or `~/.gradle/gradle.properties`.

## [1.10.0] — 2026-07-27

### Added
- **A mask without opening the app.** A share target (share a page from the browser), a quick settings tile and a long-press app shortcut each create a mask and copy it to the clipboard. The confirmation notification offers *Open* and *Undo*; the address itself stays out of the notification and the toast.
- **Token setup wizard on the sign-in screen.** Numbered steps, a direct link to Fastmail's API token settings, a paste button, and a warning when the pasted text does not look like a Fastmail token. A token that authenticates but lacks the *Masked Email* permission now says exactly that instead of failing generically.
- Crash reports. If the app crashes, technical diagnostics go to Firebase Crashlytics so the bug can be fixed. On by default, switchable off in Settings → *Crash reports*.

### Build
- `versionCode` 20 → 21, `versionName` "1.9.0" → "1.10.0".

## [1.9.0] — 2026-07-25

Backlog after the fourth audit pass. 124 → 143 unit tests, plus the app's first 12 instrumented tests.

### Added
- **The mask list works offline.** The last successful fetch is kept as an encrypted snapshot (Keystore-backed, the same protection the API token gets) and shown when there is no network, labelled "Offline · updated X ago". It is dropped on sign-out. Cache failures are soft: a missing or corrupt snapshot behaves exactly as before this existed.
- First instrumented tests: welcome → demo, create, archive with undo, search, settings, and screen-reader labelling, driven through the real Activity and navigation graph.

### Fixed
- **Screen readers announced every icon button as a bare "Button"** — back, settings, copy, archive. The shared component named the click action but never the control itself.
- **Screen readers announced every form field as a bare "Edit box"**: the visible label is a separate element with no semantic link to the input.
- **"Try demo" after a sign-out reopened the previous demo's edits** instead of the pristine seed list, contradicting the documented behaviour.
- Creating a mask kept the form on screen for the full confirmation snackbar (~10 s) before returning to the list. The confirmation, with its Copy action, now appears on the list where the new mask is.
- Deprecated edge-to-edge window attributes removed (`statusBarColor`, `navigationBarColor`, `windowLightStatusBar`), which Google Play flagged on 1.8.2. The lock screen — the only screen without a Scaffold — now applies system-bar insets.
- A second unlock prompt can no longer cancel the first one.
- A CSV export no longer outlives the sign-out that should have ended access to it.
- Pull-to-refresh arriving during a background refresh no longer starts a second, racing fetch.
- The stored Pro proof is refreshed when the purchase token changes while the entitlement holds.

## [1.8.2] — 2026-07-24

Fourth audit pass (see `AUDIT_REPORT.md`, `CHANGELOG_AGENT.md`) — 7 fixes plus 3 UX quick wins, no P0. 114 → 124 unit tests.

### Fixed
- **Contact, Privacy Policy and Terms links did nothing on Android 11+.** `resolveActivity()` is package-visibility filtered since API 30 and the manifest declared no `<queries>`, so it reported "no handler" for `mailto:` and `https:` even with apps installed — and the failure was silent. The Privacy/Terms case was a regression introduced in 1.8.1; the Contact case had been broken since January.
- **13 strings appeared in English in all 19 translated locales**, including the sign-out and discard-changes confirmations. They had been added with `tools:ignore="MissingTranslation"`, which silenced Lint.
- **18 locales rendered a raw `%s`** on the mask detail screen: `email_detail_last_message` became a bare label but the translations kept the old "Label: %s" sentence form.
- A failed sign-in no longer clears the pasted API token when the failure is retryable (no network, 429, 5xx). An auth rejection (401/403) still clears it.
- Entering demo mode no longer crashes the app if the settings write fails.

### Changed
- The copy snackbar names the address that was copied.
- A failed CSV export reports the actual cause (network, rate limit, server, or a file-write failure) instead of one generic message.
- The list header uses `<plurals>`, so Polish, Russian and Ukrainian inflect the count correctly.

### Build
- `assembleRelease` / `bundleRelease` now **refuse to produce a signed build without a Play licence key**, which would otherwise ship with purchase signature verification silently disabled. Unsigned CI builds are unaffected.

### Tests
- New `TranslationCompletenessTest`: fails on a missing key in any locale, on an English sentence surviving into a translation, and on a translation whose format arguments disagree with the default. All three were verified by deliberately reintroducing the bugs they guard against.

## [1.8.1] — 2026-07-24

Third audit pass (see `AUDIT_REPORT.md`, `CHANGELOG_AGENT.md`) — 20 fixes, no P0/P1, all P2/P3. 101 → 114 unit tests.

### Security
- **Play purchases are now cryptographically verified** — a purchase unlocks Pro only when Google Play's signature validates against the app's RSA key, so a forged or replayed purchase on a modified device can no longer unlock Pro.
- CSV export neutralizes formula characters even behind leading whitespace (OWASP), and a newly created mask copied from the create screen is flagged sensitive on Android 13+.

### Fixed
- Edits typed in the detail screen are no longer discarded by the reload that follows a save or state toggle.
- The paywall's Buy button can no longer spin forever if Play returns an unusual buy-flow result.
- A rare storage write failure (e.g. full disk) no longer crashes the app on sign-out, language change, or toggles.
- The list no longer fires duplicate refreshes on rapid re-entry.

### Changed
- Mask state is announced to TalkBack on the list (was conveyed by color alone); search field, demo-banner "Sign in", and the create screen's state selector are properly labeled for screen readers.
- Prompt before discarding unsaved edits (create + detail) and before signing out.
- The list distinguishes "no masks yet" from "no matches for this search/filter".
- Archiving shows a progress indicator; prefix validation messages are localizable.
- Dark-theme default accent brightened so accent text meets WCAG AA contrast.

## [1.8.0] — 2026-07-23

Full technical audit (see `AUDIT_REPORT.md`) plus every fix from its backlog.

### Fixed
- **Undo after archiving works again** — the "Archived — Undo" snackbar was dismissed after a single frame by its own consume signal, so the action could never be tapped. It now stays up for ~10 s, and a failed undo shows an error instead of silently keeping the mask archived.
- Undo restores the mask to its **pre-archive state** — a disabled mask no longer comes back accepting mail.
- Billing: a buy-flow update that doesn't contain the Pro purchase no longer downgrades the cached entitlement (only an authoritative Play query may); purchase updates are emitted in listener order.
- Billing: the entitlement is reconciled with Play on every return to the foreground — pending purchases completed in the background unlock without restarting the app, and failed acknowledgements retry well within Play's refund window (also with the monetization kill-switch off).
- App lock: fixed a bypass after background process death on Android 8.0/8.1 (saved state predating the re-lock was trusted); locking no longer destroys the navigation back stack, so a half-typed form survives a lock/unlock cycle.
- Pro accents are legible in the dark theme — brightened per-theme variants (the deep light-theme colors rendered at 1.7–2.8:1 on dark surfaces, with Ink nearly invisible as cursor/FAB).
- CSV export: leading CR/LF are neutralized like other formula lead characters (OWASP); export files are timestamped and only cleaned up after an hour, so a slow share target keeps a valid file.
- Copied masked addresses are flagged sensitive on Android 13+ (no plaintext in the clipboard preview) and the clip label is localized.

### Changed
- Buy, Restore and CSV export show an in-flight spinner instead of looking frozen.
- Pending-payment message explains the expected wait; dialogs that apply choices instantly say "OK" instead of "Cancel" (all 20 languages).
- Accessibility: accent/language pickers announce the current selection (radio semantics), settings toggles are single Switch-role targets, the settings chevron mirrors in RTL, paywall legal links have 48 dp touch targets.
- Stale purchase events no longer replay when reopening the paywall; paywall-closed analytics counts gesture back too.

### Internal
- `androidx.security:security-crypto` 1.1.0-alpha06 → 1.1.0 stable.
- Unit tests 87 → 92; `local.properties` untracked from git.
- `versionCode` 16 → 17, `versionName` "1.7.3" → "1.8.0".

## [1.7.3] — 2026-07-22

### Changed
- **Target API level bumped to 36 (Android 16)** to meet Google Play's requirement taking effect August 31, 2026 (target API must stay within one year of the latest Android release). No behavioural changes for users.

### Internal
- `compileSdk`/`targetSdk` 35 → 36, `android.suppressUnsupportedCompileSdk` 35 → 36 (AGP 8.5.2 / Gradle 8.9 unchanged).
- `versionCode` 15 → 16, `versionName` "1.7.2" → "1.7.3".

## [1.7.2] — 2026-07-19

### Changed
- **New app icon** — an amber domino mask on the warm parchment background, replacing the `@`-with-a-face glyph. All layers regenerated (adaptive foreground, monochrome/themed, legacy + round mipmaps, Play Store 512px); splash screen picks it up automatically.

### Internal
- `versionCode` 14 → 15, `versionName` "1.7.1" → "1.7.2".

## [1.7.1] — 2026-07-19

### Fixed
- CSV export hardening: fields starting with spreadsheet formula characters (`=`, `+`, `-`, `@`, tab) are neutralized with a leading apostrophe (OWASP CSV-injection mitigation), so a mask note never executes as a formula in Excel/Sheets.
- Export cache keeps a single file — previous exports are deleted before writing a new one.

### Internal
- `versionCode` 13 → 14, `versionName` "1.7.0" → "1.7.1". (1.7.0/vc13 reached internal testing only.)

## [1.7.0] — 2026-07-19

### Added
- **FastMask Pro** — an optional, one-time purchase (Google Play Billing 8.3.0) that supports development and unlocks:
  - **Accent themes** — five accents (Amber, Ink, Sage, Plum, Cobalt), all WCAG-AA compliant, applied instantly without restart.
  - **Biometric app lock** — optional fingerprint/credential gate when opening the app; content is never composed behind the lock screen.
  - **CSV export** — share all masks (including archived) as an RFC-4180 CSV via the system share sheet; no storage permissions.
- Pro screen with price fetched from Google Play, purchase, restore, and clear offline/unavailable states. No dark patterns: no timers, no forced paywalls, back always works.
- Terms of use page (`terms.html`) on the project site.

### Unchanged (by design)
- **Every feature that existed before 1.7.0 stays free, forever.** Pro only adds new extras.
- **Still zero tracking** — no analytics SDK was added; the monetization funnel is instrumented locally (debug builds only) and revenue metrics come from Play Console.

### Internal
- Billing architecture: `BillingDataSource` abstraction → `ProRepository` as the single entitlement source of truth; Play is authoritative, DataStore caches the last verified state for offline; acknowledge-before-unlock; pending purchases stay locked; downgrade only on an authoritative empty answer.
- `MONETIZATION_ENABLED` build flag as a kill switch (hides every Pro entry point).
- 36 new unit tests (86 total): purchase/cancel/pending/offline/restore/downgrade/double-tap, paywall gating, CSV escaping.
- New strings localized across all 20 languages.
- `versionCode` 12 → 13, `versionName` "1.6.0" → "1.7.0".

## [1.6.0] — 2026-07-19

### Added
- **Quick-copy on the list** — a copy button on every mask card copies the address straight to the clipboard, no need to open the mask first.
- **Undo archive** — archiving a mask now shows an "Undo" snackbar on the list; one tap restores it.

### Fixed
- Editing a mask and clearing the note, domain, or URL now actually clears it (was silently reverted by the server).
- Rapid double-taps on Create/Login/Save/Archive no longer fire duplicate requests (could create duplicate masks).
- Corrupted secure storage (encryption keyset) no longer crash-loops the app on launch — it recovers by requiring a fresh sign-in.
- One-time navigation events (e.g. after login/create) are no longer lost when the screen rotates mid-request.
- The "Active" filter now matches its count (includes pending masks).
- Archiving now verifies the server confirmed the change instead of assuming success.
- Network and auth errors show clear, localized messages instead of raw technical text.

### Changed
- App startup does its storage work off the main thread for a smoother launch.
- Muted text (timestamps, labels) darkened/lightened to meet WCAG AA contrast.
- Larger touch targets on icon buttons; filter chips announce their selected state to screen readers.

### Localization
- Completed translations across all 20 languages (previously ~34% of strings fell back to English in 18 locales); fixed Chinese never resolving.

### Internal
- Added a unit-test suite (50 tests) covering JMAP parsing, sort/filter, error mapping, and the fixes above.
- `versionCode` 11 → 12, `versionName` "1.5.2" → "1.6.0".

## [1.5.2] — 2026-05-14

### Fixed
- App icon foreground now respects the Android adaptive-icon safe zone — the `@` glyph was bleeding to the canvas edges and got clipped by launcher masks; it is now scaled to ~64% of the canvas with proper margin.
- Opaque-black corners removed from the icon foreground PNGs — they showed as black fragments on the Welcome screen and splash screen, where the drawable is rendered unmasked. Corners are now fully transparent.
- Monochrome (themed) icon layer regenerated with the same safe-zone treatment.
- Play Store icon (`marketing/play/icon-512.png`) rebuilt full-bleed on the cream background with no black corners.

### Changed
- `versionCode` 10 → 11, `versionName` "1.5.1" → "1.5.2".

## [1.5.1] — 2026-05-11

### Added
- ProGuard rules for Hilt/Dagger and Jetpack Compose — prevents R8 from stripping DI-generated classes and Composable runtime metadata in release builds.
- `isShrinkResources = true` in the release build type — drops unused drawable/string resources alongside R8 dead-code elimination.
- Privacy Policy hosted at `https://pawelorzech.github.io/FastMask/privacy.html` — required for Google Play submission.
- Google Play store listing copy (English + Polish) in `marketing/copy/`.

### Changed
- `versionCode` 6 → 7, `versionName` "1.5" → "1.5.1".

### Operational
- First release prepared for Google Play distribution (closed testing track).

## [1.5] — 2026-04 (April 2026) — Security hardening

- Removed unconditional HTTP body logging; release builds emit zero network logs.
- Release signing config no longer falls back to the debug keystore.
- `android:allowBackup="false"` — app data excluded from Android cloud backup.
- Network Security Config restricts `api.fastmail.com` to the system CA store.
- Added `FLAG_SECURE` + `filterTouchesWhenObscured` — screens blanked in screenshots/recording.

## [1.4] — 2026-04 (April 2026)

- Complete UI overhaul: warm-ink palette, Instrument Serif headings, JetBrains Mono addresses.
- Sort by activity (`lastMessageAt`) instead of creation date.
- Archive instead of Delete — masks can be restored.
- 20-language localization.
