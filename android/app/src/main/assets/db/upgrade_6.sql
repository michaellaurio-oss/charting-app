-- =====================================================================
-- Database version 6 (Phase 5.5: a focused review of the physician requests).
-- =====================================================================

-- A second, short AI pass looks only at the requests (with the medication list and diagnoses) for ones that
-- clearly don't make sense as stated. Its notes, and which version of the requests they were for.
ALTER TABLE chart_draft ADD COLUMN review_json TEXT;
ALTER TABLE chart_draft ADD COLUMN review_for TEXT;
