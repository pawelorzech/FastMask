---
task: Przegląd UI według skilli emil-* (break-ui, motion review) + checklista startowa
project: FastMask
slug: fastmask-ui-pass-2026-12
phase: verify
progress: 3/3
started: 2026-12-07T14:40:00+01:00
updated: 2026-12-07T15:45:00+01:00
---

# ISA: FastMask, przegląd UI 2026-12

Last verified: ui-pass-2026-12 | 2026-12-07

> Poprzedni ISA (monetyzacja, lipiec 2026) w `Plans/isa-archive/2026-07-19-monetization-ISA.md`.
> Backlog z tego przeglądu żyje w Fizzy (tablica FastMask, tag `ui-pass-2026-12`, karty #274–#295), nie w tym pliku.
> Artefakt z filmami przed/po: https://claude.ai/artifact/TtWdUQ21tvkLo7UVFx3qTP

## Problem

UI było projektowane na życzliwych danych demo (krótkie adresy, gołe hosty w domenie). Nie było przeglądu ruchu pod kątem częstotliwości akcji ani checklisty startowej z dowodami.

## Zakres

Lista masek, wyszukiwanie, szczegóły i edycja, tworzenie, widoki filtrów (aktywne / wył. / archiwum), foldable. Naprawiamy tylko Broken (break-ui), Block (motion review) i BRAK w punktach 1–8 checklisty. Reszta to karty w Fizzy. Bez wydania, bez merge'a.

## Criteria

- [x] ISC-1: Break-ui na każdym ekranie z danymi masek, zero Broken zostawionych (probe: fixture'y WorstCase/Empty/1/2/5/22/1000 przez `FixtureReceiver`, telefon 100% i 200%, jasny i ciemny, foldable; nagrania)
- [x] ISC-2: Motion review = Approve po poprawkach (probe: przegląd każdego `animate*`/`AnimatedVisibility`/`AnimatedContent` + nagranie w 5×)
- [x] ISC-3: Checklista startowa, kolumna Android: każdy z 20 punktów ma status i dowód, zero BRAK w 1–8 (probe: kod, `git log -G`, skan APK)

## Verification

### ISC-1 break-ui

Broken przed: (Z1) każda maska z domeną zapisaną przez apkę jako origin (`https://…`, `MaskedEmailMetadata.normalizeForDomain`) miała awatar „H” i `https://` w linii pod adresem; (Z2) długi adres w wierszu ucinany na końcu, ginęła końcówka i `@fastmail.com`, maski `…wyprzed.k3fz` / `…wyprzed.k3fa` miały identyczny tekst.

Po: `MaskedEmail.siteHost` (host bez schematu i `www.`) w awatarze, linii pod adresem i chipie szczegółów (`domain/model/MaskedEmail.kt`, `ui/detail/DetailHero.kt`). Część lokalna adresu w wierszu cięta w środku do 1 linii (3 przy dużej czcionce), `@domena` zawsze w osobnej linii (`ui/list/MiddleTruncation.kt`, `ui/list/MaskRow.kt`). Dowód: zrzut po zmianach — awatary A/B/A/K/Q, „bartholo…ling.q9xe”, „aleksandr…rzed.k3fz” vs „aleksand…zed.k3fa”; 200% ciemny — „aleksandra_wisn / iewska_…_listop / ad_wyprzed.k3fz” + „@fastmail.com”. Testy: `MaskedEmailSiteHostTest` (4), `MiddleTruncationTest` (5).

Wąski wiersz (< 360 dp: telefon 360 dp, panel listy na foldable): czas i chip stanu przechodzą pod adres, więc typowe adresy zostają całe. Zrzut 360 dp: „sharp.flame138”, „quiet.harbor942”, „warm.silk862” w całości; 411 dp bez zmian. Testy instrumentalne `MaskRowLargeFontTest` sprawdzają narysowany tekst (bez „…” dla typowych przy 200%, 411 dp i 328 dp; środek ucięty, początek i `.k3fz` zostają dla długiego). `connectedDebugAndroidTest` na emulatorze API 36.1: 80 testów, 0 porażek.

1000 masek, A/B na tym samym emulatorze (debug, programowy GPU, 3 przebiegi): przed p50 36/40/16 ms, janky 22/44/76%; po p50 32/30/32 ms, janky 25/37/71%. W granicach szumu; pomiar na R8 i telefonie: karta #281.

Trzyma się: polskie liczebniki (0 aktywnych / 1 aktywna / 2 aktywne / 692 aktywne), pusta lista i brak wyników, HTML w opisie jako tekst, hero zawija cały adres przy 200%, brak kolorów na sztywno w ciemnym.

### ISC-2 motion review

Werdykt przed: Block. Poprawione:
- R1 kopiowanie w szczegółach bez animacji etykiety (`ui/detail/DetailActions.kt`)
- R2 kopiowanie z listy anuluje poprzedni snackbar zamiast kolejkować (`ui/list/MaskedEmailListScreen.kt`); nagranie 5×: po 3 kopiach widać tylko pierwszy i ostatni
- R3 przycisk „wyczyść” w szukaniu bez skali (`ui/list/ListSearchField.kt`)
- R4 „Maski: x/y” bez rozsuwania layoutu, R5 lista ↔ brak wyników bez przejścia ekranu (`MaskedEmailListScreen.kt`)
- R6 `animateItem` wyłączone przy niepustym zapytaniu (`ui/list/MaskList.kt`)
- R7 podgląd adresu przy tworzeniu bez pulsu na każdy znak (`ui/create/CreateMaskedEmailScreen.kt`)
- R8 odblokowanie: 550 → 120 ms (na haptykę), odsłonięcie `defaultSpatial` zamiast `slowSpatial` (`ui/lock/LockScreen.kt`, `MainActivity.kt`); z kodu, demo nie ma Pro

Werdykt po: Approve, drugi niezależny przegląd (kod + klatki 5×) też Approve. Dodatkowo poprawione po pierwszym przejściu: rogi wierszy morfują się tylko przy naciśnięciu, nie przy zmianie pozycji (`ui/components/expressive/SegmentedGroup.kt`); klawisz, który opróżnia zapytanie, też nie animuje wierszy (`MaskList.kt`). Odblokowanie (120 ms przy sprężynie „sukcesu”) bez nagrania: karta #296. Pozostałe uwagi (reduced motion na żywo, skale 0.6, 35 kolorów motywu, rogi segmentów, pętla morfu) to karty #288–#291.

### ISC-3 checklista startowa (Android)

| # | status | dowód |
|---|---|---|
| 1 | OK | brak tokena w źródłach (`fmu1-` tylko jako prefiks, `domain/auth/TokenFormat.kt:11`); historia 451 commitów `git log -G'fmu1-[A-Za-z0-9]{8,}'` tylko placeholder w b7f03e4; `HttpLoggingInterceptor` tylko debug z `redactHeader("Authorization")` (`di/NetworkModule.kt:44-50`); token w EncryptedSharedPreferences wyłączony z backupu i transferu (`xml/data_extraction_rules.xml`, `xml/backup_rules.xml`); skan debug APK: 0 × `fmu1-[A-Za-z0-9]{8,}`, 0 × `Bearer …`, 0 fixture'ów testowych |
| 2 | OK | brak prawdziwych sekretów w historii; `storePassword "android"` to keystore debug |
| 3 | N/D | brak własnego backendu |
| 4 | N/D | weryfikacja podpisu zakupu w apce (`PlayBillingDataSource.kt:248-258`) + Play przy starcie; brak serwera świadomie |
| 5 | N/D | Firebase tylko Crashlytics |
| 6 | OK | komponenty `exported=false`, `apiUrl` walidowany (`JmapApi.kt:53`) |
| 7 | N/D | apka nie woła LLM |
| 8 | OK | R8 + shrink w release; błędy z zasobów, nie z `Throwable.message` (`ui/common/UiErrors.kt:21`); 2 × `Log.w` bez bramki → karta #293 |
| 9 | OK | Crashlytics przy `google-services.json`, mapping w release; obecność w 1.18.1: nie wiem |
| 10 | OK | `allowBackup=false`, dane na Fastmailu, eksport CSV |
| 11 | OK | osobne stany pusto / brak wyników / błąd (`ui/list/ListStates.kt`), widoczne na nagraniach |
| 12 | BRAK | brak testu na słabym telefonie → karta #294 |
| 13 | BRAK | brak pomiaru zimnego startu → karta #294 |
| 14 | N/D | listing w konsoli, nie sprawdzany |
| 15 | OK | URL polityki w `ui/pro/ProScreen.kt:101` |
| 16 | OK | brak SDK analityki |
| 17 | N/D | zakup wymaga license testera |
| 18 | N/D | apka nie wysyła maili |
| 19 | OK | wiersz „Wyślij opinię” (`SettingsScreen.kt:511-531`) |
| 20 | BRAK | brak planu wycofania → karta #295 |

Skan release APK (`assembleRelease`, niepodpisany, R8): 0 × `fmu1-[A-Za-z0-9]{8,}`, 0 × `Bearer …`, 0 haseł keystore, 0 fixture'ów testowych, 0 śladów fixture'ów debug (`FixtureReceiver`, `worstCaseMasks`), brak `debuggable`; jedno trafienie `-----BEGIN` to stała parsera PEM w bibliotece, bez klucza.

Nie dało się sprawdzić: stanu w Play Console, płynności 1000 masek na buildzie R8 na telefonie (karta #281).

## Decisions

- 2026-12-07 — Paweł: cała lista „Co się zmieni” (Z1, Z2, R1–R8), adres 1 linia cięty w środku, pauza odblokowania usunięta, backlog w Fizzy + nowy ISA.
- 2026-12-07 — Z2 przy dużej czcionce (≥1.3) część lokalna do 3 linii zamiast 1: `MaskRowLargeFontTest` (zgłoszenie #36) wymaga czytelnego adresu przy 200%; cięcie dalej w środku, nigdy na końcu.
- 2026-12-07 — Fixture'y WorstCase zostają w `src/debug` jako dane regresji; w `main` tylko podmienialne źródło danych demo i `reseed()` w `DemoMaskedEmailRepositoryImpl`.

## Changelog

- **C/R/L 2026-12-07 — awatar „H”**: conjectured: domena maski to goły host (tak wyglądają dane demo) · refuted by: `MaskedEmailMetadata.normalizeForDomain` zapisuje origin `https://host`, test `CreateMaskedEmailViewModelTest.kt:236`; WorstCase z originami pokazał „H” na każdej masce · learned: dane demo muszą mieć kształt danych z produkcji, inaczej ukrywają błędy prezentacji · criterion now: ISC-1 obejmuje `MaskedEmailSiteHostTest`.
- **C/R/L 2026-12-07 — wielokropek przy 200%**: conjectured: wielokropek z cięcia może zostać punktem łamania linii · refuted by: nagranie ciemne 200% — „…” w osobnej linii · learned: wszystko poza literami i cyframi w części lokalnej sklejamy word joinerami, linie wypełniają się do końca · criterion now: weryfikacja wizualna przy 200% w ISC-1.
