# Home Visit Charting App: Android Design (Version 2)

**Status:** Design for review. Nothing built yet.
**Date:** December 9, 2026
**Based on:** version 1 (`visit-app.html`), `schema.sql`, `README.md` and the six test scripts in this folder.

---

## 1. Goal and scope

Version 2 turns the version 1 web prototype into a native Android app. It fixes the limits version 1 couldn't solve as a hosted web page:

| Version 1 limit | Version 2 fix |
|---|---|
| No always-on mic; each dictation starts with a tap | A recording service keeps the mic open through the visit |
| Nothing saved between sessions | Everything is stored in the on-phone database |
| No offline mode | The visit works with no signal; AI processing catches up later |
| No audio playback | Audio is kept per segment, and tap-to-source can play the clip |
| `charting.db` not connected to the app | The app runs on the same schema, extended |

**In scope (version 2):** one nurse, one phone, fictional patients, everything stored on the phone.

**Not in scope yet:** a server, syncing, Boomi/HL7 to Epic, multiple users, real patient data. Section 12 shows how the design leaves room for them.

---

## 2. Technology choices

| Area | Choice | Why |
|---|---|---|
| Language and UI | Kotlin, Jetpack Compose | Standard for new Android apps |
| Database | SQLite through Room | Reuses `schema.sql` almost as is |
| Database encryption | SQLCipher | Encrypts the database file at rest |
| Background work | WorkManager | Queues AI processing and retries when signal returns; runs the daily audio clean-up |
| Recording | A foreground service | Android only allows an always-on mic from a foreground service with a visible notification |
| Speech-to-text | Two engines behind one switch (Section 5) | Offline fallback plus medical accuracy |
| AI extraction | Claude API, reusing the version 1 prompt | The extraction logic is already written and tested |
| Minimum Android version | Android 10 (API 29) | Covers nearly all current phones; simplifies storage and audio rules |

**Open question:** use the same stack and project setup as Range Log if it's already Kotlin and Compose, so both apps share habits.

---

## 3. How the pieces fit

```
 Earbud mic
     |
 Recording service ──> audio file per segment (encrypted, on phone)
     |
 Speech engine (on-device  OR  cloud medical model)
     |
 transcript_segment rows (text + start/end time)
     |
 Extraction worker (Claude API, queued, retries offline)
     |
 extracted_field rows (value + source snippet + audio time range)
     |
 Chart screens  <──  Room database (SQLCipher)  ──>  Review & sign
                                                        |
                                    Physician request (share to Teams, never auto-sent)
```

**Rule carried over from version 1:** the phone handles identity checking, the sign checklist and the physician message template locally. AI only does extraction and the "Update & Copy" comparison.

---

## 4. Screens

| Screen | What it shows | Carries over from v1 |
|---|---|---|
| **Today's visits** | Patient list for the day, preloaded so it works without signal | Home visits list |
| **Visit: Dictate tab** | Recording status (mic on, earbud connected), live transcript segments with status (queued, working, charted, failed), manual text box as backup | Dictate tab |
| **Visit: Chart tab** | Vitals, systems assessment, wounds, medication review, teaching, corrections. Tap any field to see the source words and play the clip | Chart tab, plus audio playback |
| **Visit: Physician tab** | Proposed orders, highlighted blanks for missing details, editable draft, Update & Copy, Share to Teams, Mark as sent | Physician tab |
| **Review and sign** | Checklist (identity verified, all segments processed, core items present), Sign button | Sign section |
| **Settings** | Speech engine (on-device or cloud), audio retention, earbud test | New |

The visit header keeps the identity chip (red mismatch, green verified) from version 1.

---

## 5. Recording and speech-to-text

