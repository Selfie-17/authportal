package com.selva.authportal.service;

import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * One list for administrators over both submission systems: LEGACY (submissions) and LAB (academic hand-ins).
 * A lab submission is one student's work for one week, shown with its latest revision.
 * The list, its totals, the dashboard number and the ZIP all read the same query.
 */
@Service
@RequiredArgsConstructor
public class AdminSubmissionService {

    public record Filter(Integer week, String year, Integer section, String studentId, Integer semester,
                         Integer sessionYear, Long courseId, String branch, String studentName, Status status,
                         Boolean evaluated, String source) {}

    /** Old submissions have no deadline, so they are neither on time nor late. */
    public enum Status { ON_TIME, LATE, EVALUATED, NOT_EVALUATED }

    public enum Sort {
        SUBMITTED("e.submitted_ms"), STUDENT("e.student_id"), WEEK("e.week");

        private final String column;

        Sort(String column) {
            this.column = column;
        }
    }

    public record FileItem(long id, String originalFilename, Long fileSizeBytes) {}

    public record Item(String source, long id, String studentId, String userName, int week, String weekTitle, String year,
                       String section, String branch, Long courseId, String courseName, int semester, int sessionYear,
                       int version, Instant createdAt, Instant updatedAt, Boolean late, boolean reviewed,
                       List<FileItem> files) {}

    public record Page(List<Item> submissions, long totalItems, long totalFiles) {}

    private static final String IST = "(s.created_at + INTERVAL 330 MINUTE)";

    // The two systems were created with different text collations, so text is brought to one before it is combined.
    private static String text(String column) {
        return "CONVERT(" + column + " USING utf8mb4) COLLATE utf8mb4_unicode_ci";
    }

    /** Stored times are UTC. UNIX_TIMESTAMP would read them in the database server's own time zone. */
    private static String epochMs(String column) {
        return "TIMESTAMPDIFF(MICROSECOND, '1970-01-01', " + column + ") DIV 1000";
    }

    /** Every submission with its number of files. Counting them for each row is slow, so only the totals use this. */
    private static final String ALL_WITH_FILES = """
            WITH latest AS (
                SELECT work_id, student_id, MAX(revision) AS revision, MIN(submitted_ms) AS first_ms
                FROM academic_handins GROUP BY work_id, student_id
            ), everything AS (
                SELECT 'LEGACY' AS source, s.id, %s AS student_id, %s AS student_name, s.week, NULL AS week_title,
                       %s AS year_level, %s AS section_name, s.section AS section_number, %s AS branch,
                       s.course_id, COALESCE(s.semester, IF(MONTH(%s) BETWEEN 6 AND 11, 1, 2)) AS semester,
                       COALESCE(s.session_year, YEAR(%s) - IF(MONTH(%s) < 6, 1, 0)) AS session_year,
                       s.version, %s AS created_ms,
                       %s AS submitted_ms, NULL AS late, FALSE AS reviewed,
                       (SELECT COUNT(*) FROM submission_files f WHERE f.submission_id = s.id) AS file_count
                FROM submissions s JOIN users u ON u.id = s.user_id
                UNION ALL
                SELECT 'LAB', h.id, %s, %s, w.week_number, %s, %s, %s,
                       CAST(REGEXP_SUBSTR(x.section_name, '[0-9]+$') AS UNSIGNED), %s,
                       l.course_id, x.semester, x.session_year, h.revision, n.first_ms, h.submitted_ms, h.late,
                       (h.marks IS NOT NULL OR TRIM(COALESCE(h.feedback, '')) <> ''),
                       (SELECT COUNT(*) FROM academic_handin_files f WHERE f.handin_id = h.id)
                FROM latest n
                JOIN academic_handins h ON h.work_id = n.work_id AND h.student_id = n.student_id AND h.revision = n.revision
                JOIN academic_work w ON w.id = h.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_sections x ON x.id = l.section_id
                JOIN student_roster r ON r.student_id = h.student_id
            )
            """.formatted(text("s.student_id"), text("u.name"), text("s.year"), text("s.section"), text("s.branch"),
            IST, IST, IST, epochMs("s.created_at"), epochMs("s.updated_at"),
            text("h.student_id"), text("r.name"), text("w.title"), text("x.year_level"), text("x.section_name"), text("x.branch"));

    private static final String ALL = ALL_WITH_FILES.replaceAll("\\(SELECT COUNT\\(\\*\\) FROM \\w+_files f WHERE [^)]+\\)", "0");

