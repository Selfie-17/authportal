-- The evaluator that produced a job's reports. Everything before this version came from V1.
ALTER TABLE lab_evaluation_jobs ADD COLUMN evaluator VARCHAR(8) NOT NULL DEFAULT 'V1';

-- V2 writes a second page for the student. Only staff see it.
ALTER TABLE lab_evaluation_artifacts ADD COLUMN student_html LONGTEXT NULL;