### Recording
- The nurse taps **Start visit**. A foreground service opens the mic and shows a persistent "Recording visit" notification with no patient details.
- **Earbud routing:** the app routes input to the Bluetooth earbud and shows which mic is live. Section 11 lists earbud testing as an early task, since Bluetooth mics can lower accuracy.
- **Segmenting:** the recording is split into segments at natural pauses (about 1.5 seconds of silence). A tap or the earbud button can also end a segment. Each segment is saved as its own compressed audio file (AAC, about 1 MB per minute).
- **Pause and resume:** a Pause button for private moments (for example, the patient's family talking).

### Speech engines (one setting, two options)

| | On-device (Android SpeechRecognizer) | Cloud (Google Speech-to-Text, `medical_dictation` model) |
|---|---|---|
| Cost | Free | First 60 minutes a month free, then pay per minute |
| Works offline | Yes | No |
| Medical vocabulary | Weaker (drug names, doses) | Built for clinical speech |
| Real patients would need | Nothing extra | A HIPAA business associate agreement |

**Default:** cloud when there's signal, on-device as the fallback. Because the audio is saved, a segment transcribed on-device offline can be re-run through the cloud model later for better accuracy. The transcript that fed the signed chart is the one kept.

---

## 6. AI extraction

- **Same prompt and JSON shape as version 1** (`extractionPrompt` and `SHAPE` in `visit-app.html`): never invent values, later statements override earlier ones, resolve "right is the same", recommendations kept apart from observations, a source snippet for every value, uncertain fields flagged.
- **Trigger:** after each new segment, a WorkManager job sends the full transcript so far (as version 1 does). If there's no signal, the job waits and retries.
- **Saving results:** each value becomes an `extracted_field` row tied to the segment it came from, with the source snippet and the audio time range. Later corrections mark the earlier row as superseded instead of deleting it.
- **API key:** for the prototype, the key lives in `local.properties` and is never committed to GitHub. A production app would route calls through the agency's server instead of holding a key on the phone.

---

## 7. Data model changes

Room entities mirror `schema.sql`. Version 2 adds the tables the README already lists as "schema changes still to make," plus what recording and retention need:

| Table | Purpose | Key columns |
|---|---|---|
| `transcript_segment` (new) | One row per dictation segment | voice_note_id, seq, start_ms, end_ms, text, engine (on_device/cloud), audio_uri, status |
| `extracted_field` (extended) | Add source link and supersede | + segment_id, + audio_start_ms, + audio_end_ms, + superseded_by_id |
| `identity_check` (new) | What was said vs. on record | visit_id, name_said, dob_said, member_said, result, checked_at |
| `proposed_order` (new) | Recommendations needing approval | visit_id, item, details, rationale, missing_details, status (draft, sent, approved, rejected) |
| `physician_message` (new) | The request as drafted and as sent | visit_id, drafted_text, sent_text, sent_at, amendments |
| `audio_retention_log` (new) | Proof audio was deleted on schedule | segment_id, deleted_at, reason |
| `voice_note` (extended) | Add retention date | + delete_after |

`visit.status` (draft, in_review, signed) and `visit.signed_at` already exist and drive locking.

---

## 8. Key workflows

### Identity check
Ported unchanged from version 1 (`identityStatus`): name, birth date and member number compared on the phone, no AI. A mismatch blocks signing; corrected values clear it and appear under Corrections. Test 1 covers this.

### Tap-to-source
Tap a chart value to see the source snippet, the segment time and a **Play** button for that slice of audio. After the audio is deleted (Section 9), the text source remains and Play is hidden.

### Physician request
Same rules as version 1: never auto-sent, blanks for missing details, Update & Copy compares edits with the dictation. On Android, **Share to Teams** uses the system share sheet to hand the text to Teams; the nurse still presses Send in Teams. **Mark as sent** records `sent_text` and `sent_at`.

### Sign and lock
Signing requires the checklist to pass. After signing, the chart is read-only. Any later change is a late entry (`visit.late_entry`) that keeps the original.

---

## 9. Audio retention

**Decision:** keep audio until the chart is signed, then delete it.

- At signing, each segment's `delete_after` is set to the signing time plus the retention window.
- **Retention window is a setting.** Default is 0 days (delete at signing, per this decision). The README's earlier idea of a short review window, such as 7 days, is available by changing the setting; each agency would choose.
- A daily WorkManager job deletes expired audio files, clears `audio_uri`, and writes an `audio_retention_log` row.
- The signed chart, transcript and source snippets are the permanent record.

---

## 10. Security (prototype level, with production notes)

| Measure | Prototype | Production adds |
|---|---|---|
| Database | Encrypted with SQLCipher; key held in Android Keystore | Same |
| Audio files | Encrypted on disk with a Keystore-held key | Same |
| App lock | Fingerprint or face unlock to open the app | Agency single sign-on with multi-factor |
| Notifications | No patient names or details | Same |
| Backups | Android cloud backup turned off for app data | Same |
| Lost phone | Not handled | Agency device management with remote wipe |
| Data | Fictional patients only | HIPAA agreements with every cloud service |

---

## 11. Build plan

| Phase | What gets built | How to check it |
|---|---|---|
| 1. Skeleton | Project, Room database from `schema.sql` + `seed.sql`, Today's visits and Chart screens showing seed data | Seed patients and the earlier visit display correctly |
| 2. Typed dictation | Port version 1: manual text box, extraction through Claude API, chart filling, corrections, identity check | Run the six test scripts by typing; compare with version 1 results |
| 3. Recording | Foreground recording service, earbud routing, segmenting, on-device speech | Earbud test: compare transcript with what was said |
| 4. Tap-to-source audio | Segment time ranges, Play button | Tap a value, hear the right words |
| 5. Review, physician and sign | Hand edits on the Chart tab (tap a field to fix it; shown as "Edited by nurse" with the AI's value kept as superseded; dictation and Re-chart never overwrite a nurse edit; confirming a Check field clears it; older unsigned visits labeled clearly, e.g. "From 12/09 · typed", so two drafts for one patient can't be confused), proposed orders, Share to Teams, Mark as sent, sign and lock, retention clean-up | Tests 1 to 6 by voice; an edited value survives Re-chart; audio gone after signing |
| 6. Cloud speech | Google medical model, engine switch, offline re-run | Same lines through both engines; compare accuracy |

Phases 1 and 2 give a working Android version of version 1. Phase 3 is where it surpasses it.

---

## 12. Later: server, sync and Epic

The design keeps the door open without building it now:

- **Sync:** a `sync_outbox` table would queue signed charts for upload to an agency server. The server becomes the system of record and the phone clears its copy.
- **AI on the server:** extraction moves server-side so the phone holds no API key and models can be updated centrally.
- **Epic:** the server hands signed, approved data to an integration platform such as Boomi, which maps it to HL7 v2 (ORU^R01 for vitals and findings, MDM^T02 for the signed note), sends it over MLLP to Epic's interface engine and handles the acknowledgment. The phone never connects to Epic.
- **Research (eSource):** the same signed, traceable data could map into a study database using CDISC standards.

---

## 13. Decisions still open

1. Stack match with Range Log (Section 2).
2. Which earbuds to test with.
3. Claude API account and key for the prototype (pay per use).
4. Google Cloud account for the medical speech model (free tier is enough for testing).
5. Retention window default: 0 days (current decision) or a short review window.
6. What happens after the physician approves or rejects (still open from version 1).
