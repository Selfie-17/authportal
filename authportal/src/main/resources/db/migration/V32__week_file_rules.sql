-- Optional file rules for a lab week. NULL means the limits of the whole portal apply.
ALTER TABLE academic_work
    -- Lower-case extensions separated by commas, for example '.c,.h,.pdf'
    ADD COLUMN allowed_extensions VARCHAR(300) NULL,
    ADD COLUMN max_files INT NULL,
    ADD COLUMN max_file_mb INT NULL;
