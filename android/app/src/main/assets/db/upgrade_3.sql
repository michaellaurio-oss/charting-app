-- =====================================================================
-- Database version 3 (Phase 4: tap a value to hear what was said).
-- =====================================================================

-- The recognizer's pieces that were joined into this spoken line, each with the
-- time (ms into the recording) it ended: [{"t":"pulls 76 regular","e":41250}, ...].
-- Lets a chart value play just the part of the line it came from.
ALTER TABLE transcript_segment ADD COLUMN pieces_json TEXT;
