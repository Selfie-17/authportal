-- One row that is locked while the daily email limit is checked, so two batches cannot both use the last places.
CREATE TABLE email_quota_lock (
    id TINYINT NOT NULL PRIMARY KEY
) ENGINE=InnoDB;

INSERT INTO email_quota_lock(id) VALUES (1);
