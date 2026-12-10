-- =====================================================================
-- Version 2 (Android) additions, run after schema.sql and seed.sql.
-- See ANDROID-DESIGN.md, Section 7. Tables used from Phase 2 onward are
-- created now so later phases don't need database migrations.
-- =====================================================================

-- Identity check needs the member number; the visit list needs a time slot.
ALTER TABLE patient ADD COLUMN member_id TEXT;
ALTER TABLE patient ADD COLUMN preferred_visit_time TEXT;   -- 'HH:MM', 24-hour

-- Audio retention: when this note's audio may be deleted (set at signing).
ALTER TABLE voice_note ADD COLUMN delete_after TEXT;

-- One row per dictation segment (split at pauses or a tap).
CREATE TABLE transcript_segment (
  segment_id    INTEGER PRIMARY KEY,
  voice_note_id INTEGER NOT NULL REFERENCES voice_note(voice_note_id),
  seq           INTEGER NOT NULL,
  start_ms      INTEGER,              -- offset from the start of the visit recording
  end_ms        INTEGER,
  text          TEXT,
  engine        TEXT CHECK (engine IN ('on_device','cloud','typed')),
  audio_uri     TEXT,                 -- cleared when the audio is deleted
  status        TEXT NOT NULL DEFAULT 'queued'
                CHECK (status IN ('queued','working','done','failed')),
  UNIQUE (voice_note_id, seq)
);

-- Tie each extracted value to the segment and audio slice it came from,
-- and keep corrected values instead of deleting them.
ALTER TABLE extracted_field ADD COLUMN segment_id INTEGER REFERENCES transcript_segment(segment_id);
ALTER TABLE extracted_field ADD COLUMN audio_start_ms INTEGER;
ALTER TABLE extracted_field ADD COLUMN audio_end_ms INTEGER;
ALTER TABLE extracted_field ADD COLUMN superseded_by_id INTEGER REFERENCES extracted_field(extracted_field_id);

-- What the nurse said aloud vs. the record. Checked on the phone, no AI.
CREATE TABLE identity_check (
  identity_check_id INTEGER PRIMARY KEY,
  visit_id      INTEGER NOT NULL REFERENCES visit(visit_id),
  name_said     TEXT,
  dob_said      TEXT,
  member_said   TEXT,
  result        TEXT NOT NULL CHECK (result IN ('pending','verified','mismatch')),
  checked_at    TEXT NOT NULL
);

-- Recommendations that need physician approval (never orders by themselves).
CREATE TABLE proposed_order (
  proposed_order_id INTEGER PRIMARY KEY,
  visit_id      INTEGER NOT NULL REFERENCES visit(visit_id),
  item          TEXT NOT NULL,
  details       TEXT,
  rationale     TEXT,
  missing_details TEXT,               -- e.g. 'dose' shown as a blank, never guessed
  status        TEXT NOT NULL DEFAULT 'draft'
                CHECK (status IN ('draft','sent','approved','rejected'))
);

-- The physician request as the app drafted it and as the nurse sent it.
CREATE TABLE physician_message (
  physician_message_id INTEGER PRIMARY KEY,
  visit_id      INTEGER NOT NULL REFERENCES visit(visit_id),
  physician_id  INTEGER REFERENCES clinician(clinician_id),
  drafted_text  TEXT,
  sent_text     TEXT,                 -- the record once sent
  sent_at       TEXT,
  amendments    TEXT                  -- added / changed / removed, from Update & Copy
);

-- Proof that audio was deleted on schedule.
CREATE TABLE audio_retention_log (
  audio_retention_log_id INTEGER PRIMARY KEY,
  segment_id    INTEGER REFERENCES transcript_segment(segment_id),
  deleted_at    TEXT NOT NULL,
  reason        TEXT
);

CREATE INDEX ix_segment_note ON transcript_segment(voice_note_id, seq);