    /** Only the given submissions of both systems. */
    private static final String CHOSEN = ALL
            .replace("FROM academic_handins GROUP BY", "FROM academic_handins WHERE (work_id, student_id) IN "
                    + "(SELECT c.work_id, c.student_id FROM academic_handins c WHERE c.id IN (:lab)) GROUP BY")
            .replace("ON u.id = s.user_id", "ON u.id = s.user_id WHERE s.id IN (:legacy)");

    /** The newest revision of every lab submission. */
    private static final String NEWEST = """
            FROM academic_handins h WHERE NOT EXISTS (SELECT 1 FROM academic_handins m
                WHERE m.work_id = h.work_id AND m.student_id = h.student_id AND m.revision > h.revision)
            """;

    private static final String COUNT = "(SELECT COUNT(*) FROM submissions) + (SELECT COUNT(*) FROM (SELECT 1 FROM academic_handins GROUP BY work_id, student_id) g)";

    private static final String EVALUATED = "(e.reviewed OR e.source = 'LEGACY' AND "
            + EvaluatedWork.condition("e.student_id", "e.week", "e.semester", "e.course_id", "e.session_year") + ")";

    private final NamedParameterJdbcTemplate jdbc;
    private final StorageCleanup cleanup;
    private final AuditService audit;

    private static String where(Filter f, MapSqlParameterSource params) {
        var parts = new ArrayList<String>();
        add(parts, params, "e.week = :week", "week", f.week());
        add(parts, params, "e.year_level = :year", "year", blankToNull(f.year()));
        add(parts, params, "e.section_number = :section", "section", f.section());
        add(parts, params, "e.semester = :semester", "semester", f.semester());
        add(parts, params, "e.session_year = :session", "session", f.sessionYear());
        add(parts, params, "e.course_id = :course", "course", f.courseId());
        String student = blankToNull(f.studentId());
        add(parts, params, "e.student_id LIKE :student", "student",
                student == null ? null : "%" + AcademicWorkService.literal(student) + "%");
        String name = blankToNull(f.studentName());
        add(parts, params, "e.student_name LIKE :name", "name",
                name == null ? null : "%" + AcademicWorkService.literal(name) + "%");
        add(parts, params, "e.branch = :branch", "branch", blankToNull(f.branch()));
        if (f.status() != null) {
            parts.add(switch (f.status()) {
                case ON_TIME -> "e.late = FALSE";
                case LATE -> "e.late = TRUE";
                case EVALUATED -> EVALUATED;
                case NOT_EVALUATED -> "NOT " + EVALUATED;
            });
        }
        if (f.evaluated() != null) parts.add((f.evaluated() ? "" : "NOT ") + EVALUATED);
        if (blankToNull(f.source()) != null) {
            if (!List.of("LEGACY", "LAB").contains(f.source())) throw new IllegalArgumentException("Unknown submission source.");
            add(parts, params, "e.source = :source", "source", f.source());
        }
        return parts.isEmpty() ? "" : " WHERE " + String.join(" AND ", parts);
    }

