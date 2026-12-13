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

## Phase 4: tap to hear the source (2026-12-11, written, not yet built; version 2.0-phase4)

- Phase 3.2 Re-chart on Rosa: he reports Check now treated correctly. His wife (asked how a nurse corrects the
  chart) prompted hand edits, now in ANDROID-DESIGN.md Phase 5. Today corrections are spoken ("correction, ...").
- DB version 3 (`upgrade_3.sql`): `transcript_segment.pieces_json` = the recognizer pieces joined into a spoken
  line, each with the ms it ended. `VisitRecorder` saves them via `LineAudio.pieces`.
- `data/ClipMatcher.kt`: sources are snippets, not line ids, so the snippet is matched word by word to the spoken
  lines (best window, at least 40% of its words), then narrowed to the pieces holding those words (start 800 ms
  before the previous piece's result, since results lag speech). Lines without pieces: proportional estimate.
- `speech/ClipPlayer.kt`: AudioTrack playback of a WAV range with leading and trailing silence trimmed; one clip at
  a time, `playingKey` drives Stop buttons. Source popup: "Hear it" (the part) and "Whole line #n". Dictate tab:
  Play on each spoken line. Recording, leaving the visit, or closing the popup stops playback.
- Lines recorded before this build have no pieces, so their clips are rough; re-record to test properly.
- Phase 4.1: first test showed BP sitting and BP standing playing the same clip (both in one recognizer piece).
  `ClipMatcher.byVoice` now places the matched words inside the piece by voiced time (20 ms frames above
  12% of the loudest, pauses skipped), padded 500 ms, whenever the match covers only part of the piece.
- Phase 4.2: 4.1 was better but BP standing still opened on the last number of sitting. Clip edges now snap to the
  nearest pause (6+ quiet 20 ms frames) within 800 ms of the estimate (start prefers the later pause), then pad
  120 ms before and 200 ms after.
- Phase 4.2 tested: "No recording" on Rosa until Re-chart, then clips found (cause not identified; watch for it).
  Cardiovascular played "no dizziness. Pu-": the end ran into the next word. Phase 4.3: the end now prefers the
  earlier pause and pads 80 ms.
- "No recording" mystery solved with pull-debug.bat: there are two draft Rosa visits, 12/09 (visit 7, typed lines
  from Phase 2 testing, under "Unsigned from earlier days") and 12/11 (visit 13, spoken). The message was right.
- Measured on visit 13: the on-device recognizer reports a piece 0.74 to 1.06 s after the words end. Phase 4.4:
  a piece's audio is [previous piece's arrival - 700 ms, its own arrival - 700 ms] (was +300 ms at the end, which
  ran ~1 s into the next reading), and voice placement plus pause snapping now runs for every clip.
- Phase 4.5: 4.4 tested: sitting caught "standing", standing caught "over 74", cardio cut "dizzin-". Ground truth
  from pocketsphinx forced alignment of the pulled recording (run in the cloud workspace, not in the app). Fixes:
  words weighted by spoken length (numbers ~1.5 syllables per digit), voiced threshold 7% of loudest, pauses
  160 ms+, snapping may look 1 s outside the piece (the old version couldn't find the pause after the last
  word), pads 120 ms before and 150 ms after. Simulated on all eight vitals clips: within about 0.1 s.
- Phase 4.6: BP standing still opened on "over 74": the quote "standing 118 over 72" matched the first "over" in the line. Equal-score matches now take the tightest word span.

## Planned: privacy before real patients (2026-12-11, not written, not built)

- Today each charting pass sends Claude the whole visit transcript (including the spoken name, birth date and
  member number) plus the medication list and diagnoses on file. With real patients that is protected health
  information leaving the phone.
- **Placeholders for identity (can be done in the prototype):** the identity check already runs on the phone, so
  before a transcript is sent, replace the spoken name, birth date and member number with placeholders
  (e.g. [PATIENT], [DOB], [MEMBER_ID]) and send only the patient details the prompt needs (medications,
  diagnoses). Keep the real text on the phone for the ID check and tap-to-source. Findings and dates are still
  sensitive, so this is not full de-identification.
- **Before real use:** a business associate agreement with the model provider (confirm with Anthropic what is
  available and its data-retention settings), and calls routed through the agency's server so the phone holds
  no API key. The Google speech fallback may send raw audio to Google and would need its own agreement, or could
  be turned off so recording stays on-device only.
