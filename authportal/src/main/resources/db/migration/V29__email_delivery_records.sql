-- Emails are recorded with the exact report they carry. Older rows keep NULL terms.
ALTER TABLE email_batches
    ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'REPORT',
    ADD COLUMN session_year INT NULL,
    ADD COLUMN semester TINYINT NULL,
    ADD COLUMN course_id BIGINT NULL,
    ADD INDEX idx_email_batches_creator (created_by, created_at);

UPDATE email_batches SET kind = 'FILE' WHERE week IN ('Custom', 'Raw');
UPDATE email_batches SET kind = 'ZIP' WHERE subject LIKE 'ZIP HTML Reports - %';

-- claim_key is filled only while a report is waiting or being sent, so it cannot be sent twice at once.
ALTER TABLE email_batch_recipients
    ADD COLUMN course_id BIGINT NULL,
    ADD COLUMN claim_key VARCHAR(160) NULL,
    ADD UNIQUE KEY uq_email_claim (claim_key),
    ADD INDEX idx_email_recipients_sent (status, sent_at);

ALTER TABLE email_automation_configs
    MODIFY COLUMN gmail_refresh_token VARCHAR(1024) NULL,
    ADD COLUMN session_year INT NULL,
    ADD COLUMN semester TINYINT NULL,
    ADD COLUMN course_id BIGINT NULL;