    private static void add(List<String> parts, MapSqlParameterSource params, String sql, String name, Object value) {
        if (value == null) return;
        parts.add(sql);
        params.addValue(name, value);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Transactional(readOnly = true)
    public Page page(Filter filter, Sort sort, boolean ascending, int page, int size) {
        var params = new MapSqlParameterSource();
        String where = where(filter, params);
        // Without a filter the totals need no details of the submissions.
        var totals = where.isEmpty() ? jdbc.queryForMap("SELECT " + COUNT + " AS items, "
                + "(SELECT COUNT(*) FROM submission_files) + (SELECT COUNT(*) FROM academic_handin_files f JOIN (SELECT h.id " + NEWEST
                + ") n ON n.id = f.handin_id) AS files", params)
                : jdbc.queryForMap(ALL_WITH_FILES + "SELECT COUNT(*) AS items, COALESCE(SUM(e.file_count), 0) AS files FROM everything e"
                + where, params);
        params.addValue("size", size).addValue("offset", (long) page * size);
        String order = " ORDER BY " + sort.column + (ascending ? " ASC" : " DESC")
                + ", e.submitted_ms DESC, e.source, e.id DESC";
        String source = ALL;
        if (where.isEmpty() && sort == Sort.SUBMITTED) {
            // The usual view: choose the page by time alone, then read only its submissions.
            var ids = Map.of("LEGACY", new ArrayList<>(List.of(-1L)), "LAB", new ArrayList<>(List.of(-1L)));
            jdbc.query("SELECT e.source, e.id FROM (SELECT 'LEGACY' AS source, s.id, " + epochMs("s.updated_at") + " AS submitted_ms FROM submissions s"
                    + " UNION ALL SELECT 'LAB', h.id, h.submitted_ms " + NEWEST + ") e" + order + " LIMIT :size OFFSET :offset", params, row -> {
                ids.get(row.getString("source")).add(row.getLong("id"));
            });
            params.addValue("legacy", ids.get("LEGACY")).addValue("lab", ids.get("LAB")).addValue("offset", 0);
            source = CHOSEN;
        }
        // The inner query picks the page first, so evaluation records are only looked up for its rows.
        List<Item> items = jdbc.query(source + "SELECT e.*, " + EVALUATED + " AS evaluated, c.lab_name FROM (SELECT * FROM everything e"
                + where + order + " LIMIT :size OFFSET :offset) e LEFT JOIN academic_lab_courses c ON c.id = e.course_id"
                + order, params, AdminSubmissionService::item);
        return new Page(withFiles(items), ((Number) totals.get("items")).longValue(), ((Number) totals.get("files")).longValue());
    }

    public long count() {
        Long total = jdbc.queryForObject("SELECT " + COUNT, Map.of(), Long.class);
        return total == null ? 0 : total;
    }

    private static Item item(ResultSet r, int row) throws SQLException {
        return new Item(r.getString("source"), r.getLong("id"), r.getString("student_id"), r.getString("student_name"),
                r.getInt("week"), r.getString("week_title"), r.getString("year_level"), r.getString("section_name"),
                r.getString("branch"), r.getObject("course_id", Long.class), r.getString("lab_name"), r.getInt("semester"),
                r.getInt("session_year"), r.getInt("version"), Instant.ofEpochMilli(r.getLong("created_ms")),
                Instant.ofEpochMilli(r.getLong("submitted_ms")), r.getObject("late") == null ? null : r.getBoolean("late"),
                r.getBoolean("evaluated"), List.of());
    }

    private List<Item> withFiles(List<Item> items) {
        Map<String, List<FileItem>> files = new HashMap<>();
        load(items, "LEGACY", "SELECT submission_id AS owner, id, original_filename AS name, file_size_bytes AS size FROM submission_files WHERE submission_id IN (:ids) ORDER BY id", files);
        load(items, "LAB", "SELECT handin_id AS owner, id, filename AS name, NULL AS size FROM academic_handin_files WHERE handin_id IN (:ids) ORDER BY id", files);
        return items.stream().map(i -> new Item(i.source(), i.id(), i.studentId(), i.userName(), i.week(), i.weekTitle(),
                i.year(), i.section(), i.branch(), i.courseId(), i.courseName(), i.semester(), i.sessionYear(), i.version(),
                i.createdAt(), i.updatedAt(), i.late(), i.reviewed(),
                files.getOrDefault(i.source() + i.id(), List.of()))).toList();
    }

    private void load(List<Item> items, String source, String sql, Map<String, List<FileItem>> into) {
        var ids = items.stream().filter(i -> i.source().equals(source)).map(Item::id).toList();
        if (ids.isEmpty()) return;
        jdbc.query(sql, Map.of("ids", ids), r -> {
            into.computeIfAbsent(source + r.getLong("owner"), key -> new ArrayList<>())
                    .add(new FileItem(r.getLong("id"), r.getString("name"), r.getObject("size", Long.class)));
        });
    }

    /** The choices that occur in real records. */
    @Transactional(readOnly = true)
    public Map<String, Object> filterOptions() {
        var rows = jdbc.queryForList("""
                SELECT COALESCE(s.session_year, YEAR(%s) - IF(MONTH(%s) < 6, 1, 0)) AS session_year, %s AS year_level, s.section AS section_number, %s AS branch
                FROM submissions s GROUP BY 1, 2, 3, 4
                UNION
                SELECT x.session_year, %s, CAST(REGEXP_SUBSTR(x.section_name, '[0-9]+$') AS UNSIGNED), %s FROM academic_sections x
                WHERE EXISTS (SELECT 1 FROM academic_labs l JOIN academic_work w ON w.lab_id = l.id JOIN academic_handins h ON h.work_id = w.id WHERE l.section_id = x.id)
                """.formatted(IST, IST, text("s.year"), text("s.branch"), text("x.year_level"), text("x.branch")), Map.of());
        return Map.of(
                "sessionYears", distinct(rows, "session_year", true),
                "years", distinct(rows, "year_level", false),
                "sections", distinct(rows, "section_number", false),
                "branches", distinct(rows, "branch", false),
                "courses", jdbc.queryForList("""
                        SELECT id AS courseId, lab_name AS labName, branch, semester, session_year AS sessionYear
                        FROM academic_lab_courses ORDER BY session_year DESC, semester DESC, lab_name, branch
                        """, Map.of()));
    }

    private static List<Object> distinct(List<Map<String, Object>> rows, String column, boolean newestFirst) {
        var values = rows.stream().map(r -> r.get(column)).filter(java.util.Objects::nonNull)
                .map(v -> v instanceof Number n ? (Object) n.intValue() : v).distinct().sorted().toList();
        return newestFirst ? values.reversed() : values;
    }

    /** Exactly the files of the submissions the list shows for this filter, over all its pages. */
    @Transactional(readOnly = true)
    public List<ZipDownload.Item> zipItems(Filter filter) {
        if (filter.week() == null) throw new IllegalArgumentException("Choose a week to download its submissions.");
        var params = new MapSqlParameterSource();
        String where = where(filter, params);
        return jdbc.query(ALL + """
                SELECT e.*, c.lab_name, f.name, f.storage_key FROM everything e
                LEFT JOIN academic_lab_courses c ON c.id = e.course_id
                JOIN (
                    SELECT 'LEGACY' AS source, f.submission_id AS owner, f.id, %s AS name,
                           %s AS storage_key
                    FROM submission_files f JOIN submissions s ON s.id = f.submission_id
                    UNION ALL
                    SELECT 'LAB', handin_id, id, %s, %s FROM academic_handin_files
                ) f ON f.source = e.source AND f.owner = e.id
                """.formatted(text("f.original_filename"),
                        text("COALESCE(NULLIF(TRIM(f.storage_key), ''), CONCAT(TRIM(BOTH '/' FROM REPLACE(s.storage_path, CHAR(92), '/')), '/', f.stored_filename))"),
                        text("filename"), text("storage_key"))
                + where + " ORDER BY e.section_number, e.student_id, e.source, e.id, f.id", params, (r, row) -> {
            String folder = filter.section() != null ? "week-%d-sec-%d".formatted(filter.week(), filter.section())
                    : "week-%d/sec-%s".formatted(filter.week(), r.getString("section_name"));
            String subject = r.getString("lab_name");
            return new ZipDownload.Item(folder + "/" + r.getString("student_id")
                    + (subject == null ? "" : "/" + subject.replace('/', '-')) + "/" + r.getString("name"),
                    r.getString("storage_key"), Instant.ofEpochMilli(r.getLong("submitted_ms")));
        });
    }

    /** Deletes one student's work for one lab week, with all its revisions. Reviewed work is kept. */
    @Transactional
    public void deleteLabSubmission(long handinId) {
        var target = jdbc.queryForList("""
                SELECT all_revisions.id, all_revisions.work_id, all_revisions.revision,
                       (all_revisions.marks IS NOT NULL OR TRIM(COALESCE(all_revisions.feedback, '')) <> '') AS reviewed
                FROM academic_handins chosen JOIN academic_handins all_revisions
                  ON all_revisions.work_id = chosen.work_id AND all_revisions.student_id = chosen.student_id
                WHERE chosen.id = :id FOR UPDATE
                """, Map.of("id", handinId));
        if (target.isEmpty()) throw new ResourceNotFoundException("Submission not found.");
        if (target.stream().anyMatch(r -> ((Number) r.get("reviewed")).intValue() == 1)) {
            throw new ConflictException("This submission has already been evaluated, so it cannot be deleted. "
                    + "The teacher must first remove the marks and feedback.");
        }
        var ids = target.stream().map(r -> r.get("id")).toList();
        var keys = jdbc.queryForList("SELECT storage_key FROM academic_handin_files WHERE handin_id IN (:ids)",
                Map.of("ids", ids), String.class);
        jdbc.update("DELETE FROM academic_handin_files WHERE handin_id IN (:ids)", Map.of("ids", ids));
        jdbc.update("DELETE FROM academic_handins WHERE id IN (:ids)", Map.of("ids", ids));
        audit.done("LAB_SUBMISSION_DELETED", "HANDIN", handinId,
                "week record " + target.getFirst().get("work_id") + ", revisions " + ids.size() + ", files " + keys.size());
        cleanup.afterCommit(keys);
    }
}
