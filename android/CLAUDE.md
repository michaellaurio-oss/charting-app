# CLAUDE.md: Home Visit Charting (Android, version 2)

Michael's prototype Android app that turns a home health nurse's spoken notes into a completed chart.
Version 1 is the single web page `../visit-app.html`; the plan for this app is `../ANDROID-DESIGN.md`
(read it first). Fictional patients only. He is not a day-to-day Android developer: explain build and
install steps plainly and prefer doing things over telling him to.

## Current status

- **Phase 1 built and verified on his phone (2026-12-09):** visit list, Chart tab with seed data, tap-to-source.
- **Phase 2 built and tested on his phone with Haiku (2026-12-09):** Dorothy and Rosa sample visits run; safety
  checks passed (no invented wound width/depth, missing drug details flagged, BP retake used). Findings drove
  **Phase 2.1 (written 2026-12-09, not yet built):** prompt revisions in `ai/Extraction.kt` (today's date so
  "Monday" becomes a date; `vital_notes`; `abnormal` list shown red; `uncertain` only for possibly misheard;
  no vitals restated in assessments and null for systems not discussed; wound `closure` and `odor_infection`;
  medication `said_as`, patient's reason in problem notes, `medications.<name>` sources; cleaner
  recommendation items and `missing`), and in `data/DraftChart.kt` (weight change since last signed visit,
  red at +2 lb; previous wound measurement; shared source for L×W×D; any value without a matching source is
  marked Check "Not found in the dictation" and doesn't count in the sign checklist). Dictate tab has
  testing aids **Re-chart** (`engine.retry`) and **Clear visit** (`Repository.clearVisit`, drafts only).
- Phase 2 details: Dictate tab (typing box, keyboard mic works, Sample line
  button from `assets/samples/visit_scripts.json`, line statuses, Retry), AI charting through the Claude API
  (`ai/ClaudeClient.kt`, `ai/Extraction.kt` = v1's prompt and SHAPE unchanged, `ai/DictationEngine.kt` = v1's
  processVisit: whole transcript re-sent after each line, re-run if a line arrives mid-pass), identity check
  (`data/IdentityCheck.kt`, port of v1 identityStatus), draft Chart tab (`data/DraftChart.kt`: Check flags,
  corrections, sign checklist with Sign disabled until Phase 5), Physician tab request cards.
- **API key:** `claude.apiKey=` (and optional `claude.model=`, default `claude-sonnet-5-5`; he chose to start on `claude-haiku-5-5`, set in his local.properties) in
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

## Round 3 and code review (2026-12-09, written, not yet built; version 2.0-phase2.2)

- Phase 2.1 built and tested: Dorothy and Rosa pass the key checks (Respiratory blank for Rosa, closure,
  said-as names, reasons, dates, red flags). The first 2.1 run failed "unreadable" because replies hit the
  4,096-token cap; cap is now 8,192, a cut-off reply says so, trailing commas are tolerated, and a Details
  button shows stop reason, token count and the reply's start and end.
- Round 3 prompt fixes: worked example for "right is the same" (it had regressed), named days only (spans kept
  as said), reasons only for discrepancy/not_taking/partial and never "reason not given", dose line = order on
  file, tighter `abnormal` judged against the patient's diagnoses (now sent in the prompt), and the visit's own
  date instead of today's (so Re-chart of an older visit converts "Monday" correctly).
- Pain stays a vital sign; when its location is the wound, the wound card repeats it "from Vitals".
- Code review fixes: Clear visit bumps a per-visit generation so a pass already running can't save its chart
  after the clear; `changes` ticks atomically; unsigned visits from earlier days with dictation are listed
  ("Unsigned from earlier days") instead of vanishing at midnight; sign checklist says when lines failed.
- Known, not fixed: Sample line matches exact text (an edited sample line is offered again); previous wound
  measurement takes the patient's latest wound, which is wrong if a patient has several wounds; the
  prototype schedule creates a draft visit per active episode every day; DB not encrypted; API key in the APK.

## Round 4 (2026-12-09, written, not yet built; version 2.0-phase2.3)

- Phase 2.2 built and tested on all three sample visits with Haiku: every key check passes (Respiratory
  blank and reported for Rosa, closure, said-as names, reasons, named-day dates, spans kept, tighter red,
  pain on the wound card, albuterol overuse flagged, unrecorded pain reported for Harold).
- Round 4: `prior_values` in the prompt for earlier vitals the nurse states ("last visit was 168.8"); the app
  compares a spoken earlier weight with the last signed weight and shows "You said ... but the record shows
  ... Check which is right." (Check tag, not red); with a record to compare, weight red comes only from the
  app's +2 lb calculation. "Said" is hidden when every word of it is a whole word of the chart name
  (`isJustPartOf`: hides Metoprolol, Albuterol, "the potassium"; keeps Lasix, Tylenol, "the oxy"). Wound-card
  pain note no longer repeats the location. Prompt names a fixed home for findings that moved between
  sections (pillows/dyspnea: respiratory; walking/transfers: musculoskeletal; helpers: psychosocial; hazards:
  home_safety; nothing repeated).
- Next: the six edge-case tests in `Charting App Test Scripts.docx` (use Clear visit between them), then
  Phase 3 (recording: foreground service with microphone type, VOICE_RECOGNITION source, as in Cardio Log).


## Phase 3: recording (2026-12-09, written, not yet built; version 2.0-phase3)

- Round 4 tested on all three sample visits: all pass (weight conflict shown as Check, Harold's spoken weight with
  no record, Albuterol red with no redundant "Said", Spiriva kept). Committed as "Text dictation passed".
- `speech/VisitRecorder.kt` (app-wide, `ChartingApp.recorder`): Record/Stop on the Dictate tab. Each pause becomes a
  line passed to `engine.addLine(visitId, text, LineAudio)`. Modes, tried in order, dropping to the next if one fails
  before hearing anything: ON_DEVICE (Android 13+: the app records 16 kHz mono itself, saves a WAV in
  `filesDir/audio/visit_<id>_<stamp>.wav`, and feeds the same audio to the on-device recognizer through a pipe with
  a segmented session), GOOGLE_AUDIO (same, default recognizer), GOOGLE_MIC (recognizer uses the mic itself, no
  audio saved). Each spoken line stores `engine`, `audio_uri`, `start_ms`, `end_ms` (approximate: from the previous
  line's end to the moment its text arrived). A recording with no lines is deleted. Clear visit deletes the files.
- `speech/RecordingService.kt`: microphone foreground service plus wake lock (Cardio Log pattern) so recording
  continues with the screen off or the phone closed. The notification names no patient.
- Manifest: RECORD_AUDIO, FOREGROUND_SERVICE(_MICROPHONE), POST_NOTIFICATIONS, WAKE_LOCK, and a `<queries>` entry
  for `android.speech.RecognitionService` (without it Android 11+ reports no recognizer).
- Polish from round 4: Dictate tab banner "Charting all N lines…" then "Chart updated 10:58 PM" (from
  `chart_draft.updated_at`); weight change line no longer repeats the record when the conflict warning shows;
  referrals to other programs (social work, Meals on Wheels) list nothing under Needs.
- Untested risks: whether this phone's recognizer accepts our audio (EXTRA_AUDIO_SOURCE) and segmented sessions;
  how often lines split mid-thought; misheard drug names.

## Phase 3.1 (2026-12-11, written, not yet built; version 2.0-phase3.1)

- Phase 3 built and tested on his Flip6 with Rosa: mode was "On-device speech · audio saved" (best case),
  recording continued with the phone locked, Stop kept the last sentence, and the chart, Physician tab and ID
  check matched the typed runs despite sound-alike errors ("pull 76", "Sarah's drainage", "Love knocks" for
  Lovenox, "Lent" for Lantus, "per horror meter"). Problem: 23 lines for 6 sentences, uneven splits.
- `VisitRecorder` now joins the recognizer's pieces into one line until 2 s of quiet (partial results keep the
  line open) or 300 characters; the live box shows the line being built. Pending text is sent before Stop
  finishes and before a recording is closed (so it isn't deleted as empty).
- Prompt: dictation comes from speech recognition; a medication matched by sound from a name that isn't a real
  drug goes in `uncertain` as `medications.<name>`. `MedView.uncertain` shows a Check pill by the drug name.
- Next: cloud medical speech (design Phase 6) would fix the sound-alikes at the source.

## Phase 3.2 (2026-12-11, prompt only; version 2.0-phase3.2)

- Phase 3.1 tested with Rosa: 6 lines for 6 sentences (joining works); Enoxaparin got Check for "love knocks";
  Lantus heard correctly, no Check; "saris" charted as serous with Check. Problems: Check on heart rate, resp rate,
  SpO2 and periwound when only the label was misheard ("Pulls 76", "Rusp 16", "Set 97", "Mildredness"); and
  "less dose this morning at 7" (meant "last dose") charted as "took less this morning" with no Check.
- `uncertain` rule rewritten: list a path only when the charted value or meaning might be wrong (a corrected word,
  a non-drug name matched by sound, a word that reads oddly and could change meaning, e.g. "less dose"); not when
  only a label word was misheard and the value is clear.
