-- =====================================================================
-- Database version 2 (Phase 2: typed dictation and AI charting).
-- Runs on fresh installs (after v2_seed.sql) and as an upgrade on phones
-- that already have version 1, so their data is kept.
-- =====================================================================

-- The latest AI-built chart for a visit that isn't signed yet, as JSON in
-- version 1's shape. Rebuilt from the full transcript after each new line.
-- At signing (Phase 5) it is written into the chart tables and extracted_field.
CREATE TABLE chart_draft (
  visit_id    INTEGER PRIMARY KEY REFERENCES visit(visit_id),
  chart_json  TEXT NOT NULL,
  model       TEXT,
  updated_at  TEXT NOT NULL
);

-- When a typed or spoken line was added (shown on the Dictate tab).
ALTER TABLE transcript_segment ADD COLUMN created_at TEXT;
