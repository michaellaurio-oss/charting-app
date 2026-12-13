-- =====================================================================
-- Database version 7: import a patient from Epic (SMART on FHIR, sandbox).
-- =====================================================================

-- Which Epic patient a local patient came from (one row per import).
CREATE TABLE fhir_import (
  import_id        INTEGER PRIMARY KEY,
  patient_id       INTEGER NOT NULL REFERENCES patient(patient_id),
  fhir_server      TEXT NOT NULL,
  fhir_patient_id  TEXT NOT NULL,
  imported_at      TEXT NOT NULL
);

-- Provenance: the exact FHIR resource behind each imported row (patient, diagnosis, medication, allergy).
CREATE TABLE fhir_source (
  source_id      INTEGER PRIMARY KEY,
  table_name     TEXT NOT NULL,
  row_id         INTEGER NOT NULL,
  resource_type  TEXT NOT NULL,
  resource_id    TEXT NOT NULL,
  resource_json  TEXT NOT NULL,
  imported_at    TEXT NOT NULL
);
CREATE INDEX ix_fhir_source_row ON fhir_source (table_name, row_id);
