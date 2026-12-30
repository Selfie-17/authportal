-- Evaluator v0: PaddleOCR reads the record, Qwen evaluates with approved course knowledge around it.
-- Only new tables; every earlier evaluation and evaluator stays as it is. To take it back, drop these four tables.
-- The texts and numbers for the semantic search are not here: MySQL has no vector type (see docs/EVALUATOR_V0.md).

-- What a subject teaches. The facts of a subject profile are VERIFIED, everything that a program found is INFERRED.
CREATE TABLE knowledge_concepts (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    profile VARCHAR(64) NOT NULL,
    concept_key VARCHAR(120) NOT NULL,
    name VARCHAR(120) NOT NULL,
    status VARCHAR(16) NOT NULL,
    source VARCHAR(200) NOT NULL,
    UNIQUE KEY uq_knowledge_concept (profile, concept_key)
) ENGINE=InnoDB;

CREATE TABLE knowledge_outcomes (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    profile VARCHAR(64) NOT NULL,
    code VARCHAR(20) NOT NULL,
    text VARCHAR(500) NOT NULL,
    source VARCHAR(200) NOT NULL,
    UNIQUE KEY uq_knowledge_outcome (profile, code)
) ENGINE=InnoDB;

-- The relationships that the portal's own tables do not hold. Each one starts or ends at a concept.
-- WORK_CONCEPT, CONCEPT_OUTCOME, CONCEPT_DIMENSION, CONCEPT_CONCEPT (both ways are one row), HANDIN_CONCEPT.
CREATE TABLE knowledge_links (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    kind VARCHAR(24) NOT NULL,
    concept_id BIGINT NOT NULL,
    work_id BIGINT NULL,
    handin_id BIGINT NULL,
    outcome_id BIGINT NULL,
    other_concept_id BIGINT NULL,
    dimension VARCHAR(4) NULL,
    confidence DECIMAL(4,3) NOT NULL,
    status VARCHAR(16) NOT NULL,
    source VARCHAR(200) NOT NULL,
    place VARCHAR(300) NOT NULL DEFAULT '',
    reviewed_by BIGINT NULL,
    link_key VARCHAR(100) NOT NULL,
    created_ms BIGINT NOT NULL,
    UNIQUE KEY uq_knowledge_link (link_key),
    KEY idx_knowledge_link_work (work_id, kind),
    KEY idx_knowledge_link_handin (handin_id),
    KEY idx_knowledge_link_concept (concept_id, kind),
    FOREIGN KEY (concept_id) REFERENCES knowledge_concepts (id) ON DELETE CASCADE,
    FOREIGN KEY (work_id) REFERENCES academic_work (id) ON DELETE CASCADE,
    FOREIGN KEY (handin_id) REFERENCES academic_handins (id) ON DELETE CASCADE,
    FOREIGN KEY (outcome_id) REFERENCES knowledge_outcomes (id) ON DELETE CASCADE,
    FOREIGN KEY (other_concept_id) REFERENCES knowledge_concepts (id) ON DELETE CASCADE,
    FOREIGN KEY (reviewed_by) REFERENCES users (id) ON DELETE SET NULL
) ENGINE=InnoDB;

-- What v0 knew about one submission: which searches worked, what they found, and what was used.
CREATE TABLE lab_evaluation_contexts (
    job_id CHAR(36) NOT NULL,
    work_id BIGINT NOT NULL,
    student_id VARCHAR(32) NOT NULL,
    ocr_state VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    ocr_reused BOOLEAN NOT NULL DEFAULT FALSE,
    code_files INT NOT NULL DEFAULT 0,
    vector_state VARCHAR(20) NOT NULL,
    vector_count INT NOT NULL DEFAULT 0,
    graph_state VARCHAR(20) NOT NULL,
    graph_count INT NOT NULL DEFAULT 0,
    model VARCHAR(100) NULL,
    config_version VARCHAR(60) NULL,
    state VARCHAR(16) NOT NULL,
    started_ms BIGINT NOT NULL,
    finished_ms BIGINT NULL,
    retrieval_json LONGTEXT NOT NULL,
    trace_json LONGTEXT NULL,
    PRIMARY KEY (job_id, work_id, student_id),
    FOREIGN KEY (job_id) REFERENCES lab_evaluation_jobs (id) ON DELETE CASCADE
) ENGINE=InnoDB;
