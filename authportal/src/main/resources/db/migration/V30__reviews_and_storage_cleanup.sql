-- Who reviewed a lab hand-in and when. Unknown for older reviews.
ALTER TABLE academic_handins
    ADD COLUMN reviewed_by BIGINT NULL,
    ADD COLUMN reviewed_ms BIGINT NULL,
    ADD COLUMN review_version INT NOT NULL DEFAULT 0;

-- Stored files that are no longer used but could not be deleted yet.
CREATE TABLE storage_cleanup (
    storage_key VARCHAR(500) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY,
    created_ms BIGINT NOT NULL,
    attempts INT NOT NULL DEFAULT 1,
    next_try_ms BIGINT NOT NULL,
    KEY idx_storage_cleanup_due (next_try_ms)
) ENGINE=InnoDB;