- Phase 4 done (4.6 verified on his phone: BP sitting, BP standing and Cardiovascular each play their own words). Phase 5 plan in ANDROID-DESIGN.md now also labels older unsigned visits.

## Edge-case tests by voice (2026-12-11), version 2.0-phase4.7

- Test 1 (Dorothy identity) passed: mismatch banner with both dates, vitals still chart, ID verified after the
  correction, Corrections lists the birth date.
- Test 2 (Harold) found: the recognizer drops a repeated digit ("1 1" -> "one"), so spoken member numbers are fragile;
  and a real bug: IdentityCheck compared "55201187" with "mbr55201187" (letters kept), so a correctly heard number
  without the MBR prefix was a mismatch (Dorothy passed only because the AI wrote "MBR"). Fixed: member numbers
  compare by digits; other letters must still match. Corrections now show "Birth date: 03/04/1948 -> 03/14/1948".
- Open decision for Michael: make name + birth date the two identifiers that verify, and a member number mismatch
  an amber "check the card" warning instead of a block (he objected to asking nurses to say numbers in groups).
- Phase 4.8 (his idea): when the only identity mismatch is the member number, the red banner offers "Type the member
  number instead"; after 3 lines that mention "MBR"/"member" with it still mismatched, a dialog opens once:
  "Speech recognition may be having trouble with the member number. Please type it from the patient's card."
  The typed number is added as a typed line ("Member number typed from the card: ..."), so it is charted and on
  record. Name or birth date mismatches never offer this. `IdentityResult.memberOnly` drives it.
- Phase 4.8 tested: the popup opened by itself on Harold; the typed line verified ID. Test 2 passed (SpO2 91 and
  weight 150.4 with corrections, wheezes both upper lobes, room air, pain 2/10 chest wall). One error: weight 150.4
  carried the note "with shoes on", which was the reason the 152 was wrong. Phase 4.9 prompt: a correction's reason
  explains the replaced value and is never a note on the kept one.
- Phase 4.10: after Re-chart the AI chose a spoken member number over the typed one, so the mismatch and the popup
  came back. Now the identity check uses the latest "Member number typed from the card:" line directly
  (`Repository.typedMemberNumber`, no AI), the prompt says the typed line wins, and the popup never re-opens once
  a number has been typed (the banner button still offers it).
