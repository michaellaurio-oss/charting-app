-- =====================================================================
-- Database version 5 (Phase 5.3: the message to the physician).
-- One physician_message row per visit holds the working draft and its state.
-- =====================================================================

-- The text as the nurse edited it (null = the app's own draft, rebuilt from the requests).
ALTER TABLE physician_message ADD COLUMN draft_text TEXT;
-- The text the last Update & Copy confirmed; editing past it means the requests must be checked again.
ALTER TABLE physician_message ADD COLUMN base_text TEXT;
-- The app's draft built from the AI's requests when she started editing, to notice newer dictation.
ALTER TABLE physician_message ADD COLUMN ai_built TEXT;
-- The requests as the message now states them (JSON), after Update & Copy confirmed her edits.
ALTER TABLE physician_message ADD COLUMN recs_json TEXT;
ALTER TABLE physician_message ADD COLUMN status TEXT NOT NULL DEFAULT 'draft'
  CHECK (status IN ('draft','copied','sent'));
ALTER TABLE physician_message ADD COLUMN updated_at TEXT;
