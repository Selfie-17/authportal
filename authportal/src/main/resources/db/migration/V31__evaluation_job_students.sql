-- One row per student in an AI evaluation job. Status pages read these instead of the large result documents,
-- and the unique key keeps the same work from being queued twice, whichever administrator asks.
ALTER TABLE lab_evaluation_jobs ADD COLUMN students INT NOT NULL DEFAULT 0;

CREATE TABLE lab_evaluation_students (
    job_id CHAR(36) NOT NULL,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    revision INT,
    state VARCHAR(16) NOT NULL,
    marks JSON,
    message VARCHAR(400) NOT NULL DEFAULT '',
    active TINYINT GENERATED ALWAYS AS (CASE WHEN state IN ('QUEUED', 'RUNNING') THEN 1 END) STORED,
    PRIMARY KEY (job_id, work_id, student_id),
    UNIQUE KEY uq_lab_eval_active (work_id, student_id, active),
    FOREIGN KEY (job_id) REFERENCES lab_evaluation_jobs (id) ON DELETE CASCADE
);

UPDATE lab_evaluation_jobs SET students = COALESCE(JSON_LENGTH(request_json, '$.handins'), 0)
WHERE JSON_VALID(request_json);

-- Finished work takes its state and marks from the stored results.
INSERT INTO lab_evaluation_students (job_id, work_id, student_id, revision, state, marks, message)
SELECT j.id, r.work_id, r.student_id, r.revision, CASE r.state WHEN 'DRAFT' THEN 'EVALUATED' ELSE r.state END,
       JSON_EXTRACT(r.evaluation, '$.faculty_view.experiments[*].marks.total'), LEFT(COALESCE(r.message, ''), 400)
FROM lab_evaluation_jobs j
JOIN JSON_TABLE(j.result_json, '$.results[*]' COLUMNS (
    work_id BIGINT PATH '$.workId', student_id VARCHAR(32) PATH '$.studentId', revision INT PATH '$.revision',
    state VARCHAR(16) PATH '$.status', message VARCHAR(4000) PATH '$.message', evaluation JSON PATH '$.evaluation')) r
WHERE j.result_json IS NOT NULL AND j.state NOT IN ('QUEUED', 'RUNNING') AND r.state IN ('DRAFT', 'FAILED');

-- Waiting, running and failed jobs without results take it from the request. If two waiting jobs already hold
-- the same student, the older one keeps the claim.
INSERT IGNORE INTO lab_evaluation_students (job_id, work_id, student_id, revision, state)
SELECT j.id, h.work_id, h.student_id, h.revision, j.state
FROM lab_evaluation_jobs j
JOIN JSON_TABLE(j.request_json, '$.handins[*]' COLUMNS (
    work_id BIGINT PATH '$.workId', student_id VARCHAR(32) PATH '$.studentId', revision INT PATH '$.revision',
    submitted VARCHAR(5) PATH '$.submitted')) h
WHERE j.result_json IS NULL AND j.state IN ('QUEUED', 'RUNNING', 'FAILED') AND h.submitted = 'true'
ORDER BY j.created_ms;
