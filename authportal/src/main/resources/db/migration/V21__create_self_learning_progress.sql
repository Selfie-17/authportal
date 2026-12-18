CREATE TABLE IF NOT EXISTS self_learning_preferences (
    user_id BIGINT PRIMARY KEY,
    preferred_language VARCHAR(8) NOT NULL DEFAULT 'en',
    last_course_id VARCHAR(32) NULL,
    last_topic_number INT NULL,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    CONSTRAINT fk_self_learning_pref_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS self_learning_progress (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT NOT NULL,
    course_id VARCHAR(32) NOT NULL,
    topic_number INT NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    unlocked_part INT NOT NULL DEFAULT 0,
    completed_activities VARCHAR(255) NOT NULL DEFAULT '',
    last_visited_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    completed_at TIMESTAMP NULL,
    UNIQUE KEY uq_self_learning_user_course_topic (user_id, course_id, topic_number),
    KEY idx_self_learning_user_course (user_id, course_id),
    CONSTRAINT fk_self_learning_prog_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB;
