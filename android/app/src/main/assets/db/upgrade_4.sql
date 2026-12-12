-- =====================================================================
-- Database version 4 (Phase 5.1: the nurse's own edits to the chart).
-- =====================================================================

-- A value the nurse typed, or confirmed, on the Chart tab of a visit not signed yet.
-- Kept apart from the AI's draft (chart_draft) and laid over it, so dictation and Re-chart
-- never overwrite it. ai_value keeps what the AI had charted, for the record.
CREATE TABLE chart_edit (
  visit_id    INTEGER NOT NULL REFERENCES visit(visit_id),
  path        TEXT NOT NULL,          -- e.g. vitals.temp_f, assessment.respiratory, wound.periwound
  value       TEXT,                   -- what the nurse entered (null = cleared)
  ai_value    TEXT,                   -- what the AI had charted when she edited it
  confirmed   INTEGER NOT NULL DEFAULT 0,   -- 1 = "Looks right": the AI's value kept and checked
  edited_by   INTEGER REFERENCES clinician(clinician_id),
  edited_at   TEXT NOT NULL,
  PRIMARY KEY (visit_id, path)
);
