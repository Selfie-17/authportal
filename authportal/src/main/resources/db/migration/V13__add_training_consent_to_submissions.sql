-- V13: Add optional training consent flag and timestamp to submissions table
ALTER TABLE submissions
    ADD COLUMN training_consent BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN training_consent_at DATETIME(6) NULL;
