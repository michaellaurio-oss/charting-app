-- =====================================================================
-- Version 2 (Android) seed, run after v2_schema.sql.
-- Brings the database in line with version 1's patient list (visit-app.html)
-- so the six test scripts work: Dorothy Alvarez, Harold Kim, Rosa Delgado.
-- All patients are fictional.
-- =====================================================================

-- Names used in version 1
UPDATE clinician SET full_name = 'Jordan Lee' WHERE clinician_id = 1;
UPDATE clinician SET full_name = 'Priya Raman' WHERE clinician_id = 2;
INSERT INTO clinician (clinician_id, agency_id, full_name, credential, role, specialty)
VALUES (4, NULL, 'Marcus Webb', 'MD', 'physician', 'Pulmonology');

-- Dorothy Alvarez (already in seed.sql)
UPDATE patient SET member_id = 'MBR-7731-0429', preferred_visit_time = '09:00' WHERE patient_id = 1;

-- Harold Kim
INSERT INTO patient (patient_id, mrn, first_name, last_name, dob, sex, living_situation,
                     code_status, payer, primary_physician_id, member_id, preferred_visit_time)
VALUES (2, 'HH-0039954', 'Harold', 'Kim', '1940-11-02', 'M', 'Lives alone',
        'DNR', 'Medicare Part A', 4, 'MBR-5520-1187', '11:30');

INSERT INTO diagnosis (patient_id, icd10_code, description, is_primary) VALUES
 (2, 'J44.9',  'Chronic obstructive pulmonary disease', 1),
 (2, 'Z87.01', 'Personal history of pneumonia', 0);

INSERT INTO episode (episode_id, patient_id, agency_id, cert_start, cert_end, soc_date)
VALUES (2, 2, 1, '2026-11-20', '2027-01-18', '2026-11-20');

INSERT INTO medication (patient_id, name, dose, route, frequency, is_prn, ordered_by_id) VALUES
 (2, 'Tiotropium',    '18 mcg',   'inhaled', 'daily',        0, 4),
 (2, 'Albuterol HFA', '2 puffs',  'inhaled', 'q4h PRN',      1, 4),
 (2, 'Prednisone',    '10 mg',    'PO',      'daily (taper)',0, 4);

-- Rosa Delgado
INSERT INTO patient (patient_id, mrn, first_name, last_name, dob, sex, living_situation,
                     code_status, payer, primary_physician_id, member_id, preferred_visit_time)
VALUES (3, 'HH-0044102', 'Rosa', 'Delgado', '1955-06-21', 'F', 'Lives with husband',
        'Full Code', 'Medicare Advantage', 2, 'MBR-6604-3312', '14:15');

INSERT INTO diagnosis (patient_id, icd10_code, description, is_primary) VALUES
 (3, 'Z47.1',   'Aftercare following right hip replacement', 1),
 (3, 'Z96.641', 'Presence of right artificial hip joint', 0),
 (3, 'E11.9',   'Type 2 diabetes mellitus', 0);

INSERT INTO episode (episode_id, patient_id, agency_id, cert_start, cert_end, soc_date)
VALUES (3, 3, 1, '2026-11-25', '2027-01-23', '2026-11-25');

INSERT INTO medication (patient_id, name, dose, route, frequency, is_prn, ordered_by_id) VALUES
 (3, 'Enoxaparin',       '40 mg',    'subcut', 'daily',      0, 2),
 (3, 'Oxycodone',        '5 mg',     'PO',     'q6h PRN',    1, 2),
 (3, 'Insulin glargine', '18 units', 'subcut', 'at bedtime', 0, 2);