- All six edge-case tests run by voice (Test 5's Update & Copy half waits for Phase 5). Results: Test 1 pass; Test 2
  pass after the member-number and shoes fixes; Test 3 pass but "no redness" landed in odor_infection and
  musculoskeletal repeated the pain; Test 4 pass (turmeric shown as a discrepancy, not on list); Test 5 pass except
  "four times a day as needed" heard as "is needed" and dropped silently; Test 6 pass ("wait 150 and a half" charted
  as weight 150.5 with Check). "Rosa" was once heard as "Roosevelt" (fixed by saying it again).
- Phase 4.11: prompt puts redness (or none) in periwound, never repeats pain in an assessment, and applies the Check
  rule to recommendations ("is needed" -> "as needed", listed as recommendations.<item>; Check pill on the request
  card). Recognizer biasing (`speech/Biasing.kt`, Android 13+ EXTRA_BIASING_STRINGS): patient's name, physicians,
  medications on file with brand names, common charting terms; `Repository.biasingWords`. Untested whether his
  phone's on-device recognizer honors it.
- `Charting App Test Scripts.docx` now lives in android/ beside `Sample Visit Scripts.docx` (he wants test docs in one folder). Rewritten 12/11 for the phone: each test self-contained (repeats its identity line), Record/Stop, Clear visit, typed member number; Test 5 sets up its own findings.

## Phase 5 begins (2026-12-12)

- Biasing test (4.11, Rosa 12/12): modest gains on everyday words (Rosa, Pulse, resp, serous, last dose, fasting,
  a clean member number) but not on drug names (still "love knocks", "Lent us"); new slips ("admin" for abdomen,
  "stand by Isis"). Kept; Phase 6 medical speech is the fix for drug names. A background voice ("Both his parents
  were there") was transcribed into a line: he had earbuds in, but the app recorded from the phone's mic.
- 5.0: earbud mic. `VisitRecorder.routeToHeadset` picks a Bluetooth SCO/LE headset from
  availableCommunicationDevices, sets MODE_IN_COMMUNICATION + setCommunicationDevice, records with
  VOICE_COMMUNICATION and setPreferredDevice; released at stop or fallback. The panel shows "Mic: phone" or
  "Mic: earbuds (name)", following routing changes (so a disconnect mid-visit shows the switch to the phone).
  MODIFY_AUDIO_SETTINGS added. Untested: SCO audio quality vs the phone mic for recognition.
- Earbud test: panel showed "Mic: earbuds", TV not transcribed (quieter than before), word accuracy about even.
- 5.1 hand edits. DB version 4 (`upgrade_4.sql`): `chart_edit(visit_id, path, value, ai_value, confirmed,
  edited_by, edited_at)`, one row per field, laid over the AI draft by `DraftChart.withEdit`, so dictation and
  Re-chart never overwrite it. Edit: value replaced, red flag dropped (it was judged on the AI's value), Check
  cleared, note "Edited by nurse (AI charted X)", blue "Edited" pill. "Looks right": AI value kept, Check cleared,
  note "Confirmed by nurse". Weight change and +2 lb red use the edited weight. Edited values count on the sign
  checklist. Clear visit deletes edits. Chart tab: every value on an unsigned visit is tappable; the popup has
  Edit, Looks right (Check only), Undo edit, plus the source and Hear it; a blank opens straight into editing.
  Not editable yet: medications, physician requests, identity, wound title.
- 5.1.1 (his question): `ui/FieldInput.kt` shapes each edit box: number pad and digits only for heart rate, resp, temp, SpO2, weight, glucose, pain, wound L/W/D, with typo ranges (not clinical limits) that disable Save; BP as two boxes (top must exceed bottom); free text for the rest.
- 5.2 sign and lock. `Repository.signVisit` (one transaction): final value per field = nurse edit, else AI value
  (a "Looks right" keeps the AI value); writes vital_sign (BP as systolic/diastolic rows per position, site from
  vital_notes, SpO2 qualifier = oxygen + note, pain site = pain location), system_assessment (AI red kept unless the
  nurse replaced the text), wound_assessment (matched to an open wound sharing a word with the location, else a new
  wound row; closure kept in wound_bed since the table has no closure column), med_reconciliation (meds not on the
  list are added to medication as "not on list"), teaching, home_safety_item ('nurse_note'), proposed_order
  (status draft), identity_check, extracted_field (source text, proposed vs final value, accepted/edited, keyed to
  match the signed chart's blue dots), visit status signed + signed_at; then audio_retention_log rows, audio_uri
  cleared, and the WAV files deleted after commit. The AI draft (chart_draft) is kept.
- Sign rules: identity verified, all lines charted, not recording, no value left marked Check (blocking; "Looks
  right" now also exists for medications in their popup and for requests on the Physician tab). Missing core
  items only warn, and the confirm dialog names them. Signed visits show Homebound and Home safety from the tables.
- Still Phase 5.3: the physician message (signed visits don't show the proposed orders yet).
- 5.1, 5.1.1 and 5.2 tested on his phone 12/12: hand edits, number pads and range hints, Looks right, signing and locking, audio deleted with transcript and quotes kept. All worked as expected.
- 5.3 physician message. DB version 5 (`upgrade_5.sql`): physician_message gains draft_text, base_text, ai_built,
  recs_json, status (draft/copied/sent), updated_at; one row per visit. `data/PhysicianMessage.kt` builds version 1's
  template (no em dashes); `ai/Reconcile.kt` is version 1's Update & Copy prompt. Physician tab: request cards, an
  editable message saved as she types, Update & Copy (copies to the clipboard) and Share to Teams (share sheet,
  Teams if installed), both checking her edits with Claude first when the text differs from the last confirmed
  base and showing Added / Changed / Removed to confirm; confirming makes the message's requests the visit's
  (recs_json; after signing it replaces proposed_order rows) and logs the change in amendments. Mark as sent stores
  sent_text and sent_at and marks proposed orders sent; typing afterwards makes it a draft again. New dictation
  after she edited shows "Rebuild". Signing keeps proposed orders 'sent' if the message was already sent. Signed
  visits show their proposed orders and the message.
- 5.3.1: Update & Copy always failed: Extraction.parse required a "vitals" key; now takes requiredKey ("recommendations" for Reconcile), and the error shows the API reason.
- 5.3.2: the check reported the message opening and sign-off as "Added" (it only had the JSON requests). The prompt now gets the original message too, compares request by request, and never reports the opening or closing lines.
- 5.3.3 (his idea): visit cards on the Today screen show a second tag, "Requests: not sent" (amber) or "Requests sent 1:47 PM" (green), when the visit has physician requests (`Repository.withRequests`). Update & Copy reconcile tested OK on Rosa after the prompt fix.
- 5.3.4: the Requests tag moved under the visit details (it squeezed the diagnosis column into one word per line).
- 5.3.5: the sign checklist names each value still marked Check and where it is (e.g. "Nebulizer with DuoNebs (Physician tab)"). Harold 12/12 recorded with a loud TV and the earbud mic: no TV words transcribed.
- 5.3.6 (his request): sentence capitalization on the typed line, the physician message and text edits; member number dialog opens in caps and uppercases what is typed.
- 5.4: "twice a day is needed" was corrected to "as needed" silently (Haiku skipped the uncertain list). Each recommendation now has its own "question" field, set for a corrected word or a request that does not make clinical sense (frequency on equipment, dose far off, wrong route, duplicate drug); a question means Check and is shown on the card ("Question: ..."). His idea, after "cane twice a day".
- 5.4.1 (his instruction: implement the sense checks, very sure cases only): the question rule lists equipment schedules, clearly unsafe or unit-error doses, routes that do not exist (albuterol tablets are real: do not question), and starting a drug already taken or a second of the same kind; extending, continuing or changing a dose is never questioned; when in doubt, null.
- 5.4.1 tested on Harold 12/12: cane twice a day NOT flagged; DuoNeb flagged as duplicating albuterol HFA (false
  alarm: standard combination); Eliquis showed Check with no reason; albuterol tablets correctly not flagged.
- 5.5: (a) focused request review `ai/RequestReview.kt`: after a charting pass, if the requests changed
  (signature = item + details), one short call with only requests + meds + diagnoses and the four rules, plus
  "never flag standard combinations" (rescue inhaler + nebulizer, long + short acting, insulin + orals); notes saved
  in chart_draft.review_json/review_for (DB version 6, `upgrade_6.sql`; saveDraft is now an upsert so they
  survive); failures never block charting. The charting prompt's question is now only for misheard words. A Check
  with no reason shows "A word may have been misheard. Check what was said on the Dictate tab."
  (b) Remove a request: chart_edit path "removed.<item>" (allowed after signing too), filtered out of the cards,
  message, checklist and visit-list count; "Removed (n)" list with Undo. After the message was sent the button says
  Withdraw, and the next message adds "No longer requested, please disregard: X." and returns to Draft.
- 5.5.1: Withdraw did not change the message (the copied/sent text was stored in draft_text and kept). Remove/withdraw/undo now drop the stored text when it holds no unchecked edits, so the message rebuilds from the list; with unchecked edits, the Rebuild notice shows instead.
- 5.5.2 (his findings): Update & Copy, Share and Mark as sent are disabled while any request is marked Check. After a message was sent, the next one opens "UPDATE to my message of 12/12 at 2:47 PM. Changes: no longer requested: X; new: Y." and says "Current requests:", so the doctor cannot mistake it for an accidental resend.
- SAFETY FINDING (Dorothy 12/12): "let's start her on enoxaparin 40 mg by mouth daily", heard as "and those parent 40
  milligrams by mouth daily", was charted as Furosemide 40 mg PO daily (Discrepancy, said "parent"): matched by dose,
  route and frequency, not name, and a start request was charted as a medication review. 5.5.3 prompt: medication
  entries are only list drugs she reviewed; start/add/order is always a recommendation; match drugs by name or
  sound only, never dose/route/frequency; if unsure, "Unidentified medication (heard '...')" with a question, or
  leave a list drug out rather than attach words to the wrong one.
- 5.5.4: pull-debug showed the review ran and caught the cane, but keyed its note "cane, use twice a day", so the card lookup by item failed. Requests are now numbered in the review prompt and notes matched by number. pull-debug.bat uses ls -1 (file names were being joined).
- SAFETY FINDING 2 (Dorothy 12/12): "Heart rate 76 wait 172" was charted as heart rate 172 (read "wait" as a self-correction); weight blank. He fixed both by hand (edits worked). 5.5.5 prompt: "wait <number>" that fits a weight is weight (uncertain); a correction moving a vital far off is always uncertain.
- 5.5.5 also: Claude calls send temperature 0 (same dictation, same chart each time); if a model rejects temperature, ClaudeClient drops it for the session and retries.
- 5.5.5 tested (Dorothy re-chart): heart rate 76, weight 172 with Check, no correction; no furosemide; "Unidentified medication (heard 'parent')" with Check; cane Check with the real question; aide clean.
- 5.6 (his request: Remove was the only way to fix a request that is needed but worded wrong): every request card on an unsigned visit has Edit (Item / Details / Why boxes; chart_edit path "request.<key>", value and ai_value as JSON; clears Check and the Needs gaps; "Edited" pill + "AI charted: ..."; Undo edit), and "+ Add request" below the cards (path "added.n<millis>", "Added by nurse" pill; Edit/Remove work on it). Recommendation.key = item as first charted (or the added id) so edits and removals survive a renamed item; removed.<key> now stores the name in value (RemovedRequest key+name). The message rebuilds from the cards (messageFollowsList). Update & Copy folds card edits into recs_json and clears request./added. edits. Edit/Add are drafts only; after signing, Withdraw and message edits still work.
- 5.6 finding: he typed "enocaparin" in an Edit and nothing caught it (edits were trusted). His design for 5.7: "+ Add request" asks the type first (Medication / Equipment / Services / Other) with fields and dropdowns per type; he worried a legitimate drug not on the app's list would be wrongly flagged, so names not on the list are checked with RxNorm (NLM, free, no key; only the drug name is sent).
- 5.7: data/RequestForm.kt (lists: ~150 common home-health generics, units, routes, frequencies, equipment, services; build() turns a form JSON into item/details/why + missing gaps; fromAi() pre-fills Edit from the AI's type/form, leaving values not on a list blank; RxNorm.check: rxcui.json?search=2 then spellingsuggestions.json -> ok | suggest:<name> | notfound | offline). ui/RequestFormDialog.kt (type picker, drug search-as-you-type incl. patient's meds, dropdowns, number boxes). chart_edit request./added. values are now form JSON with "rx"; 5.6 rows (no type) read as Other. Card: Check + "Did you mean X?" + Use "X" button; Looks right sets rx=confirmed; offline names are rechecked when the tab opens. Extraction prompt: recommendations get "type" and "form" (drug/dose/unit/route/frequency/duration; per_week/weeks/help_with) using the dropdown words. PhysicianMessage recs_json keeps type/form.
- 5.7.1: his first Edit on the unidentified-medication card opened with every box blank (chart from before 5.7, no AI form). fromAi now also reads the card text: RequestForm.parseMed ("40 mg by mouth daily" -> 40, mg, by mouth, once daily; PO/BID/q8h/PRN/subcutaneous/for 14 days...) and services text ("twice a week for four weeks, to help with bathing"). The AI form wins when present.
- 5.7.1 also (his finding): no Looks right on a request with no drug named ("Unidentified medication", or Needs drug name / which drug); only Edit or Remove. Looks right stays for a typed name RxNorm questioned (she may know a real drug the list lacks).
- 5.7.2 (his request): Route shows only routes the drug comes in, from RxNorm dose forms (rxcui/{id}/related.json?tty=DFG+DF, mapped by RequestForm.routesFromForms; cached); the three most used (by mouth, subcut, inhaled) first, a divider, the rest A to Z. A picked route the drug does not come in is cleared with a note; if the lookup fails (typo, offline) all routes show with a note. On save, a real drug with a route it does not come in is marked Check (rx "route:<valid list>").
- 5.7.2 tested: "enocaparin" got "Did you mean Enoxaparin?" with Use button; route subcut; Cane edit shows Edited + AI charted. 5.7.3: request card buttons wrap (FlowRow) instead of squeezing "Undo edit" into a vertical column.

## Import from Epic (2.0-epic.1, 2026-12-12, built for Elsevier ClinicalKey interview prep)

- Today screen "Import from Epic" -> `ui/EpicImportScreen.kt`. SMART on FHIR **standalone launch** against Epic's public
  sandbox (`epic/EpicClient.kt`): discovery from `.well-known/smart-configuration`, authorize in the phone's browser with
  PKCE (public client, no secret), code + verifier exchanged for a token kept in memory only.
- Redirect: **loopback** `http://localhost:8765/index.html` (RFC 8252). Epic's sandbox kept answering "Invalid OAuth 2.0
  request" for the registered custom-scheme URI `com.laurio.charting://epic-callback` (checked 12/12 for 3+ hours), while
  the localhost URI worked. While the browser is open, EpicClient listens on 127.0.0.1/::1 port 8765 only; the page it
  serves (auto-refresh plus a "Return to the app" button) opens `com.laurio.charting://epic-callback?code=...`, which is
  now app-internal only (MainActivity singleTask VIEW filter; onNewIntent hands the Uri to the screen).
- Registered at fhir.epic.com (his account): audience Clinicians; R4 APIs Patient.Read/Search (Demographics),
  Condition.Search (Problems), MedicationRequest.Search (Signed Medication Order), AllergyIntolerance.Search (Patient
  Chart), Observation.Search (Labs, Vital Signs). Non-production client ID is in local.properties as `epic.clientId`
  (optional `epic.fhirBase`, default the sandbox R4 base). New clients take roughly an hour to sync to the sandbox.
- Flow: sign in with Epic's sandbox clinician account -> search test patients (chips: Camila Lopez, Derrick Lin, ...)
  -> reads Patient, Condition?category=problem-list-item, MedicationRequest, AllergyIntolerance (every read must succeed;
  a failed read is never treated as "none") -> `epic/EpicImport.kt` maps to the app's tables, blanks stay blank and are
  flagged (no ICD-10, dose not structured, no reaction, no allergy records != NKA, no primary dx, no physician) ->
  review screen with a source tag on every row (raw FHIR JSON) and a "How this worked" log -> Import creates patient
  (mrn EPIC-<MRN>), diagnoses, meds, allergies, a 60-day episode and an SOC visit today (`Repository.importEpicPatient`).
- DB version 7 (`upgrade_7.sql`): `fhir_import` (patient <- Epic patient id) and `fhir_source` (table, row, resource
  type/id, resource JSON) for provenance. Re-importing the same Epic patient offers "Open their visit" instead.
- 2.0-epic.3 (2026-12-13, first real phone run): sign-in works with sandbox user **FHIR** (FHIRTWO was rejecting the
  published password that day); Google Password Manager's "found in a data breach" pop-up for EpicFhir11! is expected
  (the password is public) and can interrupt the hand-back if left open. Fixes: the redirect LaunchedEffect cleared
  its own key mid-exchange ("The coroutine scope left the composition"), so the exchange now runs in the screen scope;
  Epic's Patient.Search returns nothing for name only, so test-patient chips open Patient/<FHIR id> directly (IDs from
  Documentation > Sandbox Test Data; Elijah Davis first: has Condition, MedicationRequest and AllergyIntolerance), the
  typed search adds birthdate, and OperationOutcome notes from a search are shown ("Epic said: ...").
- 2.0-epic.4: the phone's hand-back from Epic's page to the app was unreliable (worked once; other attempts stayed on
  Epic's page or showed "Invalid OAuth 2.0 request" in leftover tabs). Now: the loopback listener hands the reply
  straight to the app (`EpicClient.incoming`, collected by the import screen) and logs "Epic's reply reached the app";
  the app-link bounce is only a convenience (same code is used once, `lastCode`). Epic's page opens in a custom tab
  (`androidx.browser:browser:1.8.0`) so Chrome tabs don't pile up. The screen shows Waiting while `epic.awaiting`.
- 2.0-epic.5: 2.0-epic.4 run logged "Epic's reply reached the app" and "Clinician signed in" but never the token step:
  Android rebuilt the import screen when the custom tab closed and the exchange (in the old screen's scope) died
  silently. The sign-in now lives in EpicClient: `receive(uri)` runs `finish` on its own thread and publishes
  `auth: StateFlow<AuthState>` (Idle/Waiting/Exchanging/SignedIn/Failed); the screen only observes it. Never run the
  exchange from a composable's scope again.
- 2.0-epic.6: 2.0-epic.5 got Epic's reply but the token call failed with UnknownHostException (Samsung blocks network
  for a backgrounded app while the custom tab is in front). `receive` now retries network failures (EpicException
  .network) every 3 s for about a minute; a code is marked used (`lastCode`) only after the token exchange succeeds,
  and a second delivery is ignored while an exchange is running (`exchanging`).
- 2.0-epic.7 (his request): "How this worked" is a button opening a dialog, so the long log no longer sits under the review and push the Import button out of sight.
