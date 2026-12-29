package com.selva.authportal.service;

import org.springframework.transaction.support.TransactionTemplate;
import java.util.function.Function;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.zip.ZipInputStream;

@Service
@RequiredArgsConstructor
@Slf4j
public class AcademicWorkService {
    private static final String LAB = """
            SELECT l.id,c.id AS courseId,c.lab_name AS name,s.id AS sectionId,s.branch,s.session_year AS sessionYear,
                   s.semester,s.year_level AS year,s.section_name AS section
            FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id
            JOIN academic_lab_courses c ON c.id=l.course_id
            """;
    private static final String WORK_FIELDS = """
            w.id,w.lab_id AS labId,w.week_number AS week,w.title,w.instructions,
              w.require_code AS requireCode,w.require_pdf AS requirePdf,w.allow_late AS allowLate,
              w.deadline_ms AS deadline,w.published_ms AS published,w.workbook_name AS workbookName,w.version,
              w.allowed_extensions AS allowedExtensions,w.max_files AS maxFiles,w.max_file_mb AS maxFileMb
            """;
    private static final String WORK = "SELECT " + WORK_FIELDS + " FROM academic_work w ";
    private static final String LATEST_WEEK_HANDINS = """
            WITH latest AS (
                SELECT work_id,student_id,MAX(revision) AS revision FROM academic_handins
                WHERE work_id=:work GROUP BY work_id,student_id
            )
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final StorageService storage;
    private final SubmissionService legacySubmissions;
    private final FileFormatRegistry fileFormatRegistry;
    private final TransactionTemplate transactions;
    private final StorageCleanup cleanup;
    private final AuditService audit;

    /** A student still belongs to a week while enrolled in its section, or for good once they have handed something in. */
    static final String STILL_ASSIGNED = """
            (EXISTS (SELECT 1 FROM academic_labs al JOIN academic_enrollments ae ON ae.section_id=al.section_id
                     WHERE al.id=w.lab_id AND ae.student_id=a.student_id)
             OR EXISTS (SELECT 1 FROM academic_handins ah WHERE ah.work_id=a.work_id AND ah.student_id=a.student_id))
            """;

    private static final long MAX_RESOURCE_BYTES = 25L * 1024 * 1024;
    private static final Map<String, String> RESOURCE_MIME_TYPES = Map.ofEntries(
            Map.entry(".pdf", "application/pdf"),
            Map.entry(".doc", "application/msword"),
            Map.entry(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry(".ppt", "application/vnd.ms-powerpoint"),
            Map.entry(".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry(".xls", "application/vnd.ms-excel"),
            Map.entry(".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry(".c", "text/x-c"),
            Map.entry(".h", "text/x-c-header"),
            Map.entry(".cpp", "text/x-c++src"),
            Map.entry(".java", "text/x-java-source"),
            Map.entry(".html", "text/html"),
            Map.entry(".css", "text/css"),
            Map.entry(".js", "application/javascript"),
            Map.entry(".py", "text/x-python"),
            Map.entry(".txt", "text/plain"),
            Map.entry(".md", "text/markdown"),
            Map.entry(".zip", "application/zip")
    );
    private static final List<String> RESOURCE_TYPES = List.of(
            "LAB_MANUAL", "SOURCE_CODE", "README", "SAMPLE_OUTPUT", "OTHER"
    );

    private static final List<String> CODE_HANDIN_EXTENSIONS = List.of(
            ".c", ".h", ".cpp", ".cc", ".py", ".java", ".js", ".jsx", ".ts", ".tsx", ".html", ".css", ".sql", ".zip"
    );
    private static final int MAX_HANDIN_FILES = FileFormatRegistry.MAX_HANDIN_FILES;
    private static final int MAX_HANDIN_MB = (int) (FileFormatRegistry.DEFAULT_MAX_BYTES / (1024 * 1024));

    public record WorkInput(int week, String title, String instructions, boolean requireCode, boolean requirePdf,
                            boolean allowLate, Long deadline, Integer version, boolean publish,
                            List<String> allowedExtensions, Integer maxFiles, Integer maxFileMb) {
        /** A week without its own file rules. */
        public WorkInput(int week, String title, String instructions, boolean requireCode, boolean requirePdf,
                         boolean allowLate, Long deadline, Integer version, boolean publish) {
            this(week, title, instructions, requireCode, requirePdf, allowLate, deadline, version, publish, null, null, null);
        }

        RulesInput rules() {
            return new RulesInput(requireCode, requirePdf, allowLate, deadline, allowedExtensions, maxFiles, maxFileMb);
        }
    }
    /** What a week asks of a submission. No deadline, types or limits means that nothing beyond the portal's own limits applies. */
    public record RulesInput(boolean requireCode, boolean requirePdf, boolean allowLate, Long deadline,
                             List<String> allowedExtensions, Integer maxFiles, Integer maxFileMb) {}
    /** Without rules only the title is saved and the rules stay as they are. */
    public record TitleInput(String title, Integer version, RulesInput rules) {
        public TitleInput(String title, Integer version) {
            this(title, version, null);
        }
    }
    public record ReviewInput(String feedback, BigDecimal marks, Integer version) {
        public ReviewInput(String feedback, BigDecimal marks) { this(feedback, marks, null); }
    }
    public record Download(String key, String filename) {}
    public record ZipFile(String studentId, long fileId, String key, String filename) {}
    public record SubmissionsOverviewFilter(
            Integer sessionYear,
            Integer semester,
            String branch,
            String engineeringYear,
            String section,
            Long facultyId,
            Long labId,
            Long workId,
            Integer weekNumber,
            String status,
            String search,
            int page,
            int size
    ) {}

    public Map<String, Object> getUploadConfig() {
        return fileFormatRegistry.toConfigResponse();
    }

    public List<Map<String, Object>> facultyLabs(User actor) {
        return jdbc.queryForList("""
                SELECT l.id,c.id AS courseId,c.lab_name AS name,s.id AS sectionId,s.branch,s.session_year AS sessionYear,
                       s.semester,s.year_level AS year,s.section_name AS section,
                       COALESCE(wc.totalWeeks,0) AS weekCount,
                       COALESCE(wc.publishedWeeks,0) AS publishedCount
                FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id
                JOIN academic_lab_courses c ON c.id=l.course_id
                JOIN academic_lab_faculty f ON f.lab_id=l.id
                LEFT JOIN (
                    SELECT lab_id, COUNT(*) AS totalWeeks,
                           SUM(CASE WHEN published_ms IS NOT NULL THEN 1 ELSE 0 END) AS publishedWeeks
                    FROM academic_work GROUP BY lab_id
                ) wc ON wc.lab_id=l.id
                WHERE f.faculty_id=:actor ORDER BY s.session_year DESC,s.semester DESC,c.lab_name,s.year_level,s.section_name
                """,
                Map.of("actor", actor.getId()));
    }

    /**
     * Centralized read-only submissions overview for TEACHER (strictly assigned labs) and ADMIN (institution-wide).
     * Never trusts frontend-supplied facultyId for TEACHER accounts and returns HTTP 403 for unassigned labId/workId.
     */
    public Map<String, Object> submissionsOverview(User actor, SubmissionsOverviewFilter filter) {
        if (actor == null || (actor.getRole() != Role.TEACHER && actor.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Only faculty and administrators can view submissions.");
        }
        boolean isAdmin = actor.getRole() == Role.ADMIN;
        int safePage = Math.max(0, filter.page());
        int safeSize = Math.min(Math.max(1, filter.size()), 500);

        // Explicit 403 checks for TEACHER requesting an unassigned labId or workId
        if (!isAdmin) {
            if (filter.labId() != null) {
                Integer assigned = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM academic_lab_faculty WHERE lab_id = :labId AND faculty_id = :actor",
                        Map.of("labId", filter.labId(), "actor", actor.getId()), Integer.class);
                if (assigned == null || assigned == 0) {
                    throw new AccessDeniedException("You are not assigned to the requested lab.");
                }
            }
            if (filter.workId() != null) {
                var workLab = jdbc.queryForList(
                        "SELECT lab_id FROM academic_work WHERE id = :workId",
                        Map.of("workId", filter.workId()), Long.class);
                if (workLab.isEmpty()) {
                    throw new ResourceNotFoundException("The requested academic work is unavailable.");
                }
                Integer assigned = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM academic_lab_faculty WHERE lab_id = :labId AND faculty_id = :actor",
                        Map.of("labId", workLab.get(0), "actor", actor.getId()), Integer.class);
                if (assigned == null || assigned == 0) {
                    throw new AccessDeniedException("You are not assigned to the requested week.");
                }
            }
        }

        var baseParams = new MapSqlParameterSource();
        String scopeJoin = "";
        if (!isAdmin) {
            scopeJoin = " JOIN academic_lab_faculty alf_scope ON alf_scope.lab_id = l.id AND alf_scope.faculty_id = :actor ";
            baseParams.addValue("actor", actor.getId());
        }

        // Single query for all authorized labs (drives dependent filter dropdowns cleanly)
        var accessibleLabs = jdbc.queryForList("""
                SELECT l.id AS labId, c.lab_name AS labName, c.id AS courseId,
                       s.session_year AS sessionYear, s.semester, s.branch,
                       s.year_level AS engineeringYear, s.section_name AS section
                FROM academic_labs l
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                """ + scopeJoin + """
                ORDER BY s.session_year DESC, s.semester DESC, c.lab_name, s.branch, s.year_level, s.section_name
                """, baseParams);

        // Pre-aggregate faculty -> lab mapping in ONE query (ADMIN only; never expose other faculty to TEACHER)
        Map<Long, List<Map<String, Object>>> facultyByLab = new HashMap<>();
        List<Map<String, Object>> facultyOptions = new ArrayList<>();
        if (isAdmin) {
            var facRows = jdbc.queryForList("""
                    SELECT alf.lab_id AS labId, u.id AS facultyId,
                           COALESCE(af.name, u.name, u.email) AS facultyName,
                           u.email AS facultyEmail
                    FROM academic_lab_faculty alf
                    JOIN users u ON u.id = alf.faculty_id
                    LEFT JOIN academic_faculty af ON af.user_id = u.id
                    ORDER BY facultyName, u.id
                    """, Map.of());
            Map<Long, Map<String, Object>> uniqueFac = new java.util.LinkedHashMap<>();
            for (var fr : facRows) {
                long fLabId = ((Number) fr.get("labId")).longValue();
                long fId = ((Number) fr.get("facultyId")).longValue();
                String fName = String.valueOf(fr.get("facultyName"));
                String fEmail = fr.get("facultyEmail") == null ? "" : String.valueOf(fr.get("facultyEmail"));
                var entry = Map.<String, Object>of("id", fId, "name", fName, "email", fEmail);
                facultyByLab.computeIfAbsent(fLabId, k -> new ArrayList<>()).add(entry);
                uniqueFac.putIfAbsent(fId, entry);
            }
            facultyOptions.addAll(uniqueFac.values());
        }

        // Single query for all authorized (lab, week) submission counts using CTEs (zero N+1)
        var queryParams = new MapSqlParameterSource();
        var whereClauses = new ArrayList<String>();
        whereClauses.add("(w.published_ms IS NOT NULL OR COALESCE(hs.submittedCount, 0) > 0 OR TRIM(w.title) <> '')");
        if (!isAdmin) {
            queryParams.addValue("actor", actor.getId());
        }
        if (filter.sessionYear() != null) {
            whereClauses.add("s.session_year = :sessionYear");
            queryParams.addValue("sessionYear", filter.sessionYear());
        }
        if (filter.semester() != null) {
            whereClauses.add("s.semester = :semester");
            queryParams.addValue("semester", filter.semester());
        }
        if (filter.branch() != null && !filter.branch().isBlank() && !"ALL".equalsIgnoreCase(filter.branch().trim())) {
            whereClauses.add("s.branch = :branch");
            queryParams.addValue("branch", filter.branch().trim());
        }
        if (filter.engineeringYear() != null && !filter.engineeringYear().isBlank() && !"ALL".equalsIgnoreCase(filter.engineeringYear().trim())) {
            whereClauses.add("s.year_level = :engineeringYear");
            queryParams.addValue("engineeringYear", filter.engineeringYear().trim());
        }
        if (filter.section() != null && !filter.section().isBlank() && !"ALL".equalsIgnoreCase(filter.section().trim())) {
            whereClauses.add("s.section_name = :section");
            queryParams.addValue("section", filter.section().trim());
        }
        if (isAdmin && filter.facultyId() != null) {
            whereClauses.add("EXISTS (SELECT 1 FROM academic_lab_faculty alf_f WHERE alf_f.lab_id = l.id AND alf_f.faculty_id = :facultyId)");
            queryParams.addValue("facultyId", filter.facultyId());
        }
        if (filter.labId() != null) {
            whereClauses.add("l.id = :labId");
            queryParams.addValue("labId", filter.labId());
        }
        if (filter.workId() != null) {
            whereClauses.add("w.id = :workId");
            queryParams.addValue("workId", filter.workId());
        }
        if (filter.weekNumber() != null) {
            whereClauses.add("w.week_number = :weekNumber");
            queryParams.addValue("weekNumber", filter.weekNumber());
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            String pattern = "%" + literal(filter.search().trim().toLowerCase(Locale.ROOT)) + "%";
            queryParams.addValue("search", pattern);
            whereClauses.add("""
                    (
                        EXISTS (
                            SELECT 1 FROM academic_work_audience wa_s
                            JOIN student_roster sr_s ON sr_s.student_id = wa_s.student_id
                            WHERE wa_s.work_id = w.id
                              AND (LOWER(sr_s.student_id) LIKE :search OR LOWER(sr_s.name) LIKE :search)
                        )
                        OR (
                            w.published_ms IS NULL AND EXISTS (
                                SELECT 1 FROM academic_enrollments ae_s
                                JOIN student_roster sr_e ON sr_e.student_id = ae_s.student_id
                                WHERE ae_s.section_id = s.id
                                  AND (LOWER(sr_e.student_id) LIKE :search OR LOWER(sr_e.name) LIKE :search)
                            )
                        )
                    )
                    """);
        }

        String whereSql = " WHERE " + String.join(" AND ", whereClauses) + " ";

        var rawRows = jdbc.queryForList("""
                WITH latest AS (
                    SELECT work_id, student_id, MAX(revision) AS revision
                    FROM academic_handins
                    GROUP BY work_id, student_id
                ),
                handin_stats AS (
                    SELECT h.work_id,
                           COUNT(*) AS submittedCount,
                           SUM(CASE WHEN h.late = 1 THEN 1 ELSE 0 END) AS lateCount,
                           SUM(CASE WHEN h.marks IS NOT NULL OR (h.feedback IS NOT NULL AND TRIM(h.feedback) <> '') THEN 1 ELSE 0 END) AS reviewedCount
                    FROM latest x
                    JOIN academic_handins h ON h.work_id = x.work_id AND h.student_id = x.student_id AND h.revision = x.revision
                    GROUP BY h.work_id
                ),
                audience_counts AS (
                    SELECT a.work_id, COUNT(*) AS cnt FROM academic_work_audience a JOIN academic_work w ON w.id = a.work_id
                    WHERE """ + STILL_ASSIGNED + """
                    GROUP BY a.work_id
                ),
                enroll_counts AS (
                    SELECT section_id, COUNT(*) AS cnt FROM academic_enrollments GROUP BY section_id
                )
                SELECT l.id AS labId,
                       c.lab_name AS labName,
                       s.session_year AS sessionYear,
                       s.semester,
                       s.branch,
                       s.year_level AS engineeringYear,
                       s.section_name AS section,
                       w.id AS workId,
                       w.week_number AS weekNumber,
                       w.title,
                       w.deadline_ms AS dueDate,
                       w.published_ms AS publishedMs,
                       CASE WHEN w.published_ms IS NOT NULL THEN COALESCE(aud.cnt, 0) ELSE COALESCE(enr.cnt, 0) END AS enrolledCount,
                       COALESCE(hs.submittedCount, 0) AS submittedCount,
                       COALESCE(hs.lateCount, 0) AS lateCount,
                       COALESCE(hs.reviewedCount, 0) AS reviewedCount
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                """ + scopeJoin + """
                LEFT JOIN handin_stats hs ON hs.work_id = w.id
                LEFT JOIN audience_counts aud ON aud.work_id = w.id
                LEFT JOIN enroll_counts enr ON enr.section_id = s.id
                """ + whereSql + """
                ORDER BY s.session_year DESC, s.semester DESC, c.lab_name, s.branch, s.year_level, s.section_name, w.week_number
                """, queryParams);

        String normalizedStatus = filter.status() == null ? "" : filter.status().trim().toUpperCase(Locale.ROOT);
        List<Map<String, Object>> filteredRows = new ArrayList<>();
        long totalSubmitted = 0;
        long totalPending = 0;
        long totalLate = 0;
        long totalReviewed = 0;

        for (var r : rawRows) {
            long rowLabId = ((Number) r.get("labId")).longValue();
            int enrolled = ((Number) r.get("enrolledCount")).intValue();
            int submitted = ((Number) r.get("submittedCount")).intValue();
            int late = ((Number) r.get("lateCount")).intValue();
            int reviewed = ((Number) r.get("reviewedCount")).intValue();
            // Nobody is asked to hand in work for a week that is not published.
            int pending = r.get("publishedMs") == null ? 0 : Math.max(enrolled - submitted, 0);

            if (!normalizedStatus.isEmpty() && !"ALL".equals(normalizedStatus)) {
                boolean keep = switch (normalizedStatus) {
                    case "SUBMITTED" -> submitted > 0;
                    case "PENDING" -> pending > 0;
                    case "LATE" -> late > 0;
                    case "REVIEWED" -> reviewed > 0;
                    default -> true;
                };
                if (!keep) continue;
            }

            totalSubmitted += submitted;
            totalPending += pending;
            totalLate += late;
            totalReviewed += reviewed;

            var row = new java.util.LinkedHashMap<String, Object>();
            row.put("labId", rowLabId);
            row.put("labName", r.get("labName"));
            row.put("sessionYear", r.get("sessionYear"));
            row.put("semester", r.get("semester"));
            row.put("branch", r.get("branch"));
            row.put("engineeringYear", r.get("engineeringYear"));
            row.put("section", r.get("section"));
            row.put("workId", r.get("workId"));
            row.put("weekNumber", r.get("weekNumber"));
            row.put("title", r.get("title"));
            row.put("dueDate", r.get("dueDate"));
            row.put("published", r.get("publishedMs") != null);
            row.put("enrolledCount", enrolled);
            row.put("submittedCount", submitted);
            row.put("pendingCount", pending);
            row.put("lateCount", late);
            row.put("reviewedCount", reviewed);
            if (isAdmin) {
                var facList = facultyByLab.getOrDefault(rowLabId, List.of());
                row.put("faculty", facList);
                row.put("facultyNames", facList.stream().map(m -> String.valueOf(m.get("name"))).collect(java.util.stream.Collectors.joining(", ")));
            }
            filteredRows.add(row);
        }

        int totalRows = filteredRows.size();
        int fromIdx = Math.min(safePage * safeSize, totalRows);
        int toIdx = Math.min(fromIdx + safeSize, totalRows);
        var pagedRows = filteredRows.subList(fromIdx, toIdx);

        // Include facultyIds on accessible lab options for ADMIN so Faculty -> Lab dependent filtering works seamlessly
        List<Map<String, Object>> labOptions = new ArrayList<>();
        for (var l : accessibleLabs) {
            var opt = new java.util.LinkedHashMap<String, Object>(l);
            if (isAdmin) {
                long optLabId = ((Number) l.get("labId")).longValue();
                opt.put("facultyIds", facultyByLab.getOrDefault(optLabId, List.of()).stream()
                        .map(m -> m.get("id")).toList());
            }
            labOptions.add(opt);
        }

        // Week options scoped to authorized labs (no extra N+1)
        var weekOptions = jdbc.queryForList("""
                SELECT w.id AS workId, w.lab_id AS labId, w.week_number AS weekNumber, w.title
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                """ + scopeJoin + """
                WHERE (w.published_ms IS NOT NULL OR TRIM(w.title) <> '' OR EXISTS (SELECT 1 FROM academic_handins h WHERE h.work_id = w.id))
                ORDER BY w.lab_id, w.week_number
                """, baseParams);

        var summary = new java.util.LinkedHashMap<String, Object>();
        summary.put("totalClassesWeeks", totalRows);
        summary.put("totalSubmitted", totalSubmitted);
        summary.put("totalPending", totalPending);
        summary.put("totalLate", totalLate);
        summary.put("totalReviewed", totalReviewed);

        var filterOptions = new java.util.LinkedHashMap<String, Object>();
        filterOptions.put("labs", labOptions);
        filterOptions.put("weeks", weekOptions);
        filterOptions.put("faculty", facultyOptions);
        filterOptions.put("defaultSessionYear", AcademicScope.currentSessionYear());
        filterOptions.put("defaultSemester", AcademicScope.currentSemester());

        var response = new java.util.LinkedHashMap<String, Object>();
        response.put("role", actor.getRole().name());
        response.put("summary", summary);
        response.put("rows", pagedRows);
        response.put("totalRows", totalRows);
        response.put("page", safePage);
        response.put("size", safeSize);
        response.put("filterOptions", filterOptions);
        return response;
    }

    /**
     * Individual student-level submissions endpoint for TEACHER (strictly assigned labs) and ADMIN (all labs).
     * Returns one row per (student, lab, week) with actual uploaded file metadata fetched in a single batch query.
     */
    public Map<String, Object> submissionsStudents(User actor, SubmissionsOverviewFilter filter, boolean withOptions) {
        if (actor == null || (actor.getRole() != Role.TEACHER && actor.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Only faculty and administrators can view submissions.");
        }
        boolean isAdmin = actor.getRole() == Role.ADMIN;
        int safePage = Math.max(0, filter.page());
        int safeSize = Math.min(Math.max(1, filter.size()), 100);

        // Explicit 403 checks for TEACHER requesting an unassigned labId or workId
        if (!isAdmin) {
            if (filter.labId() != null) {
                Integer assigned = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM academic_lab_faculty WHERE lab_id = :labId AND faculty_id = :actor",
                        Map.of("labId", filter.labId(), "actor", actor.getId()), Integer.class);
                if (assigned == null || assigned == 0) {
                    throw new AccessDeniedException("You are not assigned to the requested lab.");
                }
            }
            if (filter.workId() != null) {
                var workLab = jdbc.queryForList(
                        "SELECT lab_id FROM academic_work WHERE id = :workId",
                        Map.of("workId", filter.workId()), Long.class);
                if (workLab.isEmpty()) {
                    throw new ResourceNotFoundException("The requested academic work is unavailable.");
                }
                Integer assigned = jdbc.queryForObject(
                        "SELECT COUNT(*) FROM academic_lab_faculty WHERE lab_id = :labId AND faculty_id = :actor",
                        Map.of("labId", workLab.get(0), "actor", actor.getId()), Integer.class);
                if (assigned == null || assigned == 0) {
                    throw new AccessDeniedException("You are not assigned to the requested week.");
                }
            }
        }

        String scopeJoin = isAdmin ? "" : MY_LABS;

        // Build filtered student-level query
        var queryParams = new MapSqlParameterSource();
        var whereClauses = new ArrayList<String>();
        // Work already handed in stays visible to staff after its week is unpublished.
        whereClauses.add("(h.id IS NOT NULL OR (w.published_ms IS NOT NULL AND " + STILL_ASSIGNED + "))");
        if (!isAdmin) {
            queryParams.addValue("actor", actor.getId());
        }
        if (filter.sessionYear() != null) {
            whereClauses.add("s.session_year = :sessionYear");
            queryParams.addValue("sessionYear", filter.sessionYear());
        }
        if (filter.semester() != null) {
            whereClauses.add("s.semester = :semester");
            queryParams.addValue("semester", filter.semester());
        }
        if (filter.branch() != null && !filter.branch().isBlank() && !"ALL".equalsIgnoreCase(filter.branch().trim())) {
            whereClauses.add("s.branch = :branch");
            queryParams.addValue("branch", filter.branch().trim());
        }
        if (filter.engineeringYear() != null && !filter.engineeringYear().isBlank() && !"ALL".equalsIgnoreCase(filter.engineeringYear().trim())) {
            whereClauses.add("s.year_level = :engineeringYear");
            queryParams.addValue("engineeringYear", filter.engineeringYear().trim());
        }
        if (filter.section() != null && !filter.section().isBlank() && !"ALL".equalsIgnoreCase(filter.section().trim())) {
            whereClauses.add("s.section_name = :section");
            queryParams.addValue("section", filter.section().trim());
        }
        if (isAdmin && filter.facultyId() != null) {
            whereClauses.add("EXISTS (SELECT 1 FROM academic_lab_faculty alf_f WHERE alf_f.lab_id = l.id AND alf_f.faculty_id = :facultyId)");
            queryParams.addValue("facultyId", filter.facultyId());
        }
        if (filter.labId() != null) {
            whereClauses.add("l.id = :labId");
            queryParams.addValue("labId", filter.labId());
        }
        if (filter.workId() != null) {
            whereClauses.add("w.id = :workId");
            queryParams.addValue("workId", filter.workId());
        }
        if (filter.weekNumber() != null) {
            whereClauses.add("w.week_number = :weekNumber");
            queryParams.addValue("weekNumber", filter.weekNumber());
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            String pattern = "%" + literal(filter.search().trim().toLowerCase(Locale.ROOT)) + "%";
            queryParams.addValue("search", pattern);
            whereClauses.add("""
                    (LOWER(r.student_id) LIKE :search
                     OR LOWER(r.name) LIKE :search
                     OR EXISTS (SELECT 1 FROM academic_handin_files sf WHERE sf.handin_id = h.id AND LOWER(sf.filename) LIKE :search))
                    """);
        }

        String normalizedStatus = filter.status() == null ? "" : filter.status().trim().toUpperCase(Locale.ROOT);
        switch (normalizedStatus) {
            case "SUBMITTED" -> whereClauses.add("h.id IS NOT NULL");
            case "ON_TIME" -> whereClauses.add("h.id IS NOT NULL AND h.late = 0");
            case "LATE" -> whereClauses.add("h.id IS NOT NULL AND h.late = 1");
            case "PENDING" -> whereClauses.add("h.id IS NULL");
            case "AI_DRAFT" -> whereClauses.add(AiDraftReviewService.WAITING);
            case "REVIEWED" -> whereClauses.add("h.id IS NOT NULL AND (h.marks IS NOT NULL OR (h.feedback IS NOT NULL AND TRIM(h.feedback) <> ''))");
            default -> { }
        }

        String whereSql = " WHERE " + String.join(" AND ", whereClauses) + " ";

        String fromSql = """
                FROM academic_work_audience a
                JOIN academic_work w ON w.id = a.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN student_roster r ON r.student_id = a.student_id
                """ + scopeJoin + """
                LEFT JOIN academic_handins h ON h.work_id = a.work_id AND h.student_id = a.student_id AND NOT EXISTS (
                    SELECT 1 FROM academic_handins m WHERE m.work_id = h.work_id AND m.student_id = h.student_id AND m.revision > h.revision)
                """ + whereSql;

        Integer totalCountObj = jdbc.queryForObject("SELECT COUNT(*) " + fromSql, queryParams, Integer.class);
        int totalRows = totalCountObj != null ? totalCountObj : 0;
        int totalPages = totalRows == 0 ? 1 : (int) Math.ceil((double) totalRows / safeSize);
        int clampedPage = Math.min(safePage, Math.max(0, totalPages - 1));
        int offset = clampedPage * safeSize;

        queryParams.addValue("limit", safeSize);
        queryParams.addValue("offset", offset);

        String order = """
                 ORDER BY (CASE WHEN h.id IS NULL THEN 1 ELSE 0 END),
                         h.submitted_ms DESC,
                         c.lab_name, s.section_name, w.week_number, r.student_id
                """;
        // The rows of the page are chosen first, so the wide columns and the AI drafts are read only for them.
        var rawRows = jdbc.queryForList("""
                SELECT a.work_id AS workId,
                       w.lab_id AS labId,
                       c.lab_name AS labName,
                       s.session_year AS sessionYear,
                       s.semester,
                       s.branch,
                       s.year_level AS engineeringYear,
                       s.section_name AS section,
                       w.week_number AS weekNumber,
                       w.title AS weekTitle,
                       w.deadline_ms AS dueDate,
                       w.published_ms AS publishedMs,
                       r.student_id AS studentId,
                       r.name AS studentName,
                       h.id AS handinId,
                       h.revision,
                       h.submitted_ms AS submittedAt,
                       h.late,
                       h.marks,
                       h.feedback,
                """ + AiDraftReviewService.WAITING + " AS aiDraft FROM (SELECT a.work_id, a.student_id, h.id AS handin_id " + fromSql + order + """
                LIMIT :limit OFFSET :offset) a
                JOIN academic_work w ON w.id = a.work_id
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                JOIN student_roster r ON r.student_id = a.student_id
                LEFT JOIN academic_handins h ON h.id = a.handin_id
                """ + order, queryParams);

        // Single batched query for all uploaded files belonging to this page's hand-ins (zero N+1)
        List<Long> handinIds = rawRows.stream()
                .map(r -> r.get("handinId"))
                .filter(Objects::nonNull)
                .map(v -> ((Number) v).longValue())
                .distinct()
                .toList();

        Map<Long, List<Map<String, Object>>> filesByHandin = new HashMap<>();
        if (!handinIds.isEmpty()) {
            var fileRows = jdbc.queryForList("""
                    SELECT id, handin_id AS handinId, filename
                    FROM academic_handin_files
                    WHERE handin_id IN (:ids)
                    ORDER BY id
                    """, Map.of("ids", handinIds));
            for (var fr : fileRows) {
                long hid = ((Number) fr.get("handinId")).longValue();
                filesByHandin.computeIfAbsent(hid, k -> new ArrayList<>())
                        .add(Map.of("id", fr.get("id"), "filename", fr.get("filename")));
            }
        }

        var facultyByLab = isAdmin
                ? facultyByLab(rawRows.stream().map(r -> ((Number) r.get("labId")).longValue()).distinct().toList())
                : Map.<Long, List<Map<String, Object>>>of();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var r : rawRows) {
            long rowLabId = ((Number) r.get("labId")).longValue();
            Long handinId = r.get("handinId") == null ? null : ((Number) r.get("handinId")).longValue();
            boolean late = Boolean.TRUE.equals(r.get("late"))
                    || (r.get("late") instanceof Number n && n.intValue() == 1);
            Object marks = r.get("marks");
            String feedback = r.get("feedback") == null ? null : String.valueOf(r.get("feedback"));
            boolean reviewed = handinId != null && (marks != null || (feedback != null && !feedback.isBlank()));

            String submissionStatus;
            String reviewStatus;
            if (handinId == null) {
                submissionStatus = "PENDING";
                reviewStatus = "—";
            } else {
                // When it was handed in and whether it was reviewed are separate facts.
                submissionStatus = late ? "LATE" : "SUBMITTED";
                reviewStatus = marks != null ? "Graded" : reviewed ? "Reviewed" : "Pending Review";
            }

            var row = new java.util.LinkedHashMap<String, Object>();
            row.put("rowKey", r.get("workId") + ":" + r.get("studentId"));
            row.put("studentId", r.get("studentId"));
            row.put("studentName", r.get("studentName"));
            row.put("branch", r.get("branch"));
            row.put("engineeringYear", r.get("engineeringYear"));
            row.put("section", r.get("section"));
            row.put("sessionYear", r.get("sessionYear"));
            row.put("semester", r.get("semester"));
            row.put("labId", rowLabId);
            row.put("labName", r.get("labName"));
            row.put("workId", r.get("workId"));
            row.put("weekNumber", r.get("weekNumber"));
            row.put("weekTitle", r.get("weekTitle"));
            row.put("dueDate", r.get("dueDate"));
            row.put("published", r.get("publishedMs") != null);
            row.put("handinId", handinId);
            row.put("revision", r.get("revision"));
            row.put("submittedAt", r.get("submittedAt"));
            row.put("late", late);
            row.put("marks", marks);
            row.put("feedback", feedback);
            row.put("reviewed", reviewed);
            row.put("submissionStatus", submissionStatus);
            row.put("reviewStatus", reviewStatus);
            row.put("aiDraft", enabled(r, "aiDraft"));
            row.put("files", handinId == null ? List.of() : filesByHandin.getOrDefault(handinId, List.of()));
            if (isAdmin) {
                var facList = facultyByLab.getOrDefault(rowLabId, List.of());
                row.put("facultyNames", facList.stream()
                        .map(m -> String.valueOf(m.get("name")))
                        .collect(java.util.stream.Collectors.joining(", ")));
            }
            rows.add(row);
        }

        var response = new java.util.LinkedHashMap<String, Object>();
        response.put("role", actor.getRole().name());
        response.put("rows", rows);
        response.put("totalRows", totalRows);
        response.put("page", clampedPage);
        response.put("size", safeSize);
        response.put("totalPages", totalPages);
        if (withOptions) response.put("filterOptions", submissionFilterOptions(actor));
        return response;
    }

    private static final String MY_LABS =
            " JOIN academic_lab_faculty alf_scope ON alf_scope.lab_id = l.id AND alf_scope.faculty_id = :actor ";

    public Map<String, Object> submissionsStudents(User actor, SubmissionsOverviewFilter filter) {
        return submissionsStudents(actor, filter, true);
    }

    /** The classes, weeks and teachers this person can filter by. */
    public Map<String, Object> submissionFilterOptions(User actor) {
        if (actor == null || (actor.getRole() != Role.TEACHER && actor.getRole() != Role.ADMIN)) {
            throw new AccessDeniedException("Only faculty and administrators can view submissions.");
        }
        boolean isAdmin = actor.getRole() == Role.ADMIN;
        var baseParams = new MapSqlParameterSource();
        String scopeJoin = isAdmin ? "" : MY_LABS;
        if (!isAdmin) baseParams.addValue("actor", actor.getId());

        // Authorized labs for dependent filter dropdowns
        var accessibleLabs = jdbc.queryForList("""
                SELECT l.id AS labId, c.lab_name AS labName, c.id AS courseId,
                       s.session_year AS sessionYear, s.semester, s.branch,
                       s.year_level AS engineeringYear, s.section_name AS section
                FROM academic_labs l
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                """ + scopeJoin + """
                ORDER BY s.session_year DESC, s.semester DESC, c.lab_name, s.branch, s.year_level, s.section_name
                """, baseParams);

        var facultyByLab = isAdmin ? facultyByLab(null) : Map.<Long, List<Map<String, Object>>>of();
        var facultyOptions = facultyByLab.values().stream().flatMap(List::stream).distinct()
                .sorted(java.util.Comparator.comparing(f -> String.valueOf(f.get("name")), String.CASE_INSENSITIVE_ORDER)).toList();

        // Include facultyIds on accessible lab options for ADMIN dependent filtering
        List<Map<String, Object>> labOptions = new ArrayList<>();
        for (var l : accessibleLabs) {
            var opt = new java.util.LinkedHashMap<String, Object>(l);
            if (isAdmin) {
                long optLabId = ((Number) l.get("labId")).longValue();
                opt.put("facultyIds", facultyByLab.getOrDefault(optLabId, List.of()).stream()
                        .map(m -> m.get("id")).toList());
            }
            labOptions.add(opt);
        }

        var weekOptions = jdbc.queryForList("""
                SELECT w.id AS workId, w.lab_id AS labId, w.week_number AS weekNumber, w.title
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                """ + scopeJoin + """
                WHERE w.published_ms IS NOT NULL OR EXISTS (SELECT 1 FROM academic_handins h WHERE h.work_id = w.id)
                ORDER BY w.lab_id, w.week_number
                """, baseParams);

        var filterOptions = new java.util.LinkedHashMap<String, Object>();
        filterOptions.put("labs", labOptions);
        filterOptions.put("weeks", weekOptions);
        filterOptions.put("faculty", facultyOptions);
        filterOptions.put("defaultSessionYear", AcademicScope.currentSessionYear());
        filterOptions.put("defaultSemester", AcademicScope.currentSemester());
        return filterOptions;
    }

    /** Teachers per lab, for the given labs or for all when null. */
    private Map<Long, List<Map<String, Object>>> facultyByLab(List<Long> labIds) {
        Map<Long, List<Map<String, Object>>> result = new HashMap<>();
        if (labIds != null && labIds.isEmpty()) return result;
        var params = new MapSqlParameterSource();
        if (labIds != null) params.addValue("labs", labIds);
        jdbc.query("""
                SELECT alf.lab_id, u.id, COALESCE(af.name, u.name, u.email) AS name, COALESCE(u.email, '') AS email
                FROM academic_lab_faculty alf
                JOIN users u ON u.id = alf.faculty_id
                LEFT JOIN academic_faculty af ON af.user_id = u.id
                """ + (labIds == null ? "" : " WHERE alf.lab_id IN (:labs) ") + " ORDER BY name, u.id", params, row -> {
            result.computeIfAbsent(row.getLong("lab_id"), key -> new ArrayList<>()).add(Map.of(
                    "id", row.getLong("id"), "name", row.getString("name"), "email", row.getString("email")));
        });
        return result;
    }

    public Map<String, Object> lab(User actor, long labId) {
        var lab = labAccess(actor, labId, false);
        var weeks = queryLabWeeks(labId);
        if (weeks.isEmpty()) {
            seedDefaultWeeksIfEmpty(labId);
            weeks = queryLabWeeks(labId);
        }
        return Map.of("lab", lab, "weeks", weeks);
    }

    public Map<String, Object> teacherWeek(User actor, long labId, long workId) {
        var lab = labAccess(actor, labId, false);
        var week = one(WORK + "WHERE w.id=:work AND w.lab_id=:lab", Map.of("work", workId, "lab", labId));
        var resources = jdbc.queryForList("""
                SELECT id, work_id AS workId, display_name AS displayName, original_filename AS originalFilename,
                       resource_type AS resourceType, mime_type AS mimeType, file_size AS fileSize,
                       display_order AS displayOrder, created_at AS createdAt
                FROM academic_work_resources
                WHERE work_id = :work
                ORDER BY display_order, id
                """, Map.of("work", workId));
        Integer submissionCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_handins WHERE work_id = :work",
                Map.of("work", workId), Integer.class);
        return Map.of(
                "lab", lab,
                "week", week,
                "resources", resources,
                "submissionCount", submissionCount != null ? submissionCount : 0
        );
    }

    private static final int MAX_WEEKS_PER_LAB = 12;
    private static final long EARLIEST_DEADLINE = java.time.Instant.parse("2020-01-01T00:00:00Z").toEpochMilli();
    private static final long FURTHEST_DEADLINE = java.time.Duration.ofDays(5 * 366).toMillis();

    @Transactional
    public Map<String, Object> createNextWeek(User actor, long labId) {
        labAccess(actor, labId, true);
        var existing = jdbc.queryForList(
                "SELECT id, week_number AS weekNumber FROM academic_work WHERE lab_id = :lab ORDER BY week_number ASC, id ASC FOR UPDATE",
                Map.of("lab", labId));
        if (existing.size() >= MAX_WEEKS_PER_LAB) {
            throw new IllegalArgumentException("You can create a maximum of 12 weeks for this lab.");
        }
        var used = existing.stream().map(w -> ((Number) w.get("weekNumber")).intValue()).collect(java.util.stream.Collectors.toSet());
        int weekNumber = 1;
        while (used.contains(weekNumber)) weekNumber++;
        long workId = insert("""
                INSERT INTO academic_work(
                    lab_id,week_number,title,instructions,require_code,require_pdf,allow_late,deadline_ms,published_ms
                ) VALUES (:lab,:week,'','',TRUE,TRUE,TRUE,NULL,NULL)
                """, new MapSqlParameterSource().addValue("lab", labId).addValue("week", weekNumber));
        return one(WORK + "WHERE w.id=:work AND w.lab_id=:lab", Map.of("work", workId, "lab", labId));
    }

    @Transactional
    public Map<String, Object> updateWeekTitle(User actor, long labId, long workId, TitleInput input) {
        var lab = labAccess(actor, labId, true);
        var existing = one(WORK + "WHERE w.id=:work AND w.lab_id=:lab FOR UPDATE", Map.of("work", workId, "lab", labId));
        if (input != null && input.version() != null && !existing.get("version").equals(input.version())) {
            throw new ConflictException("This week changed. Reopen the week before saving.");
        }
        String cleanTitle = normalizeOptionalTitle(input == null ? null : input.title());
        if (existing.get("published") != null && cleanTitle.isEmpty()) {
            throw new IllegalArgumentException("Enter a week title before saving a published week.");
        }
        saveRules(workId, input);
        jdbc.update("UPDATE academic_work SET title=:title, version=version+1 WHERE id=:work AND lab_id=:lab",
                Map.of("title", cleanTitle, "work", workId, "lab", labId));
        return teacherWeek(actor, ((Number) lab.get("id")).longValue(), workId);
    }

    /** New rules count for later submissions. Work that was handed in keeps its files, marks and its own late mark. */
    private void saveRules(long workId, TitleInput input) {
        if (input == null || input.rules() == null) return;
        if (input.version() == null) throw new IllegalArgumentException("Reopen the week before changing its rules.");
        RulesInput rules = input.rules();
        String allowed = checkRulesInput(rules);
        jdbc.update("""
                UPDATE academic_work SET require_code=:code,require_pdf=:pdf,allow_late=:late,deadline_ms=:deadline,
                  allowed_extensions=:allowed,max_files=:maxFiles,max_file_mb=:maxFileMb WHERE id=:id
                """, new MapSqlParameterSource("id", workId)
                .addValue("code", rules.requireCode()).addValue("pdf", rules.requirePdf())
                .addValue("late", rules.allowLate()).addValue("deadline", rules.deadline())
                .addValue("allowed", allowed).addValue("maxFiles", rules.maxFiles()).addValue("maxFileMb", rules.maxFileMb()));
    }

    @Transactional
    public Map<String, Object> publishWeek(User actor, long labId, long workId, TitleInput input) {
        var lab = labAccess(actor, labId, true);
        var existing = one(WORK + "WHERE w.id=:work AND w.lab_id=:lab FOR UPDATE", Map.of("work", workId, "lab", labId));
        if (input != null && input.version() != null && !existing.get("version").equals(input.version())) {
            throw new ConflictException("This week changed. Reopen the week before publishing.");
        }
        String cleanTitle = input != null && input.title() != null
                ? normalizeOptionalTitle(input.title())
                : normalizeOptionalTitle((String) existing.get("title"));
        if (cleanTitle.isEmpty()) {
            throw new IllegalArgumentException("Enter a week title before publishing.");
        }
        saveRules(workId, input);
        Object deadline = input == null || input.rules() == null ? existing.get("deadline") : input.rules().deadline();
        // A week that was published before may be shown again after its deadline.
        if (existing.get("published") == null && deadline != null
                && ((Number) deadline).longValue() <= System.currentTimeMillis()
                && jdbc.queryForObject("SELECT COUNT(*) FROM academic_work_audience WHERE work_id=:work",
                        Map.of("work", workId), Integer.class) == 0) {
            throw new IllegalArgumentException("Choose a deadline after the publish time.");
        }
        Integer materialCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_work_resources WHERE work_id = :work",
                Map.of("work", workId), Integer.class);
        if ((materialCount == null || materialCount == 0) && existing.get("workbookName") == null) {
            throw new IllegalArgumentException("Upload at least one lab material before publishing.");
        }
        Integer enrolledCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_enrollments WHERE section_id = :section",
                Map.of("section", lab.get("sectionId")), Integer.class);
        if (enrolledCount == null || enrolledCount == 0) {
            throw new IllegalArgumentException("Enroll students in this section before publishing.");
        }
        Long publishedMs = existing.get("published") != null ? number(existing, "published") : System.currentTimeMillis();
        jdbc.update("""
                UPDATE academic_work SET title=:title, published_ms=:published, version=version+1
                WHERE id=:work AND lab_id=:lab
                """, Map.of("title", cleanTitle, "published", publishedMs, "work", workId, "lab", labId));
        jdbc.update("""
                INSERT IGNORE INTO academic_work_audience(work_id,student_id)
                SELECT :work,student_id FROM academic_enrollments WHERE section_id=:section
                """, Map.of("work", workId, "section", lab.get("sectionId")));
        return teacherWeek(actor, labId, workId);
    }

    @Transactional
    public Map<String, Object> unpublishWeek(User actor, long labId, long workId) {
        labAccess(actor, labId, true);
        one(WORK + "WHERE w.id=:work AND w.lab_id=:lab FOR UPDATE", Map.of("work", workId, "lab", labId));
        jdbc.update("""
                UPDATE academic_work SET published_ms=NULL, version=version+1
                WHERE id=:work AND lab_id=:lab
                """, Map.of("work", workId, "lab", labId));
        return teacherWeek(actor, labId, workId);
    }

    @Transactional
    public void deleteWeek(User actor, long labId, long workId) {
        labAccess(actor, labId, true);
        var existing = one("""
                SELECT id, workbook_key AS workbookKey FROM academic_work
                WHERE id=:work AND lab_id=:lab FOR UPDATE
                """, Map.of("work", workId, "lab", labId));
        Integer submissions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_handins WHERE work_id = :work",
                Map.of("work", workId), Integer.class);
        if (submissions != null && submissions > 0) {
            throw new IllegalArgumentException("Cannot delete this week because student submissions already exist.");
        }
        var resourceKeys = jdbc.queryForList(
                "SELECT storage_key FROM academic_work_resources WHERE work_id = :work",
                Map.of("work", workId), String.class);
        String workbookKey = (String) existing.get("workbookKey");

        jdbc.update("DELETE FROM academic_work_audience WHERE work_id = :work", Map.of("work", workId));
        jdbc.update("DELETE FROM academic_work_resources WHERE work_id = :work", Map.of("work", workId));
        jdbc.update("DELETE FROM academic_work WHERE id = :work AND lab_id = :lab", Map.of("work", workId, "lab", labId));

        // Renumber remaining weeks for THIS lab only inside the same transaction (preserving IDs & FKs)
        var remainingWeeks = jdbc.queryForList(
                """
                SELECT w.id, w.week_number AS weekNumber,
                       (w.published_ms IS NOT NULL OR EXISTS (SELECT 1 FROM academic_work_audience a WHERE a.work_id = w.id)) AS fixed
                FROM academic_work w WHERE w.lab_id = :lab ORDER BY w.week_number ASC, w.id ASC FOR UPDATE
                """,
                Map.of("lab", labId));
        renumberDrafts(labId, remainingWeeks);

        var candidates = new ArrayList<>(resourceKeys);
        candidates.add(workbookKey);
        removeUnused(candidates);
    }

    /** Copied weeks can share a file, so a file goes only when no week points to it any more. */
    private void removeUnused(List<String> keys) {
        // Counted after the commit, because this transaction cannot see a copy that was saved while it ran.
        cleanup.afterCommit(keys.stream().filter(key -> key != null && !key.isBlank()).distinct().toList(),
                key -> jdbc.queryForObject("""
                        SELECT (SELECT COUNT(*) FROM academic_work_resources WHERE storage_key=:key)
                             + (SELECT COUNT(*) FROM academic_work WHERE workbook_key=:key)
                        """, Map.of("key", key), Long.class) == 0);
    }

    /**
     * Closes gaps between draft weeks. A week that was ever published keeps its number, because students,
     * marks and emails refer to it; drafts then stay as they are too, so the order never changes.
     * Uses a collision-free positive temporary offset to safely satisfy uq_academic_week (lab_id, week_number).
     */
    private void renumberDrafts(long labId, List<Map<String, Object>> orderedWeeks) {
        for (int i = 0; i < orderedWeeks.size(); i++) {
            var week = orderedWeeks.get(i);
            if (enabled(week, "fixed") && number(week, "weekNumber") != i + 1) return;
        }
        boolean needsRenumber = false;
        int maxExisting = 0;
        for (int i = 0; i < orderedWeeks.size(); i++) {
            int current = ((Number) orderedWeeks.get(i).get("weekNumber")).intValue();
            if (current > maxExisting) maxExisting = current;
            if (current != i + 1) needsRenumber = true;
        }
        if (!needsRenumber) return;

        int tempOffset = Math.max(maxExisting, orderedWeeks.size()) + 1000;
        for (int i = 0; i < orderedWeeks.size(); i++) {
            long id = ((Number) orderedWeeks.get(i).get("id")).longValue();
            jdbc.update(
                    "UPDATE academic_work SET week_number = :temp WHERE id = :id AND lab_id = :lab",
                    Map.of("temp", tempOffset + i + 1, "id", id, "lab", labId));
        }
        for (int i = 0; i < orderedWeeks.size(); i++) {
            long id = ((Number) orderedWeeks.get(i).get("id")).longValue();
            jdbc.update(
                    "UPDATE academic_work SET week_number = :seq WHERE id = :id AND lab_id = :lab",
                    Map.of("seq", i + 1, "id", id, "lab", labId));
        }
    }

    private List<Map<String, Object>> queryLabWeeks(long labId) {
        return jdbc.queryForList("""
                SELECT w.id,w.lab_id AS labId,w.week_number AS week,w.title,w.instructions,
                       w.require_code AS requireCode,w.require_pdf AS requirePdf,w.allow_late AS allowLate,
                       w.deadline_ms AS deadline,w.published_ms AS published,w.workbook_name AS workbookName,w.version,
                       w.allowed_extensions AS allowedExtensions,w.max_files AS maxFiles,w.max_file_mb AS maxFileMb,
                       COALESCE(rc.materialCount,0) AS materialCount,
                       COALESCE(hc.submissionCount,0) AS submissionCount
                FROM academic_work w
                LEFT JOIN (
                    SELECT r.work_id, COUNT(*) AS materialCount
                    FROM academic_work_resources r JOIN academic_work aw ON aw.id=r.work_id
                    WHERE aw.lab_id=:lab GROUP BY r.work_id
                ) rc ON rc.work_id=w.id
                LEFT JOIN (
                    SELECT h.work_id, COUNT(DISTINCT h.student_id) AS submissionCount
                    FROM academic_handins h JOIN academic_work aw ON aw.id=h.work_id
                    WHERE aw.lab_id=:lab GROUP BY h.work_id
                ) hc ON hc.work_id=w.id
                WHERE w.lab_id=:lab ORDER BY w.week_number
                """, Map.of("lab", labId));
    }

    private void seedDefaultWeeksIfEmpty(long labId) {
        jdbc.update("""
                INSERT IGNORE INTO academic_work(
                    lab_id,week_number,title,instructions,require_code,require_pdf,allow_late,deadline_ms,published_ms
                )
                SELECT l.id,seq.w,'','',TRUE,TRUE,TRUE,NULL,NULL
                FROM academic_labs l
                CROSS JOIN (
                    SELECT 1 AS w UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
                    UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8
                    UNION ALL SELECT 9 UNION ALL SELECT 10 UNION ALL SELECT 11 UNION ALL SELECT 12
                ) seq
                WHERE l.id=:lab AND NOT EXISTS (SELECT 1 FROM academic_work w WHERE w.lab_id=l.id)
                """, Map.of("lab", labId));
    }

    private static String normalizeOptionalTitle(String raw) {
        String clean = raw == null ? "" : raw.strip();
        if (clean.length() > 150) {
            throw new IllegalArgumentException("Week title must be 150 characters or fewer.");
        }
        return clean;
    }

    public long save(User actor, long labId, Long workId, WorkInput input, MultipartFile workbook) throws IOException {
        labAccess(actor, labId, false);
        if (workbook == null || workbook.isEmpty()) {
            return transactions.execute(status -> save(actor, labId, workId, input, null, null));
        }
        checkWorkbook(workbook);
        String name = filename(workbook.getOriginalFilename());
        return withStored(List.of(new Upload(workbook, "workbooks", null)),
                keys -> save(actor, labId, workId, input, keys.getFirst(), name));
    }

    private long save(User actor, long labId, Long workId, WorkInput input, String workbookKey, String workbookName) {
        var lab = labAccess(actor, labId, true);
        var existing = workId == null ? null : one(WORK + "WHERE w.id=:work AND w.lab_id=:lab FOR UPDATE",
                Map.of("work", workId, "lab", labId));
        if (existing != null && !existing.get("version").equals(input.version())) {
            throw new ConflictException("This week changed. Reopen the week before saving.");
        }
        long now = System.currentTimeMillis();
        Long published = existing == null ? null : (Long) existing.get("published");
        boolean publishing = published == null && input.publish();
        Long deadline = input.deadline();
        if (input.week() < 1 || input.week() > MAX_WEEKS_PER_LAB) {
            throw new IllegalArgumentException("Choose a week number from 1 to 12.");
        }
        if (publishing && deadline != null && deadline <= now) {
            throw new IllegalArgumentException("Choose a deadline after the publish time.");
        }
        if (published != null && input.week() != ((Number) existing.get("week")).intValue()) {
            throw new IllegalArgumentException("A published week keeps its week number.");
        }
        String allowed = checkRulesInput(input.rules());
        String instructions = input.instructions() == null ? "" : input.instructions().strip();
        if (instructions.length() > 8000) {
            throw new IllegalArgumentException("Instructions must be 8,000 characters or fewer.");
        }
        var values = new MapSqlParameterSource()
                .addValue("lab", labId).addValue("week", input.week())
                .addValue("title", AcademicScope.required(input.title(), 150))
                .addValue("instructions", instructions)
                .addValue("code", input.requireCode()).addValue("pdf", input.requirePdf())
                .addValue("late", input.allowLate()).addValue("deadline", deadline)
                .addValue("published", publishing ? Long.valueOf(now) : published)
                .addValue("allowed", allowed).addValue("maxFiles", input.maxFiles()).addValue("maxFileMb", input.maxFileMb());
        values.addValue("bookKey", workbookKey).addValue("bookName", workbookName);
        String replacedKey = existing == null || workbookKey == null ? null : jdbc.queryForObject(
                "SELECT workbook_key FROM academic_work WHERE id=:id", Map.of("id", workId), String.class);
        try {
            if (existing == null) {
                workId = insert("""
                        INSERT INTO academic_work(lab_id,week_number,title,instructions,require_code,require_pdf,
                           allow_late,deadline_ms,published_ms,workbook_key,workbook_name,allowed_extensions,max_files,max_file_mb)
                        VALUES (:lab,:week,:title,:instructions,:code,:pdf,:late,:deadline,:published,:bookKey,:bookName,
                           :allowed,:maxFiles,:maxFileMb)
                        """, values);
            } else {
                jdbc.update("""
                        UPDATE academic_work SET week_number=:week,title=:title,instructions=:instructions,require_code=:code,
                          require_pdf=:pdf,allow_late=:late,deadline_ms=:deadline,published_ms=:published,
                          allowed_extensions=:allowed,max_files=:maxFiles,max_file_mb=:maxFileMb,
                          workbook_key=COALESCE(:bookKey,workbook_key),workbook_name=COALESCE(:bookName,workbook_name),
                          version=version+1 WHERE id=:id
                        """, values.addValue("id", workId));
            }
        } catch (DuplicateKeyException e) {
            throw new ConflictException("A work item already exists for this lab and week.");
        }
        if (replacedKey != null) removeUnused(List.of(replacedKey));
        if (publishing) {
            Integer materials = jdbc.queryForObject("""
                    SELECT (SELECT COUNT(*) FROM academic_work_resources WHERE work_id=:work)
                         + (SELECT COUNT(*) FROM academic_work WHERE id=:work AND workbook_key IS NOT NULL)
                    """, Map.of("work", workId), Integer.class);
            if (materials == null || materials == 0) {
                throw new IllegalArgumentException("Upload at least one lab material before publishing.");
            }
            Integer enrolledCount = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM academic_enrollments WHERE section_id=:section",
                    Map.of("section", lab.get("sectionId")), Integer.class);
            if (enrolledCount == null || enrolledCount == 0) {
                throw new IllegalArgumentException("Enroll students in this section before publishing.");
            }
            jdbc.update("""
                    INSERT IGNORE INTO academic_work_audience(work_id,student_id)
                    SELECT :work,student_id FROM academic_enrollments WHERE section_id=:section
                    """, Map.of("work", workId, "section", lab.get("sectionId")));
        }
        return workId;
    }

    /** Refuses rules no submission could satisfy. Returns the allowed extensions as they are stored. */
    private String checkRulesInput(RulesInput input) {
        if (!input.requireCode() && !input.requirePdf()) {
            throw new IllegalArgumentException("Choose at least one required file type.");
        }
        // A mistyped year must not close a week forever or leave it open for centuries.
        if (input.deadline() != null && (input.deadline() < EARLIEST_DEADLINE
                || input.deadline() > System.currentTimeMillis() + FURTHEST_DEADLINE)) {
            throw new IllegalArgumentException("Choose a deadline within the next five years.");
        }
        if (input.maxFileMb() != null && (input.maxFileMb() < 1 || input.maxFileMb() > MAX_HANDIN_MB)) {
            throw new IllegalArgumentException("Choose a file size limit from 1 to " + MAX_HANDIN_MB + " MB.");
        }
        int needed = input.requireCode() && input.requirePdf() ? 2 : 1;
        if (input.maxFiles() != null && (input.maxFiles() < needed || input.maxFiles() > MAX_HANDIN_FILES)) {
            throw new IllegalArgumentException("Choose a file limit from " + needed + " to " + MAX_HANDIN_FILES + ".");
        }
        if (input.allowedExtensions() == null || input.allowedExtensions().isEmpty()) return null;
        var allowed = input.allowedExtensions().stream()
                .map(e -> e == null ? "" : e.strip().toLowerCase(Locale.ROOT))
                .map(e -> e.startsWith(".") ? e : "." + e).distinct().sorted().toList();
        for (String extension : allowed) {
            if (fileFormatRegistry.findByExtension(extension).isEmpty()) {
                throw new IllegalArgumentException("Unsupported submission file type: " + extension);
            }
        }
        if (input.requireCode() && !hasCodeExtension(allowed) || input.requirePdf() && !allowed.contains(".pdf")) {
            throw new IllegalArgumentException("The allowed file types must include every required type.");
        }
        return String.join(",", allowed);
    }

    @Transactional
    public long copy(User actor, long workId, long targetLab) {
        var source = staffWork(actor, workId);
        var original = labAccess(actor, number(source, "labId"), false);
        var target = labAccess(actor, targetLab, true);
        if (!original.get("sessionYear").equals(target.get("sessionYear")) || !original.get("semester").equals(target.get("semester"))) {
            throw new IllegalArgumentException("Choose a lab in the same academic session and semester.");
        }
        var values = new MapSqlParameterSource().addValue("lab", targetLab).addValue("work", workId);
        // Every lab starts with twelve empty weeks, so the copy fills the matching one if nobody has used it.
        var same = jdbc.queryForList("""
                SELECT w.id, (TRIM(w.title)='' AND TRIM(w.instructions)='' AND w.workbook_key IS NULL AND w.published_ms IS NULL
                       AND NOT EXISTS (SELECT 1 FROM academic_work_resources r WHERE r.work_id=w.id)
                       AND NOT EXISTS (SELECT 1 FROM academic_work_audience a WHERE a.work_id=w.id)) AS unused
                FROM academic_work w JOIN academic_work o ON o.id=:work AND o.week_number=w.week_number
                WHERE w.lab_id=:lab FOR UPDATE
                """, values);
        long copy;
        if (same.isEmpty()) {
            copy = insert("""
                    INSERT INTO academic_work(lab_id,week_number,title,instructions,require_code,require_pdf,
                       allow_late,workbook_key,workbook_name,allowed_extensions,max_files,max_file_mb)
                    SELECT :lab,week_number,title,instructions,require_code,require_pdf,allow_late,workbook_key,workbook_name,
                       allowed_extensions,max_files,max_file_mb
                    FROM academic_work WHERE id=:work
                    """, values);
        } else if (enabled(same.getFirst(), "unused")) {
            copy = number(same.getFirst(), "id");
            jdbc.update("""
                    UPDATE academic_work t JOIN academic_work o ON o.id=:work
                    SET t.title=o.title,t.instructions=o.instructions,t.require_code=o.require_code,t.require_pdf=o.require_pdf,
                        t.allow_late=o.allow_late,t.workbook_key=o.workbook_key,t.workbook_name=o.workbook_name,t.version=t.version+1,
                        t.allowed_extensions=o.allowed_extensions,t.max_files=o.max_files,t.max_file_mb=o.max_file_mb
                    WHERE t.id=:copy
                    """, values.addValue("copy", copy));
        } else {
            throw new ConflictException("The target lab already has that week.");
        }
        jdbc.update("""
                INSERT INTO academic_work_resources(work_id,display_name,original_filename,resource_type,storage_key,
                    mime_type,file_size,display_order,created_by)
                SELECT :copy,display_name,original_filename,resource_type,storage_key,mime_type,file_size,display_order,:actor
                FROM academic_work_resources WHERE work_id=:work
                """, values.addValue("copy", copy).addValue("actor", actor.getId()));
        return copy;
    }

    public Map<String, Object> tracker(User actor, long workId) {
        var work = staffWork(actor, workId);
        var rows = jdbc.queryForList(LATEST_WEEK_HANDINS + """
                SELECT r.student_id AS studentId,r.name,CASE WHEN u.id IS NULL THEN 0 ELSE 1 END AS registered,
                  h.id AS handinId,h.revision,h.submitted_ms AS submitted,h.late,h.feedback,h.marks
                FROM academic_work_audience a JOIN academic_work w ON w.id=a.work_id JOIN student_roster r ON r.student_id=a.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                LEFT JOIN latest x ON x.work_id=a.work_id AND x.student_id=a.student_id
                LEFT JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id AND h.revision=x.revision
                WHERE a.work_id=:work AND (h.id IS NOT NULL OR (w.published_ms IS NOT NULL AND
                """ + STILL_ASSIGNED + """
                )) ORDER BY r.student_id
                """, Map.of("work", workId));
        return Map.of("work", work, "students", rows);
    }

    public List<Map<String, Object>> studentLabs(User actor) {
        var labs = jdbc.queryForList("""
                SELECT l.id,c.id AS courseId,c.lab_name AS name,s.branch,s.session_year AS sessionYear,s.semester,s.year_level AS year,
                       s.section_name AS section,r.name AS studentName,r.student_id AS studentId
                FROM student_roster r JOIN academic_enrollments e ON e.student_id=r.student_id
                JOIN academic_sections s ON s.id=e.section_id LEFT JOIN academic_labs l ON l.section_id=s.id
                LEFT JOIN academic_lab_courses c ON c.id=l.course_id
                WHERE r.email=:email
                UNION
                SELECT l.id,c.id AS courseId,c.lab_name,s.branch,s.session_year,s.semester,s.year_level,
                       s.section_name,r.name,r.student_id
                FROM student_roster r JOIN academic_work_audience a ON a.student_id=r.student_id
                JOIN academic_work w ON w.id=a.work_id JOIN academic_labs l ON l.id=w.lab_id
                JOIN academic_sections s ON s.id=l.section_id JOIN academic_lab_courses c ON c.id=l.course_id
                WHERE r.email=:email AND
                """ + STILL_ASSIGNED + """
                ORDER BY sessionYear DESC,semester DESC,name
                """, Map.of("email", actor.getEmail()));

        var facultyByLab = new HashMap<Long, List<String>>();
        if (!labs.isEmpty()) {
            List<Long> labIds = labs.stream()
                    .map(l -> l.get("id"))
                    .filter(Objects::nonNull)
                    .map(id -> ((Number) id).longValue())
                    .distinct()
                    .toList();
            if (!labIds.isEmpty()) {
                var facRows = jdbc.queryForList("""
                        SELECT alf.lab_id AS labId, COALESCE(af.name, u.name) AS facultyName
                        FROM academic_lab_faculty alf
                        JOIN users u ON u.id = alf.faculty_id
                        LEFT JOIN academic_faculty af ON af.user_id = u.id
                        WHERE alf.lab_id IN (:labIds)
                        ORDER BY alf.lab_id, facultyName
                        """, Map.of("labIds", labIds));
                for (var fr : facRows) {
                    long lid = number(fr, "labId");
                    String fname = fr.get("facultyName") == null ? "" : fr.get("facultyName").toString().trim();
                    if (!fname.isEmpty()) {
                        facultyByLab.computeIfAbsent(lid, k -> new ArrayList<>()).add(fname);
                    }
                }
            }
        }

        var counts = jdbc.queryForList("""
                SELECT w.lab_id AS labId,
                       COUNT(DISTINCT w.id) AS assignedWeeks,
                       COUNT(DISTINCT h.work_id) AS completedWeeks
                FROM academic_work_audience a
                JOIN student_roster r ON r.student_id = a.student_id
                JOIN academic_work w ON w.id = a.work_id AND w.published_ms IS NOT NULL
                LEFT JOIN academic_handins h ON h.work_id = w.id AND h.student_id = a.student_id
                WHERE r.email = :email AND
                """ + STILL_ASSIGNED + """
                GROUP BY w.lab_id
                """, Map.of("email", actor.getEmail()));

        var byLab = new HashMap<Long, Map<String, Object>>();
        for (var row : counts) {
            if (row.get("labId") != null) {
                byLab.put(number(row, "labId"), row);
            }
        }
        return labs.stream().<Map<String, Object>>map(lab -> {
            Map<String, Object> copy = new HashMap<>(lab);
            if (lab.get("id") != null) {
                long lid = number(lab, "id");
                var c = byLab.get(lid);
                long assigned = c != null ? number(c, "assignedWeeks") : 0L;
                long completed = c != null ? number(c, "completedWeeks") : 0L;
                copy.put("assignedWeeks", assigned);
                copy.put("completedWeeks", completed);
                copy.put("pendingWeeks", Math.max(0L, assigned - completed));
                List<String> facNames = facultyByLab.getOrDefault(lid, List.of());
                copy.put("faculty", facNames);
                copy.put("facultyLabel", facNames.isEmpty() ? "Unassigned" : String.join(", ", facNames));
            } else {
                copy.put("assignedWeeks", 0L);
                copy.put("completedWeeks", 0L);
                copy.put("pendingWeeks", 0L);
                copy.put("faculty", List.of());
                copy.put("facultyLabel", "Unassigned");
            }
            return copy;
        }).toList();
    }

    public List<Map<String, Object>> studentWorks(User actor, long labId) {
        return jdbc.queryForList("""
                WITH latest AS (
                    SELECT h.work_id,h.student_id,MAX(h.revision) AS revision
                    FROM student_roster r JOIN academic_work w ON w.lab_id=:lab
                    JOIN academic_handins h ON h.work_id=w.id AND h.student_id=r.student_id
                    WHERE r.email=:email GROUP BY h.work_id,h.student_id
                )
                SELECT :now AS serverTime,
                """ + WORK_FIELDS + """
                ,h.submitted_ms AS submitted,h.late AS late
                FROM academic_work w
                JOIN academic_work_audience a ON a.work_id=w.id
                JOIN student_roster r ON r.student_id=a.student_id
                LEFT JOIN latest x ON x.work_id=a.work_id AND x.student_id=a.student_id
                LEFT JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id AND h.revision=x.revision
                WHERE w.lab_id=:lab AND r.email=:email AND w.published_ms IS NOT NULL AND
                """ + STILL_ASSIGNED + """
                ORDER BY w.week_number
                """, Map.of("lab", labId, "email", actor.getEmail(), "now", System.currentTimeMillis()));
    }

    public long submit(User actor, long workId, List<MultipartFile> files) throws IOException {
        // The time of arrival counts, so a slow upload does not turn an on-time submission into a late one.
        long now = System.currentTimeMillis();
        studentWork(actor, workId);
        var sent = validateHandinFiles(files);
        checkRules(one(WORK + "WHERE w.id=:work", Map.of("work", workId)), sent, now);
        var uploads = new ArrayList<Upload>();
        for (int i = 0; i < files.size(); i++) {
            uploads.add(new Upload(files.get(i), "handins", fileFormatRegistry.resolveMimeType(sent.get(i).name())));
        }
        return withStored(uploads, keys -> recordHandin(actor, workId, sent, keys, now));
    }

    private record SentFile(String name, long bytes) {}

    /** Returns whether the submission is late. The deadline itself is still on time. */
    private boolean checkRules(Map<String, Object> work, List<SentFile> files, long now) {
        var names = files.stream().map(SentFile::name).toList();
        boolean late = work.get("deadline") != null && now > number(work, "deadline");
        if (late && !enabled(work, "allowLate")) throw new IllegalArgumentException("The deadline has passed.");
        if ((enabled(work, "requireCode") && !hasCodeExtension(names))
                || (enabled(work, "requirePdf") && !hasExtension(names, ".pdf"))) {
            throw new IllegalArgumentException("Upload all required file types for this week.");
        }
        if (work.get("maxFiles") != null && files.size() > number(work, "maxFiles")) {
            throw new IllegalArgumentException("This week accepts up to " + work.get("maxFiles") + " files.");
        }
        var allowed = work.get("allowedExtensions") instanceof String list ? List.of(list.split(",")) : null;
        for (SentFile file : files) {
            if (allowed != null && !allowed.contains(fileFormatRegistry.extractExtension(file.name()))) {
                throw new IllegalArgumentException(file.name() + " is not an accepted file type. This week accepts "
                        + String.join(", ", allowed) + ".");
            }
            if (work.get("maxFileMb") != null && file.bytes() > number(work, "maxFileMb") * 1024 * 1024) {
                throw new IllegalArgumentException(file.name() + " is larger than " + work.get("maxFileMb") + " MB.");
            }
        }
        return late;
    }

    private long recordHandin(User actor, long workId, List<SentFile> files, List<String> keys, long now) {
        var params = Map.of("work", workId, "email", actor.getEmail());
        var work = one(WORK + "WHERE w.id=:work AND w.published_ms IS NOT NULL FOR SHARE", params);
        String studentId = (String) one("""
                SELECT a.student_id AS studentId FROM academic_work_audience a
                JOIN student_roster r ON r.student_id=a.student_id WHERE a.work_id=:work AND r.email=:email FOR UPDATE
                """, params).get("studentId");
        boolean late = checkRules(work, files, now);
        var values = new MapSqlParameterSource().addValue("work", workId).addValue("student", studentId);
        var last = jdbc.queryForList("""
                SELECT revision FROM academic_handins WHERE work_id=:work AND student_id=:student
                ORDER BY revision DESC LIMIT 1 FOR UPDATE
                """, values);
        int revision = last.isEmpty() ? 1 : ((Number) last.getFirst().get("revision")).intValue() + 1;
        long handin = insert("""
                INSERT INTO academic_handins(work_id,student_id,revision,submitted_ms,late)
                VALUES (:work,:student,:revision,:now,:late)
                """, values.addValue("revision", revision).addValue("now", now).addValue("late", late));
        for (int i = 0; i < keys.size(); i++) {
            jdbc.update("INSERT INTO academic_handin_files(handin_id,storage_key,filename) VALUES (:id,:key,:name)",
                    Map.of("id", handin, "key", keys.get(i), "name", files.get(i).name()));
        }
        audit.done("LAB_WORK_SUBMITTED", "HANDIN", handin, "work " + workId + ", revision " + revision + (late ? ", late" : ""));
        return handin;
    }

    public List<Map<String, Object>> history(User actor, long workId, String studentId) {
        if (actor.getRole() == Role.STUDENT) {
            studentId = (String) studentWork(actor, workId, true).get("studentId");
        } else {
            staffWork(actor, workId);
        }
        var params = Map.of("work", workId, "student", AcademicScope.required(studentId, 32));
        var submissions = jdbc.queryForList("""
                SELECT h.id,h.revision,h.submitted_ms AS submitted,h.late,h.feedback,h.marks,h.review_version AS version,
                       h.reviewed_ms AS reviewed,u.name AS reviewedBy
                FROM academic_handins h LEFT JOIN users u ON u.id=h.reviewed_by
                WHERE h.work_id=:work AND h.student_id=:student ORDER BY h.revision DESC
                """, params);
        var files = jdbc.queryForList("""
                SELECT f.id,f.handin_id AS handinId,f.filename FROM academic_handin_files f
                JOIN academic_handins h ON h.id=f.handin_id WHERE h.work_id=:work AND h.student_id=:student
                ORDER BY f.id
                """, params);
        var byHandin = new HashMap<Object, List<Map<String, Object>>>();
        files.forEach(file -> byHandin.computeIfAbsent(file.get("handinId"), id -> new java.util.ArrayList<>()).add(file));
        submissions.forEach(submission -> submission.put("files", byHandin.getOrDefault(submission.get("id"), List.of())));
        return submissions;
    }

    @Transactional
    public void review(User actor, long handinId, ReviewInput review) {
        var handin = one("SELECT work_id AS workId FROM academic_handins WHERE id=:id", Map.of("id", handinId));
        staffWork(actor, number(handin, "workId"), true);
        String feedback = review.feedback() == null ? "" : review.feedback().strip();
        BigDecimal marks = review.marks();
        if (feedback.length() > 3000 || (marks != null && (marks.scale() > 2 || marks.signum() < 0
                || marks.compareTo(BigDecimal.valueOf(100)) > 0))) {
            throw new IllegalArgumentException("Enter up to 3,000 characters and marks between 0 and 100.");
        }
        var before = one("SELECT feedback,marks,review_version AS version FROM academic_handins WHERE id=:id FOR UPDATE",
                Map.of("id", handinId));
        if (review.version() != null && number(before, "version") != review.version()) {
            throw new ConflictException("Someone else reviewed this submission. Reopen it to see their review before saving.");
        }
        jdbc.update("""
                UPDATE academic_handins SET feedback=:feedback,marks=:marks,reviewed_by=:actor,reviewed_ms=:now,
                    review_version=review_version+1 WHERE id=:id
                """, new MapSqlParameterSource().addValue("id", handinId).addValue("feedback", feedback).addValue("marks", marks)
                .addValue("actor", actor.getId()).addValue("now", System.currentTimeMillis()));
        audit.done("LAB_REVIEW_SAVED", "HANDIN", handinId, "marks from " + before.get("marks") + " to " + marks);
    }

    public Download workbook(User actor, long workId) {
        if (actor.getRole() == Role.STUDENT) studentWork(actor, workId);
        else staffWork(actor, workId);
        var row = one("""
                SELECT workbook_key AS storageKey,workbook_name AS filename FROM academic_work
                WHERE id=:id AND workbook_key IS NOT NULL
                """, Map.of("id", workId));
        return new Download((String) row.get("storageKey"), (String) row.get("filename"));
    }

    public Download file(User actor, long fileId) {
        var row = one("""
                SELECT h.work_id AS workId,h.student_id AS studentId,f.storage_key AS storageKey,f.filename
                FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id WHERE f.id=:id
                """, Map.of("id", fileId));
        if (actor.getRole() == Role.STUDENT) {
            var work = studentWork(actor, number(row, "workId"), true);
            if (!work.get("studentId").equals(row.get("studentId"))) inaccessible();
        } else staffWork(actor, number(row, "workId"));
        return new Download((String) row.get("storageKey"), (String) row.get("filename"));
    }

    public List<Map<String, Object>> listResources(User actor, long workId) {
        if (actor.getRole() == Role.STUDENT) studentWork(actor, workId);
        else staffWork(actor, workId);
        return jdbc.queryForList("""
                SELECT id, work_id AS workId, display_name AS displayName, original_filename AS originalFilename,
                       resource_type AS resourceType, mime_type AS mimeType, file_size AS fileSize,
                       display_order AS displayOrder, created_at AS createdAt
                FROM academic_work_resources
                WHERE work_id = :work
                ORDER BY display_order, id
                """, Map.of("work", workId));
    }

    private record Material(String name, String type, String display, String mimeType, long size) {}

    public List<Map<String, Object>> uploadResources(User actor, long workId, List<MultipartFile> files,
                                                     String resourceType, String displayName) throws IOException {
        return storeResources(actor, workId, files, resourceType, displayName, null);
    }

    /** The old file stays until the new one is stored and recorded. */
    public List<Map<String, Object>> replaceResource(User actor, long resourceId, MultipartFile file) throws IOException {
        var old = one("SELECT work_id AS workId,resource_type AS type FROM academic_work_resources WHERE id=:id", Map.of("id", resourceId));
        return storeResources(actor, number(old, "workId"), List.of(file), (String) old.get("type"), null, resourceId);
    }

    private List<Map<String, Object>> storeResources(User actor, long workId, List<MultipartFile> files, String resourceType,
                                                     String displayName, Long replacing) throws IOException {
        ownWork(actor, workId);
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Choose at least one resource file to upload.");
        }
        String normalizedType = normalizeResourceType(resourceType);
        var materials = new ArrayList<Material>();
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty() || file.getSize() > MAX_RESOURCE_BYTES) {
                throw new IllegalArgumentException("Each resource file must be non-empty and up to 25 MB.");
            }
            String name = filename(file.getOriginalFilename());
            String ext = extension(name);
            String mimeType = RESOURCE_MIME_TYPES.get(ext);
            if (mimeType == null) throw new IllegalArgumentException("Unsupported resource type: " + ext);
            validateResourceBytes(file, ext);
            materials.add(new Material(name,
                    resourceType == null || resourceType.isBlank() ? inferResourceType(name, ext) : normalizedType,
                    files.size() == 1 && displayName != null && !displayName.isBlank() ? AcademicScope.required(displayName, 200) : name,
                    mimeType, file.getSize()));
        }
        withStored(files.stream().map(file -> new Upload(file, "resources", null)).toList(), keys -> {
            staffWork(actor, workId, true);
            Integer order = jdbc.queryForObject("SELECT COALESCE(MAX(display_order),0) FROM academic_work_resources WHERE work_id=:work",
                    Map.of("work", workId), Integer.class);
            if (replacing != null) {
                var old = one("""
                        SELECT storage_key AS storageKey,display_order AS position FROM academic_work_resources
                        WHERE id=:id AND work_id=:work FOR UPDATE
                        """, Map.of("id", replacing, "work", workId));
                jdbc.update("DELETE FROM academic_work_resources WHERE id=:id", Map.of("id", replacing));
                removeUnused(List.of((String) old.get("storageKey")));
                order = (int) number(old, "position") - 1;
            }
            for (int i = 0; i < materials.size(); i++) {
                Material material = materials.get(i);
                try {
                    jdbc.update("""
                            INSERT INTO academic_work_resources(work_id,display_name,original_filename,resource_type,
                                storage_key,mime_type,file_size,display_order,created_by)
                            VALUES (:work,:display,:name,:type,:key,:mime,:size,:order,:actor)
                            """, Map.of("work", workId, "display", material.display(), "name", material.name(),
                            "type", material.type(), "key", keys.get(i), "mime", material.mimeType(), "size", material.size(),
                            "order", order + i + 1, "actor", actor.getId()));
                } catch (DuplicateKeyException e) {
                    throw new ConflictException("A resource named '" + material.name() + "' is already attached to this week.");
                }
            }
            return null;
        });
        return listResources(actor, workId);
    }

    private void ownWork(User actor, long workId) {
        if (actor.getRole() != Role.TEACHER) inaccessible();
        staffWork(actor, workId);
    }

    private record Upload(MultipartFile file, String directory, String contentType) {}

    /**
     * Stores the files without holding a database connection, then runs the short database step.
     * If anything fails, the files stored so far are removed again.
     */
    private <T> T withStored(List<Upload> uploads, Function<List<String>, T> record) throws IOException {
        var keys = new ArrayList<String>();
        boolean saved = false;
        try {
            for (Upload upload : uploads) {
                String key = "academics/" + upload.directory() + "/" + UUID.randomUUID();
                keys.add(key);
                try (var stream = upload.file().getInputStream()) {
                    storage.storeFile(stream, key, upload.contentType() == null ? "application/octet-stream" : upload.contentType(),
                            upload.file().getSize());
                }
            }
            T result = transactions.execute(status -> record.apply(List.copyOf(keys)));
            saved = true;
            return result;
        } finally {
            if (!saved) cleanup.delete(keys);
        }
    }

    public Download downloadResource(User actor, long resourceId) {
        var row = one("""
                SELECT work_id AS workId, storage_key AS storageKey, original_filename AS filename
                FROM academic_work_resources
                WHERE id = :id
                """, Map.of("id", resourceId));
        long workId = number(row, "workId");
        if (actor.getRole() == Role.STUDENT) studentWork(actor, workId);
        else staffWork(actor, workId);
        return new Download((String) row.get("storageKey"), (String) row.get("filename"));
    }

    @Transactional
    public void deleteResource(User actor, long resourceId) {
        var row = one("""
                SELECT work_id AS workId, storage_key AS storageKey
                FROM academic_work_resources
                WHERE id = :id
                """, Map.of("id", resourceId));
        long workId = number(row, "workId");
        staffWork(actor, workId, true);
        String storageKey = (String) row.get("storageKey");
        jdbc.update("DELETE FROM academic_work_resources WHERE id = :id", Map.of("id", resourceId));
        removeUnused(List.of(storageKey));
    }

    public List<Download> resourceZip(User actor, long workId) {
        if (actor.getRole() == Role.STUDENT) {
            studentWork(actor, workId);
        } else {
            staffWork(actor, workId);
        }
        var items = new java.util.ArrayList<Download>();
        var workRow = one("SELECT workbook_key AS workbookKey, workbook_name AS workbookName FROM academic_work WHERE id=:work",
                Map.of("work", workId));
        String wbKey = workRow.get("workbookKey") != null ? workRow.get("workbookKey").toString() : null;
        String wbName = workRow.get("workbookName") != null ? workRow.get("workbookName").toString() : null;
        if (wbKey != null && !wbKey.isBlank() && wbName != null && !wbName.isBlank()) {
            items.add(new Download(wbKey, wbName));
        }
        jdbc.query("""
                SELECT storage_key, original_filename
                FROM academic_work_resources
                WHERE work_id=:work
                ORDER BY display_order ASC, id ASC
                """, Map.of("work", workId), (rs, i) -> new Download(rs.getString(1), rs.getString(2)))
                .forEach(items::add);
        if (items.isEmpty()) {
            throw new ResourceNotFoundException("No lab materials available for this week.");
        }
        return items;
    }

    public List<ZipFile> zip(User actor, long workId) {
        staffWork(actor, workId);
        return jdbc.query(LATEST_WEEK_HANDINS + """
                SELECT h.student_id,f.id,f.storage_key,f.filename
                FROM latest x JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id
                    AND h.revision=x.revision
                JOIN academic_handin_files f ON f.handin_id=h.id
                ORDER BY h.student_id,f.id
                """, Map.of("work", workId), (rs, i) -> new ZipFile(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4)));
    }

    private Map<String, Object> staffWork(User actor, long workId) {
        return staffWork(actor, workId, false);
    }

    private Map<String, Object> staffWork(User actor, long workId, boolean write) {
        if (!write && actor.getRole() == Role.ADMIN) {
            return one(WORK + "WHERE w.id=:work", Map.of("work", workId));
        }
        if (actor.getRole() != Role.TEACHER) inaccessible();
        return one(WORK + """
                JOIN academic_lab_faculty f ON f.lab_id=w.lab_id WHERE w.id=:work AND f.faculty_id=:actor
                """ + (write ? " FOR UPDATE" : ""), Map.of("work", workId, "actor", actor.getId()));
    }

    private Map<String, Object> studentWork(User actor, long workId) {
        return studentWork(actor, workId, false);
    }

    /** With {@code own}, a student can still open what they handed in after the week is unpublished. */
    private Map<String, Object> studentWork(User actor, long workId, boolean own) {
        return one("""
                SELECT a.student_id AS studentId FROM academic_work_audience a
                JOIN student_roster r ON r.student_id=a.student_id JOIN academic_work w ON w.id=a.work_id
                WHERE a.work_id=:work AND r.email=:email AND
                """ + STILL_ASSIGNED + (own ? """
                 AND (w.published_ms IS NOT NULL OR EXISTS (SELECT 1 FROM academic_handins h
                      WHERE h.work_id=a.work_id AND h.student_id=a.student_id))
                """ : " AND w.published_ms IS NOT NULL"), Map.of("work", workId, "email", actor.getEmail()));
    }

    private Map<String, Object> labAccess(User actor, long labId, boolean write) {
        if (write && actor.getRole() != Role.TEACHER) inaccessible();
        if (actor.getRole() == Role.ADMIN) return one(LAB + "WHERE l.id=:id", Map.of("id", labId));
        return one(LAB + """
                JOIN academic_lab_faculty f ON f.lab_id=l.id WHERE l.id=:id AND f.faculty_id=:actor
                """ + (write ? " FOR UPDATE" : ""),
                Map.of("id", labId, "actor", actor.getId()));
    }

    /** Typed % and _ mean those characters, not "anything". */
    static String literal(String search) {
        return search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void inaccessible() {
        throw new ResourceNotFoundException("The requested academic record is unavailable.");
    }

    private Map<String, Object> one(String sql, Map<String, ?> params) {
        return jdbc.queryForList(sql, params).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("The requested academic record is unavailable."));
    }

    private long insert(String sql, MapSqlParameterSource params) {
        var key = new GeneratedKeyHolder();
        jdbc.update(sql, params, key, new String[]{"id"});
        return java.util.Objects.requireNonNull(key.getKey()).longValue();
    }

    private static void checkWorkbook(MultipartFile file) throws IOException {
        if (file.getSize() > 5 * 1024 * 1024 || !filename(file.getOriginalFilename()).toLowerCase(Locale.ROOT).endsWith(".xlsx")) {
            throw new IllegalArgumentException("Attach an .xlsx workbook up to 5 MB.");
        }
        boolean workbook = false;
        int expandedLeft = 28 * 1024 * 1024;
        try (var zip = new ZipInputStream(file.getInputStream())) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                expandedLeft -= zip.readNBytes(expandedLeft + 1).length;
                if (expandedLeft < 0) throw new IllegalArgumentException("The expanded workbook is too large.");
                if (entry.getName().equals("xl/workbook.xml")) workbook = true;
                if (entry.getName().toLowerCase(Locale.ROOT).endsWith("vbaproject.bin")) {
                    throw new IllegalArgumentException("Attach a workbook without macros.");
                }
            }
        }
        if (!workbook) throw new IllegalArgumentException("The attachment is not an Excel workbook.");
    }

    private static String filename(String original) {
        String value = AcademicScope.required(original, 200).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        return value.equals(".") || value.equals("..") ? "file" : value;
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            throw new IllegalArgumentException("Resource filename must include a valid extension.");
        }
        return name.substring(dot).toLowerCase(Locale.ROOT);
    }

    private static String normalizeResourceType(String resourceType) {
        if (resourceType == null || resourceType.isBlank()) {
            return "OTHER";
        }
        String normalized = AcademicScope.code(resourceType, 30);
        if (!RESOURCE_TYPES.contains(normalized)) {
            throw new IllegalArgumentException("Invalid resource type: " + normalized);
        }
        return normalized;
    }

    private static String inferResourceType(String name, String ext) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (".pdf".equals(ext)) return "LAB_MANUAL";
        if ("readme.md".equals(lower) || lower.startsWith("readme")) return "README";
        if (lower.contains("sample") || lower.contains("output")) return "SAMPLE_OUTPUT";
        if (List.of(".c", ".h", ".html", ".css", ".js", ".py").contains(ext)) return "SOURCE_CODE";
        return "OTHER";
    }

    private static void validateResourceBytes(MultipartFile file, String ext) throws IOException {
        byte[] head = file.getInputStream().readNBytes(16);
        if (head.length >= 2 && head[0] == 'M' && head[1] == 'Z') {
            throw new IllegalArgumentException("Executable files are not allowed.");
        }
        if (head.length >= 4 && head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F') {
            throw new IllegalArgumentException("Executable files are not allowed.");
        }
        if (".pdf".equals(ext) && (head.length < 5 || head[0] != '%' || head[1] != 'P' || head[2] != 'D' || head[3] != 'F' || head[4] != '-')) {
            throw new IllegalArgumentException("Uploaded PDF resource must have a valid PDF signature.");
        }
        if (".zip".equals(ext) && (head.length < 2 || head[0] != 'P' || head[1] != 'K')) {
            throw new IllegalArgumentException("Uploaded ZIP resource must be a valid ZIP archive.");
        }
    }

    private List<SentFile> validateHandinFiles(List<MultipartFile> files) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Attach at least one file to submit.");
        }
        if (files.size() > MAX_HANDIN_FILES) {
            throw new IllegalArgumentException("Upload up to " + MAX_HANDIN_FILES + " files per submission.");
        }
        var sent = new ArrayList<SentFile>(files.size());
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) {
                throw new IllegalArgumentException("Each submitted file must be non-empty.");
            }
            String safeName = filename(file.getOriginalFilename());
            fileFormatRegistry.validateFile(file, safeName);
            sent.add(new SentFile(safeName, file.getSize()));
        }
        return sent;
    }

    private boolean hasCodeExtension(List<String> names) {
        return names.stream().anyMatch(fileFormatRegistry::isCodeOrNotebook);
    }

    private static long number(Map<String, Object> row, String key) { return ((Number) row.get(key)).longValue(); }
    private static boolean enabled(Map<String, Object> row, String key) {
        return row.get(key) instanceof Boolean value ? value : number(row, key) != 0;
    }
    private static boolean hasExtension(List<String> names, String extension) {
        return names.stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).endsWith(extension));
    }
}
