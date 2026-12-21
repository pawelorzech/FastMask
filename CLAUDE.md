# CLAUDE.md

Last verified: chore/compose-113 | 2026-11-30

This codebase is yours: what it's for and how it's built are your call, and you'll keep building on it.

Android app (Kotlin, Compose, Hilt, Retrofit) for Fastmail Masked Email over JMAP. Package `com.fastmask`, compileSdk 37.2, targetSdk 36, minSdk 26, AGP 9.5 (built-in Kotlin 2.2.20, Hilt on KSP), Gradle 9.6, JDK 17-21 (see `AGENTS.md` for JDK and `google-services.json` caveats). UI is Material 3 Expressive on Compose BOM 2026.11.01 (Compose 1.13, `material3` 1.5.0 from the BOM).

## To-dos live in Plane

Last verified: 2026-12-21

Backlog apki żyje w self-hostowanym Plane: https://plane.orzech.me/orzech/projects/4312a3af-7427-4dc2-9de5-d6a65829995e/issues (workspace `orzech`, projekt **„FastMask”**, identyfikator **`FMASK`**, klucze `FMASK-N`). Plane zastąpił Fizzy 2026-12-21, karty przeniesione 1:1 (stopka „Z Fizzy … karta #N” + komentarz „Historia z Fizzy”). CLI: `bun ~/.claude/LIFEOS/TOOLS/Plane.ts` (dalej `plane`; domyślnie działa jako agent Jarvis, token w Keychainie, nigdy w repo), alternatywnie MCP `plane`. Pełny przebieg: skill `planework`.

- **„działaj”, „kontynuuj”, „co dalej”, "continue" (bez innego zadania): pierwsza komenda `plane list FMASK`.** Pilne pierwsze, potem najstarsze. Pozycje w „Czeka na Pawła” czekają na jego decyzję: wypisz je, nie rób. „Maybe?” = nowe, np. z telefonu: przetriażuj do „Do zrobienia” albo zapytaj. Pozycja odsyła do pliku (ISA.md, HANDOFF.md, plan) → przeczytaj go. Pusto → powiedz i zapytaj, co dalej. Stare listy zadań w ISA/HANDOFF/docs przegrywają z Plane.
- **Nowa robota, od razu gdy się pojawi** (bug, pomysł, follow-up, uwaga Pawła, krok na następną sesję): `plane create FMASK --title "…" --description "kontekst, pliki, źródło" [--label bugi]`. Żadnych nowych list w plikach repo, Linearze ani Akiflow.
- **Praca nad pozycją:** `plane claim FMASK-N` przed startem (przypisuje Jarvisa i daje „W robocie”; odmawia, gdy inny agent wziął ją mniej niż 2 h temu: weź inną). Postęp `plane comment FMASK-N --body "…"`. Commit z kluczem w temacie (`FMASK-N: …`), PR z kluczem w tytule, potem `plane link FMASK-N <url PR albo commita>`. Koniec: `plane close FMASK-N --body "co zrobione, jak sprawdzone, sha"`. Czeka na kogoś z zewnątrz (review Google, API): `plane block FMASK-N --body "…"`. Nieaktualne: `plane move FMASK-N "Anulowane" --body "dlaczego"`, nigdy delete.
- **Decyzja Pawła:** w sesji na żywo AskUserQuestion; agent bez Pawła: `plane wait FMASK-N --body "Pytanie: … A) … B) …, rekomendacja: …"`.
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
