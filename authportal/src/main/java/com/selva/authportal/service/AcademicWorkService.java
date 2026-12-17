package com.selva.authportal.service;

import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.UserAlreadyExistsException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipInputStream;

@Service
@RequiredArgsConstructor
@Slf4j
public class AcademicWorkService {
    private static final String LAB = """
            SELECT l.id,c.lab_name AS name,s.id AS sectionId,s.branch,s.session_year AS sessionYear,
                   s.semester,s.year_level AS year,s.section_name AS section
            FROM academic_labs l JOIN academic_sections s ON s.id=l.section_id
            JOIN academic_lab_courses c ON c.id=l.course_id
            """;
    private static final String WORK_FIELDS = """
            w.id,w.lab_id AS labId,w.week_number AS week,w.title,w.instructions,
              w.require_code AS requireCode,w.require_pdf AS requirePdf,w.allow_late AS allowLate,
              w.deadline_ms AS deadline,w.published_ms AS published,w.workbook_name AS workbookName,w.version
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

    private static final long MAX_RESOURCE_BYTES = 25L * 1024 * 1024;
    private static final Map<String, String> RESOURCE_MIME_TYPES = Map.ofEntries(
            Map.entry(".pdf", "application/pdf"),
            Map.entry(".c", "text/x-c"),
            Map.entry(".h", "text/x-c-header"),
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
    private static final long MAX_HANDIN_BYTES = 20L * 1024 * 1024;
    private static final int MAX_HANDIN_FILES = 20;

    public record WorkInput(int week, String title, String instructions, boolean requireCode, boolean requirePdf,
                            boolean allowLate, Long deadline, Integer version, boolean publish) {}
    public record ReviewInput(String feedback, BigDecimal marks) {}
    public record Download(String key, String filename) {}
    public record ZipFile(String studentId, long fileId, String key, String filename) {}

    public List<Map<String, Object>> facultyLabs(User actor) {
        return jdbc.queryForList(LAB + """
                JOIN academic_lab_faculty f ON f.lab_id=l.id
                WHERE f.faculty_id=:actor ORDER BY s.session_year DESC,s.semester DESC,c.lab_name,s.year_level,s.section_name
                """,
                Map.of("actor", actor.getId()));
    }

    public Map<String, Object> lab(User actor, long labId) {
        return Map.of("lab", labAccess(actor, labId, false), "weeks",
                jdbc.queryForList(WORK + "WHERE w.lab_id=:lab ORDER BY w.week_number", Map.of("lab", labId)));
    }

    @Transactional(rollbackFor = IOException.class)
    public long save(User actor, long labId, Long workId, WorkInput input, MultipartFile workbook) throws IOException {
        var lab = labAccess(actor, labId, true);
        var existing = workId == null ? null : one(WORK + "WHERE w.id=:work AND w.lab_id=:lab FOR UPDATE",
                Map.of("work", workId, "lab", labId));
        if (existing != null && !existing.get("version").equals(input.version())) {
            throw new UserAlreadyExistsException("This week changed. Reopen the week before saving.");
        }
        long now = System.currentTimeMillis();
        Long published = existing == null ? null : (Long) existing.get("published");
        boolean publishing = published == null && input.publish();
        Long deadline = input.deadline();
        if (publishing && deadline == null) {
            deadline = Instant.ofEpochMilli(now).atZone(AcademicScope.ZONE).plusDays(7).toInstant().toEpochMilli();
        }
        if (input.week() < 1 || input.week() > 26 || (!input.requireCode() && !input.requirePdf())) {
            throw new IllegalArgumentException("Choose a week from 1 to 26 and at least one required file type.");
        }
        if (publishing && deadline <= now) throw new IllegalArgumentException("Choose a deadline after the publish time.");
        if (published != null && (deadline == null || input.week() != ((Number) existing.get("week")).intValue())) {
            throw new IllegalArgumentException("A published week requires a deadline and keeps its week number.");
        }
        var values = new MapSqlParameterSource()
                .addValue("lab", labId).addValue("week", input.week())
                .addValue("title", AcademicScope.required(input.title(), 150))
                .addValue("instructions", AcademicScope.required(input.instructions(), 8000))
                .addValue("code", input.requireCode()).addValue("pdf", input.requirePdf())
                .addValue("late", input.allowLate()).addValue("deadline", deadline)
                .addValue("published", publishing ? Long.valueOf(now) : published);
        if (workbook != null && !workbook.isEmpty()) {
            checkWorkbook(workbook);
            values.addValue("bookKey", store(workbook, "workbooks"))
                    .addValue("bookName", filename(workbook.getOriginalFilename()));
        } else {
            values.addValue("bookKey", null).addValue("bookName", null);
        }
        try {
            if (existing == null) {
                workId = insert("""
                        INSERT INTO academic_work(lab_id,week_number,title,instructions,require_code,require_pdf,
                           allow_late,deadline_ms,published_ms,workbook_key,workbook_name)
                        VALUES (:lab,:week,:title,:instructions,:code,:pdf,:late,:deadline,:published,:bookKey,:bookName)
                        """, values);
            } else {
                jdbc.update("""
                        UPDATE academic_work SET week_number=:week,title=:title,instructions=:instructions,require_code=:code,
                          require_pdf=:pdf,allow_late=:late,deadline_ms=:deadline,published_ms=:published,
                          workbook_key=COALESCE(:bookKey,workbook_key),workbook_name=COALESCE(:bookName,workbook_name),
                          version=version+1 WHERE id=:id
                        """, values.addValue("id", workId));
            }
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("A work item already exists for this lab and week.");
        }
        if (publishing && jdbc.update("""
                INSERT INTO academic_work_audience(work_id,student_id)
                SELECT :work,student_id FROM academic_enrollments WHERE section_id=:section
                """, Map.of("work", workId, "section", lab.get("sectionId"))) == 0) {
            throw new IllegalArgumentException("Enroll students in this section before publishing.");
        }
        return workId;
    }

    @Transactional
    public long copy(User actor, long workId, long targetLab) {
        var source = staffWork(actor, workId);
        var original = labAccess(actor, number(source, "labId"), false);
        var target = labAccess(actor, targetLab, true);
        if (!original.get("sessionYear").equals(target.get("sessionYear")) || !original.get("semester").equals(target.get("semester"))) {
            throw new IllegalArgumentException("Choose a lab in the same academic session and semester.");
        }
        try {
            return insert("""
                    INSERT INTO academic_work(lab_id,week_number,title,instructions,require_code,require_pdf,
                       allow_late,workbook_key,workbook_name)
                    SELECT :lab,week_number,title,instructions,require_code,require_pdf,allow_late,workbook_key,workbook_name
                    FROM academic_work WHERE id=:work
                    """, new MapSqlParameterSource().addValue("lab", targetLab).addValue("work", workId));
        } catch (DuplicateKeyException e) {
            throw new UserAlreadyExistsException("The target lab already has that week.");
        }
    }

    public Map<String, Object> tracker(User actor, long workId) {
        var work = staffWork(actor, workId);
        if (work.get("published") == null) return Map.of("work", work, "students", List.of());
        var rows = jdbc.queryForList(LATEST_WEEK_HANDINS + """
                SELECT r.student_id AS studentId,r.name,CASE WHEN u.id IS NULL THEN 0 ELSE 1 END AS registered,
                  h.id AS handinId,h.revision,h.submitted_ms AS submitted,h.late,h.feedback,h.marks
                FROM academic_work_audience a JOIN student_roster r ON r.student_id=a.student_id
                LEFT JOIN users u ON u.email=CONVERT(r.email USING utf8mb4) COLLATE utf8mb4_unicode_ci AND u.role='STUDENT'
                LEFT JOIN latest x ON x.work_id=a.work_id AND x.student_id=a.student_id
                LEFT JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id AND h.revision=x.revision
                WHERE a.work_id=:work ORDER BY r.student_id
                """, Map.of("work", workId));
        return Map.of("work", work, "students", rows);
    }

    public List<Map<String, Object>> studentLabs(User actor) {
        return jdbc.queryForList("""
                SELECT l.id,c.lab_name AS name,s.branch,s.session_year AS sessionYear,s.semester,s.year_level AS year,
                       s.section_name AS section,r.name AS studentName,r.student_id AS studentId
                FROM student_roster r JOIN academic_enrollments e ON e.student_id=r.student_id
                JOIN academic_sections s ON s.id=e.section_id LEFT JOIN academic_labs l ON l.section_id=s.id
                LEFT JOIN academic_lab_courses c ON c.id=l.course_id
                WHERE r.email=:email
                UNION
                SELECT l.id,c.lab_name,s.branch,s.session_year,s.semester,s.year_level,
                       s.section_name,r.name,r.student_id
                FROM student_roster r JOIN academic_work_audience a ON a.student_id=r.student_id
                JOIN academic_work w ON w.id=a.work_id JOIN academic_labs l ON l.id=w.lab_id
                JOIN academic_sections s ON s.id=l.section_id JOIN academic_lab_courses c ON c.id=l.course_id
                WHERE r.email=:email
                ORDER BY sessionYear DESC,semester DESC,name
                """, Map.of("email", actor.getEmail()));
    }

    public List<Map<String, Object>> studentWorks(User actor, long labId) {
        return jdbc.queryForList("""
                WITH latest AS (
                    SELECT h.work_id,h.student_id,MAX(h.revision) AS revision
                    FROM student_roster r JOIN academic_work w ON w.lab_id=:lab
                    JOIN academic_handins h ON h.work_id=w.id AND h.student_id=r.student_id
                    WHERE r.email=:email GROUP BY h.work_id,h.student_id
                )
                SELECT
                """ + WORK_FIELDS + """
                ,h.submitted_ms AS submitted,h.late AS late
                FROM academic_work w
                JOIN academic_work_audience a ON a.work_id=w.id
                JOIN student_roster r ON r.student_id=a.student_id
                LEFT JOIN latest x ON x.work_id=a.work_id AND x.student_id=a.student_id
                LEFT JOIN academic_handins h ON h.work_id=x.work_id AND h.student_id=x.student_id AND h.revision=x.revision
                WHERE w.lab_id=:lab AND r.email=:email AND w.published_ms IS NOT NULL ORDER BY w.week_number
                """, Map.of("lab", labId, "email", actor.getEmail()));
    }

    @Transactional(rollbackFor = IOException.class)
    public long submit(User actor, long workId, List<MultipartFile> files) throws IOException {
        studentWork(actor, workId);
        validateHandinFiles(files);
        var names = files.stream().map(file -> filename(file.getOriginalFilename())).toList();
        var keys = new java.util.ArrayList<String>();
        for (MultipartFile file : files) keys.add(store(file, "handins"));
        var params = Map.of("work", workId, "email", actor.getEmail());
        var work = one(WORK + "WHERE w.id=:work AND w.published_ms IS NOT NULL FOR SHARE", params);
        String studentId = (String) one("""
                SELECT a.student_id AS studentId FROM academic_work_audience a
                JOIN student_roster r ON r.student_id=a.student_id WHERE a.work_id=:work AND r.email=:email FOR UPDATE
                """, params).get("studentId");
        long now = System.currentTimeMillis();
        boolean late = now > number(work, "deadline");
        if (late && !enabled(work, "allowLate")) throw new IllegalArgumentException("The deadline has passed.");
        if ((enabled(work, "requireCode") && !hasCodeExtension(names))
                || (enabled(work, "requirePdf") && !hasExtension(names, ".pdf"))) {
            throw new IllegalArgumentException("Upload all required file types for this week.");
        }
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
                    Map.of("id", handin, "key", keys.get(i), "name", names.get(i)));
        }
        return handin;
    }

    public List<Map<String, Object>> history(User actor, long workId, String studentId) {
        if (actor.getRole() == Role.STUDENT) {
            studentId = (String) studentWork(actor, workId).get("studentId");
        } else {
            staffWork(actor, workId);
        }
        var params = Map.of("work", workId, "student", AcademicScope.required(studentId, 32));
        var submissions = jdbc.queryForList("""
                SELECT id,revision,submitted_ms AS submitted,late,feedback,marks FROM academic_handins
                WHERE work_id=:work AND student_id=:student ORDER BY revision DESC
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
        jdbc.update("UPDATE academic_handins SET feedback=:feedback,marks=:marks WHERE id=:id",
                new MapSqlParameterSource().addValue("id", handinId).addValue("feedback", feedback).addValue("marks", marks));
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
            var work = studentWork(actor, number(row, "workId"));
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

