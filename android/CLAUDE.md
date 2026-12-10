# CLAUDE.md: Home Visit Charting (Android, version 2)

Michael's prototype Android app that turns a home health nurse's spoken notes into a completed chart.
Version 1 is the single web page `../visit-app.html`; the plan for this app is `../ANDROID-DESIGN.md`
(read it first). Fictional patients only. He is not a day-to-day Android developer: explain build and
install steps plainly and prefer doing things over telling him to.

## Current status

- **Phase 1 built and verified on his phone (2026-12-09):** visit list, Chart tab with seed data, tap-to-source.
- **Phase 2 written (2026-12-09), not yet built:** Dictate tab (typing box, keyboard mic works, Sample line
  button from `assets/samples/visit_scripts.json`, line statuses, Retry), AI charting through the Claude API
  (`ai/ClaudeClient.kt`, `ai/Extraction.kt` = v1's prompt and SHAPE unchanged, `ai/DictationEngine.kt` = v1's
  processVisit: whole transcript re-sent after each line, re-run if a line arrives mid-pass), identity check
  (`data/IdentityCheck.kt`, port of v1 identityStatus), draft Chart tab (`data/DraftChart.kt`: Check flags,
  corrections, sign checklist with Sign disabled until Phase 5), Physician tab request cards.
- **API key:** `claude.apiKey=` (and optional `claude.model=`, default `claude-sonnet-5-5`) in
  `android/local.properties` on his PC, read into BuildConfig at build time. Never commit it; don't share
  the APK while it holds the key. Without a key, Add to chart shows an error explaining where it goes.
- Phases (ANDROID-DESIGN.md, Section 11): 1 skeleton, 2 typed dictation + AI extraction (port v1),
  3 recording (earbud, foreground service, on-device speech), 4 tap-to-source audio, 5 physician requests,
  sign and lock, audio retention, 6 cloud medical speech.

## Build and install

- Same portable toolchain and versions as his other apps (Cardio Log, Workout Log, Range Log): JDK 17 at
  `D:\Users\micha\Android\jdk-17`, SDK at `D:\Users\micha\Android\sdk`, AGP 8.7.3, Kotlin 2.0.21,
  Gradle 8.11.1, Compose BOM 2024.12.01. Keep Kotlin and the Compose compiler plugin on the same version.
- `install.bat` (double-click) builds `assembleDebug` and installs with `adb install -r`. Errors: he
  pastes the red lines back.
- Signed with `app/debug.keystore`, the same key as Cardio Log and Workout Log (standard debug passwords),
  so updates install over the old build and keep data. Never tell him to uninstall to fix an install error.
- His phone: Samsung Galaxy Z Flip6 (adb id `R5CY20N34VZ`). Emulator AVD `RangeLogPhone` also works.

## Database

- Plain SQLite through `SQLiteOpenHelper` (`data/ChartingDb.kt`), not Room, so the repo-root
  `schema.sql` stays the single source of truth. `app/build.gradle.kts` copies `../schema.sql` and
  `../seed.sql` into the APK's assets at build time (`copyDbScripts`). On first launch it runs
  `schema.sql`, `seed.sql`, then `assets/db/v2_schema.sql` (Android additions: member_id,
  preferred_visit_time, transcript_segment, identity_check, proposed_order, physician_message,
  audio_retention_log, extracted_field source/supersede columns) and `assets/db/v2_seed.sql` (v1's
  three patients: Dorothy Alvarez, Harold Kim, Rosa Delgado; Jordan Lee RN; Drs. Priya Raman and Marcus Webb).
- `SqlScript.split` breaks scripts into statements (execSQL runs one at a time); it respects quoted
  strings, which contain semicolons in seed.sql.
- **minSdk 30:** `v_weight_trend` uses LAG(), a window function; Android 10's SQLite (3.22) lacks it.
- DB_VERSION is 2. Upgrades are `assets/db/upgrade_N.sql`, listed in `ChartingDb.UPGRADES`; fresh installs run
  them all after the seed scripts. Never edit a shipped upgrade; add a new one. `upgrade_2.sql` adds
  `chart_draft` (latest AI chart JSON per unsigned visit) and `transcript_segment.created_at`.
- Unsigned visits render from `chart_draft` (v1's JSON shape); signed visits render from the chart tables.
  Phase 5 signing writes the draft into the chart tables and `extracted_field`.
- Prototype "schedule": `Repository.ensureTodaysVisits` gives every active episode one draft visit per day.
- Encryption (SQLCipher) is planned, not done.

## Code map

- `MainActivity.kt`: two screens via state (no navigation library); back returns to the list.
- `ChartingApp.kt`: app-wide `repository`, `engine` (DictationEngine), `samples`. The visit screen reloads when
  `engine.changes` ticks.
- `data/Repository.kt`: all queries. `loadToday`, `loadChart`. Chart values carry a `sourceKey`
  (`target_table.target_field`, e.g. `vital_sign.weight`, `system_assessment.cardiovascular`,
  `med_reconciliation.furosemide`) that matches `extracted_field`; matching values show a blue dot and
  open a "what was said" dialog.
- `ui/TodayScreen.kt`, `ui/VisitScreen.kt`, `ui/Theme.kt`.

## Sample dictation

- `assets/samples/visit_scripts.json`: one complete six-line visit per patient_id (1 Dorothy, 2 Harold,
  3 Rosa), generated from `../VISIT-SCRIPTS.md`, which also lists the expected results. Phase 2 wires it to
  the Dictate tab's Sample line button (it offers the first script line not yet dictated). Keep the two in sync.

## Rules carried from version 1 (keep them)

- Use only what the nurse said; never guess values. Missing details are blanks.
- Observations go in the chart; recommendations become proposed orders needing physician approval.
- Identity check runs on the phone, not through AI; a mismatch blocks signing.
- Physician requests are never auto-sent.
- Audio is deleted at signing (retention window is a setting, default 0 days).
