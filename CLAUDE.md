# CLAUDE.md

Last verified: chore/compose-113 | 2026-11-30

This codebase is yours: what it's for and how it's built are your call, and you'll keep building on it.

Android app (Kotlin, Compose, Hilt, Retrofit) for Fastmail Masked Email over JMAP. Package `com.fastmask`, compileSdk 37.2, targetSdk 36, minSdk 26, AGP 9.5 (built-in Kotlin 2.2.20, Hilt on KSP), Gradle 9.6, JDK 17-21 (see `AGENTS.md` for JDK and `google-services.json` caveats). UI is Material 3 Expressive on Compose BOM 2026.11.01 (Compose 1.13, `material3` 1.5.0 from the BOM).

## To-dos live in Fizzy

Last verified: 2026-12-01

Paweł 2026-12-01: Flyt zamrożony (tag `sunset-2026-12-01` w repo Flyt), backlog apek żyje w self-hostowanym Fizzy na https://kanban.orzech.me (konto 2). Tablica tej apki: **„FastMask”** (board `03hc6ybjx8ayxtpquyfduwbh5`), kolumny **Do zrobienia** `03hc6yblljf0mxvqqozfa9jju` → **W robocie** `03hc6ybntaac6v0p129u7qk5p` → **Czeka na Pawła** `03hc6ybqkmm8rrbq84e5ueqqb`. CLI `fizzy` (profil `orzech` domyślny), zawsze `--json`. Pełny przebieg: skill `fizzywork`.

- **„działaj”, „kontynuuj”, „co dalej”, "continue" (bez innego zadania): pierwsza komenda `fizzy card list --board 03hc6ybjx8ayxtpquyfduwbh5 --column 03hc6yblljf0mxvqqozfa9jju --sort oldest --all --json`.** Złote karty pierwsze, potem najstarsze. Karty w „Czeka na Pawła” czekają na jego decyzję: wypisz je, nie rób. Karta odsyła do pliku (ISA.md, HANDOFF.md, plan) → przeczytaj go. Pusto → powiedz i zapytaj, co dalej. Stare listy zadań w ISA/HANDOFF/docs przegrywają z Fizzy.
- **Nowa robota, od razu gdy się pojawi** (bug, pomysł, follow-up, uwaga Pawła, krok na następną sesję): `fizzy card create --board 03hc6ybjx8ayxtpquyfduwbh5 --title "…" --description "kontekst, pliki, źródło" --json`, potem `fizzy card column <nr> --column 03hc6yblljf0mxvqqozfa9jju` i ewentualnie `fizzy card tag <nr> --tag <tag>`. Żadnych nowych list w plikach repo, Linearze ani Akiflow.
- **Praca nad kartą:** `fizzy card self-assign <nr>` + `fizzy card column <nr> --column 03hc6ybntaac6v0p129u7qk5p` przed startem (karta już w W robocie i przypisana = robi ją inny agent, weź inną), postęp `fizzy comment create --card <nr> --body "…"`, koniec: komentarz „co zrobione, jak sprawdzone, sha” i `fizzy card close <nr>`. Nieaktualne: komentarz + `fizzy card postpone <nr>`, nigdy delete.
- **Decyzja Pawła:** w sesji na żywo AskUserQuestion; agent bez Pawła przenosi kartę do „Czeka na Pawła” (`fizzy card column <nr> --column 03hc6ybqkmm8rrbq84e5ueqqb`) i pisze komentarz „Pytanie: … A) … B) …, rekomendacja: …”.

## Commands

```bash
./gradlew assembleDebug                      # debug APK -> app/build/outputs/apk/
./gradlew assembleRelease                    # R8-minified release
./gradlew testDebugUnitTest lintDebug        # fast verify gate, run after every change
./gradlew connectedDebugAndroidTest          # instrumented, needs emulator/device
```

## Architecture

MVVM over a small domain layer, under `app/src/main/java/com/fastmask/`:

- `domain/`: models and rules (`MaskedEmail`, `EmailState`, `Session`, `Accent`, `MaskPrefix`, `MaskCsv`, share parsing), repository interfaces, domain failures. No Android types except `Activity` in `ProRepository.purchase`. ViewModels call repositories directly; the tile/shortcut feature (`QuickMaskCreator` and its decision table) lives in `quickmask/`, depending on domain interfaces only.
- `data/`: `api/` (JMAP client, one `call()` per method, `FastmailEndpoints`), `session/` (`SessionRepository`: sign-in, demo, sign-out and the account data they create or wipe), `repository/` (real + in-memory demo masks behind one dispatcher; mutations run in the app scope and announce `changes`), `local/` (DataStore settings, token, caches), `billing/`, `crash/` (`CrashReporting`, own DataStore), `update/` (in-app updates).
- `ui/`: feature screens + ViewModels; shared pieces in `ui/components/` (M3E in `expressive/`), routes and their argument names in `ui/navigation/NavRoutes`.
- `core/`: qualifiers, `runSuspendCatching`, `SingleFlight`, hashing, `platform/` (clipboard, external intents). `di/`: Hilt modules. `quickmask/`: notification/tile quick-create.

- State: `StateFlow<UiState>` for state, Channel-backed `Flow<Event>` for one-shot events (navigation, logout).
- API: JMAP with Bearer token; the session is cached as one value after the first call.
- Tokens live in EncryptedSharedPreferences. `TokenStorage` must stay lazily initialized, otherwise Hilt injection breaks.

## Frontend Theme

- **Palette:** Material You. Wallpaper dynamic color on API 31+ (`Accent.DYNAMIC`, the default); Pro seeds Amber/Ink/Sage/Plum/Cobalt are generated schemes in `ui/theme/SeedSchemes.kt` (`bun tools/seed-schemes/gen.ts`), Amber is the < API 31 fallback. Use `MaterialTheme.colorScheme` roles only. Status: Active=primaryContainer, Pending=tertiaryContainer, Off=surfaceContainerHighest, Archived=errorContainer.
- **Type:** Google Sans Flex, bundled variable font (`res/font/google_sans_flex.ttf`, OFL; GMS downloadable fonts do NOT serve it). `*Emphasized` display/headline styles turn the ROND axis up.
- **Shapes:** M3 Expressive shape scale; identity comes from `MaterialShapes` (cookie, clover, sunny, burst) via `MaskAvatar`/`StateMorphAvatar`; grouped rows use `SegmentedRow` (20dp outer / 4dp inner, press morphs).
- **Density:** 16dp gutters, segmented lists with 2dp gaps, 56dp primary buttons, 48dp touch targets.
- **Motion:** `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`; springs from `MaterialTheme.motionScheme` only, never `tween`. Screen navigation is governed by `NavMotion`: horizontal X push/pop (with depth scrim, edge separation, RTL `SlideDirection` and predictive back), vertical Y modals for Create/Pro/re-auth, and depth Z session boundary + lock reveal; detail reads from RAM cache synchronously on frame 0 (`peekMaskedEmail`). Infinite shape morphs must go through Compose infinite-animation APIs so tests/accessibility can idle. Brand mark: Cookie @ icon (`tools/brand/icon.ts`).

## Gotchas

- 20 locales in `res/values-*/strings.xml`; in-app language switch uses AppCompatDelegate (no restart).
- Release uses R8; rules in `app/proguard-rules.pro` keep Kotlinx Serialization/JMAP models, Tink and Retrofit/OkHttp. Any new serialized model needs a keep check on a release build.

## Commit messages

`Add:` / `Fix:` / `Update:` / `Refactor:` prefix, then the description.
