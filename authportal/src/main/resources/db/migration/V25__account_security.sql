-- Additive only. The previous application version ignores these columns and tables.
ALTER TABLE users
    -- Raised to end every session issued before it.
    ADD COLUMN token_version INT NOT NULL DEFAULT 0,
    -- TRUE once an administrator or the proven owner of the email address set the password.
    -- Existing passwords stay FALSE because public sign-up never proved who owned the address.
    ADD COLUMN password_confirmed BOOLEAN NOT NULL DEFAULT FALSE,
    -- TRUE while a password is suspended because Google was linked to an account whose password was unproven.
    ADD COLUMN password_held BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE password_reset_tokens (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    token_hash BINARY(32) NOT NULL,
    created_ms BIGINT NOT NULL,
    expires_ms BIGINT NOT NULL,
    used_ms BIGINT NULL,
    UNIQUE KEY uq_password_reset_hash (token_hash),
    KEY idx_password_reset_user (user_id, created_ms),
    CONSTRAINT fk_password_reset_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;
