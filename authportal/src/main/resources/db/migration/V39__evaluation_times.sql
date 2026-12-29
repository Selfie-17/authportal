-- When the workstation began and ended a job, and what it did for each submission, for the administrator who started it.
-- Null: an older job, whose times were not kept.
ALTER TABLE lab_evaluation_jobs
    ADD COLUMN started_ms BIGINT NULL,
    ADD COLUMN finished_ms BIGINT NULL,
    ADD COLUMN timing_json LONGTEXT NULL;