    @Transactional(rollbackFor = IOException.class)
    public List<Map<String, Object>> uploadResources(
            User actor,
            long workId,
            List<MultipartFile> files,
            String resourceType,
            String displayName
    ) throws IOException {
        staffWork(actor, workId, true);
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Choose at least one resource file to upload.");
        }
        String normalizedType = normalizeResourceType(resourceType);
        Integer maxOrder = jdbc.queryForObject(
                "SELECT COALESCE(MAX(display_order), 0) FROM academic_work_resources WHERE work_id = :work",
                Map.of("work", workId), Integer.class);
        int order = maxOrder != null ? maxOrder : 0;

        for (MultipartFile file : files) {
            if (file == null || file.isEmpty() || file.getSize() > MAX_RESOURCE_BYTES) {
                throw new IllegalArgumentException("Each resource file must be non-empty and up to 25 MB.");
            }
            String safeName = filename(file.getOriginalFilename());
            String ext = extension(safeName);
            String mimeType = RESOURCE_MIME_TYPES.get(ext);
            if (mimeType == null) {
                throw new IllegalArgumentException("Unsupported resource type: " + ext);
            }
            validateResourceBytes(file, ext);
            String effectiveType = (resourceType == null || resourceType.isBlank())
                    ? inferResourceType(safeName, ext)
                    : normalizedType;
            String effectiveDisplay = (files.size() == 1 && displayName != null && !displayName.isBlank())
                    ? AcademicScope.required(displayName, 200)
                    : safeName;
            String storageKey = store(file, "resources");
            order++;
            try {
                jdbc.update("""
                        INSERT INTO academic_work_resources(
                            work_id, display_name, original_filename, resource_type,
                            storage_key, mime_type, file_size, display_order, created_by
                        ) VALUES (
                            :work, :displayName, :originalFilename, :resourceType,
                            :storageKey, :mimeType, :fileSize, :displayOrder, :createdBy
                        )
                        """, Map.of(
                        "work", workId,
                        "displayName", effectiveDisplay,
                        "originalFilename", safeName,
                        "resourceType", effectiveType,
                        "storageKey", storageKey,
                        "mimeType", mimeType,
                        "fileSize", file.getSize(),
                        "displayOrder", order,
                        "createdBy", actor.getId()
                ));
            } catch (DuplicateKeyException e) {
                throw new UserAlreadyExistsException("A resource named '" + safeName + "' is already attached to this week.");
            }
        }
        return listResources(actor, workId);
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
    public void deleteResource(User actor, long resourceId) throws IOException {
        var row = one("""
                SELECT work_id AS workId, storage_key AS storageKey
                FROM academic_work_resources
                WHERE id = :id
                """, Map.of("id", resourceId));
        long workId = number(row, "workId");
        staffWork(actor, workId, true);
        String storageKey = (String) row.get("storageKey");
        jdbc.update("DELETE FROM academic_work_resources WHERE id = :id", Map.of("id", resourceId));
        Integer remaining = jdbc.queryForObject(
                "SELECT COUNT(*) FROM academic_work_resources WHERE storage_key = :key",
                Map.of("key", storageKey), Integer.class);
        if (remaining != null && remaining == 0) {
            storage.deleteFile(storageKey);
        }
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
        return one("""
                SELECT a.student_id AS studentId FROM academic_work_audience a
                JOIN student_roster r ON r.student_id=a.student_id JOIN academic_work w ON w.id=a.work_id
                WHERE a.work_id=:work AND r.email=:email AND w.published_ms IS NOT NULL
                """, Map.of("work", workId, "email", actor.getEmail()));
    }

