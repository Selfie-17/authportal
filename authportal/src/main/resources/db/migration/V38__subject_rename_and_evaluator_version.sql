-- A subject keeps its V2 profile when its name changes. Null: the profile still follows from the name.
ALTER TABLE academic_lab_courses ADD COLUMN evaluator_profile VARCHAR(64) NULL;

-- The exact version behind evaluator V2, as named by the workstation. Null: an older job that did not say it.
ALTER TABLE lab_evaluation_jobs ADD COLUMN evaluator_version VARCHAR(8) NULL;

-- Jobs that already ran with 2.1 say so at the foot of their report pages.
UPDATE lab_evaluation_jobs j SET j.evaluator_version = '2.1'
WHERE j.evaluator = 'V2' AND EXISTS (SELECT 1 FROM lab_evaluation_artifacts a
    WHERE a.job_id = j.id AND a.report_html LIKE '%Evaluator V2.1 %');
