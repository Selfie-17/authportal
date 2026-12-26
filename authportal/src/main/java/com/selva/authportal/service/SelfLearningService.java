package com.selva.authportal.service;

import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Persists authenticated student self-learning progress, unlocked lesson parts,
 * completed activities, last visited topic, and preferred language.
 */
@Service
@RequiredArgsConstructor
public class SelfLearningService {

    private static final Set<String> VALID_COURSES = Set.of("c", "oop", "dsa", "git", "cv");
    private static final Set<String> VALID_LANGUAGES = Set.of("en", "te");

    private final NamedParameterJdbcTemplate jdbc;

    public record ProgressInput(
            String courseId,
            int topicNumber,
            Boolean completed,
            Integer unlockedPart,
            String completedActivities,
            Boolean undo
    ) {}

    @Transactional(readOnly = true)
    public Map<String, Object> getProgress(User actor) {
        List<Map<String, Object>> prefs = jdbc.queryForList("""
                SELECT preferred_language AS preferredLanguage,
                       last_course_id AS lastCourseId,
                       last_topic_number AS lastTopicNumber
                FROM self_learning_preferences
                WHERE user_id = :userId
                """, Map.of("userId", actor.getId()));

        String preferredLanguage = "en";
        String lastCourseId = null;
        Integer lastTopicNumber = null;
        if (!prefs.isEmpty()) {
            Map<String, Object> pref = prefs.getFirst();
            if (pref.get("preferredLanguage") != null) {
                preferredLanguage = pref.get("preferredLanguage").toString();
            }
            if (pref.get("lastCourseId") != null) {
                lastCourseId = pref.get("lastCourseId").toString();
            }
            if (pref.get("lastTopicNumber") instanceof Number n) {
                lastTopicNumber = n.intValue();
            }
        }

        List<Map<String, Object>> topics = jdbc.queryForList("""
                SELECT course_id AS courseId,
                       topic_number AS topicNumber,
                       completed,
                       unlocked_part AS unlockedPart,
                       completed_activities AS completedActivities,
                       last_visited_at AS lastVisitedAt,
                       completed_at AS completedAt
                FROM self_learning_progress
                WHERE user_id = :userId
                ORDER BY course_id ASC, topic_number ASC
                """, Map.of("userId", actor.getId()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("preferredLanguage", preferredLanguage);
        result.put("lastCourseId", lastCourseId);
        result.put("lastTopicNumber", lastTopicNumber);
        result.put("topics", topics);
        return result;
    }

    @Transactional
    public Map<String, Object> saveProgress(User actor, ProgressInput input) {
        String courseId = normalizeCourseId(input.courseId());
        if (input.topicNumber() < 1 || input.topicNumber() > 100) {
            throw new IllegalArgumentException("Topic number must be between 1 and 100.");
        }
        boolean completed = Boolean.TRUE.equals(input.completed());
        int unlockedPart = input.unlockedPart() != null ? Math.max(0, Math.min(input.unlockedPart(), 50)) : 0;
        String activities = input.completedActivities() == null ? "" : input.completedActivities().strip();
        if (activities.length() > 255) {
            activities = activities.substring(0, 255);
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("userId", actor.getId());
        params.put("courseId", courseId);
        params.put("topicNumber", input.topicNumber());
        params.put("completed", completed);
        params.put("undo", Boolean.TRUE.equals(input.undo()) && !completed);
        params.put("unlockedPart", unlockedPart);
        params.put("activities", activities);

        jdbc.update("""
                INSERT INTO self_learning_progress
                    (user_id, course_id, topic_number, completed, unlocked_part, completed_activities, last_visited_at, completed_at)
                VALUES
                    (:userId, :courseId, :topicNumber, :completed, :unlockedPart, :activities, CURRENT_TIMESTAMP,
                     CASE WHEN :completed THEN CURRENT_TIMESTAMP ELSE NULL END)
                ON DUPLICATE KEY UPDATE
                    completed = (VALUES(completed) OR (completed AND NOT :undo)),
                    unlocked_part = GREATEST(unlocked_part, VALUES(unlocked_part)),
                    completed_activities = CASE
                        WHEN CHAR_LENGTH(VALUES(completed_activities)) >= CHAR_LENGTH(completed_activities)
                        THEN VALUES(completed_activities)
                        ELSE completed_activities
                    END,
                    last_visited_at = CURRENT_TIMESTAMP,
                    completed_at = CASE
                        WHEN :undo THEN NULL
                        WHEN completed_at IS NOT NULL THEN completed_at
                        WHEN VALUES(completed) THEN CURRENT_TIMESTAMP
                        ELSE NULL
                    END
                """, params);

        jdbc.update("""
                INSERT INTO self_learning_preferences (user_id, preferred_language, last_course_id, last_topic_number)
                VALUES (:userId, 'en', :courseId, :topicNumber)
                ON DUPLICATE KEY UPDATE
                    last_course_id = VALUES(last_course_id),
                    last_topic_number = VALUES(last_topic_number)
                """, Map.of("userId", actor.getId(), "courseId", courseId, "topicNumber", input.topicNumber()));

        return getProgress(actor);
    }

    @Transactional
    public Map<String, Object> savePreferences(User actor, String preferredLanguage) {
        String lang = preferredLanguage == null ? "en" : preferredLanguage.trim().toLowerCase(Locale.ROOT);
        if (!VALID_LANGUAGES.contains(lang)) {
            throw new IllegalArgumentException("Preferred language must be 'en' or 'te'.");
        }
        jdbc.update("""
                INSERT INTO self_learning_preferences (user_id, preferred_language)
                VALUES (:userId, :lang)
                ON DUPLICATE KEY UPDATE preferred_language = VALUES(preferred_language)
                """, Map.of("userId", actor.getId(), "lang", lang));
        return getProgress(actor);
    }

    private static String normalizeCourseId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Course ID is required.");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!VALID_COURSES.contains(normalized)) {
            throw new IllegalArgumentException("Unsupported course ID: " + raw);
        }
        return normalized;
    }
}