    private Map<String, Object> labAccess(User actor, long labId, boolean write) {
        if (write && actor.getRole() != Role.TEACHER) inaccessible();
        if (actor.getRole() == Role.ADMIN) return one(LAB + "WHERE l.id=:id", Map.of("id", labId));
        return one(LAB + """
                JOIN academic_lab_faculty f ON f.lab_id=l.id WHERE l.id=:id AND f.faculty_id=:actor
                """ + (write ? " FOR UPDATE" : ""),
                Map.of("id", labId, "actor", actor.getId()));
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

    private String store(MultipartFile file, String directory) throws IOException {
        String key = "academics/" + directory + "/" + UUID.randomUUID();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try { storage.deleteFile(key); }
                    catch (IOException | RuntimeException e) { log.warn("Unable to remove uncommitted academic upload {}", key, e); }
                }
            }
        });
        try (var stream = file.getInputStream()) {
            return storage.storeFile(stream, key, "application/octet-stream", file.getSize());
        }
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

    private static void validateHandinFiles(List<MultipartFile> files) throws IOException {
        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException("Attach at least one file to submit.");
        }
        if (files.size() > MAX_HANDIN_FILES) {
            throw new IllegalArgumentException("Upload up to " + MAX_HANDIN_FILES + " files per submission.");
        }
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty() || file.getSize() > MAX_HANDIN_BYTES) {
                throw new IllegalArgumentException("Each submitted file must be non-empty and up to 20 MB.");
            }
            String ext = extension(filename(file.getOriginalFilename()));
            if (!".pdf".equals(ext) && !CODE_HANDIN_EXTENSIONS.contains(ext)) {
                throw new IllegalArgumentException("Unsupported submission file type: " + ext);
            }
            validateResourceBytes(file, ext);
        }
    }

    private static boolean hasCodeExtension(List<String> names) {
        return names.stream().anyMatch(name -> {
            String lower = name.toLowerCase(Locale.ROOT);
            return CODE_HANDIN_EXTENSIONS.stream().anyMatch(lower::endsWith);
        });
    }

    private static long number(Map<String, Object> row, String key) { return ((Number) row.get(key)).longValue(); }
    private static boolean enabled(Map<String, Object> row, String key) {
        return row.get(key) instanceof Boolean value ? value : number(row, key) != 0;
    }
    private static boolean hasExtension(List<String> names, String extension) {
        return names.stream().anyMatch(name -> name.toLowerCase(Locale.ROOT).endsWith(extension));
    }
}
