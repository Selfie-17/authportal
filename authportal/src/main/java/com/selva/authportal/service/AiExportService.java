package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Filtered, versioned (schema_version "2.0") AI evaluation export service.
 * Currently restricted to ADMIN role; designed to extend cleanly to TEACHER later.
 *
 * Streams file bytes directly from StorageService with bounded memory and computes
 * exact SHA-256 digests while streaming. Snapshots are captured in read-only queries
 * before streaming begins so no database transaction stays open during download.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiExportService {

    public static final String SCHEMA_VERSION = "2.0";
    private static final FileFormatRegistry FORMAT_REGISTRY = new FileFormatRegistry();

    private static final Pattern COURSE_CODE_PATTERN = Pattern.compile("\\(([A-Za-z0-9\\-]+)\\)\\s*$");
    private static final Pattern CODE_EXT = Pattern.compile("\\.(c|h|cpp|cc|cxx|hpp|java|py|js|mjs|ts|tsx|jsx|html|htm|css|sql|sh|ipynb|zip|txt|json|xml|md)$", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneOffset.UTC);

    private final NamedParameterJdbcTemplate jdbc;
    private final StorageService storage;
    private final ObjectMapper objectMapper;

    public static class StaleExportException extends RuntimeException {
        public StaleExportException(String message) { super(message); }
    }

    public record FilterRequest(
            List<Integer> sessionYears,
            List<Integer> semesters,
            List<String> branches,
            List<String> years,
            List<Long> courseIds,
            List<Long> sectionIds,
            List<Long> workIds,
            String studentSearch,
            List<String> submissionFilters
    ) {
        public FilterRequest {
            sessionYears = cleanInts(sessionYears);
            semesters = cleanInts(semesters);
            branches = cleanStrings(branches);
            years = cleanStrings(years);
            courseIds = cleanLongs(courseIds);
            sectionIds = cleanLongs(sectionIds);
            workIds = cleanLongs(workIds);
            studentSearch = studentSearch == null ? "" : studentSearch.trim();
            submissionFilters = cleanStrings(submissionFilters).stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        }
    }

    public record PreviewRequest(FilterRequest filters, List<Long> selectedWorkIds) {}

    public record DownloadRequest(FilterRequest filters, List<Long> selectedWorkIds, String expectedSnapshotHash) {}

    public record ExportDescriptor(String filename, ExportSnapshot snapshot) {}

    public record ExportSnapshot(
            String exportId,
            Instant exportedAt,
            String snapshotHash,
            FilterRequest filters,
            List<WorkRow> works,
            Map<Long, List<MaterialRow>> materialsByWork,
            Map<Long, List<StudentExportItem>> studentsByWork
    ) {}

    record WorkRow(
            long workId, int workVersion, int weekNumber, String weekTitle, String instructions,
            boolean requireCode, boolean requirePdf, boolean allowLate, Long deadlineMs, Long publishedMs,
            String workbookKey, String workbookName,
            long labId, long courseId, String courseName, String courseCode,
            long sectionId, String sectionName, String branch, String yearLevel,
            int sessionYear, int semester, String evaluatorProfile
    ) {
        String academicSession() { return sessionYear + "-" + String.format("%02d", (sessionYear + 1) % 100); }
        String courseSlug() { return courseCode != null ? safeSlug(courseCode, 24) : "Course-" + courseId; }
        String branchSlug() { return safeSlug(branch.replace("&", "-"), 20); }
        String sectionSlug() { return safeSlug(sectionName, 20); }
        String batchDir() {
            return String.format("batches/%s/Sem-%d/%s/%s/%s/Sec-%s/Week-%02d__W%d",
                    academicSession(), semester, branchSlug(), safeSlug(yearLevel, 10),
                    courseSlug(), sectionSlug(), weekNumber, workId);
        }
    }

    record MaterialRow(
            Long resourceId, String role, String originalFilename, String storageKey,
            String mimeType, long fileSize, int displayOrder, boolean legacyWorkbook
    ) {}

    record FileRow(long fileId, String storageKey, String originalFilename) {}

    record StudentExportItem(
            String studentId, Long handinId, Integer revision, Long submittedMs, boolean late,
            String submissionStatus, boolean missingRequiredPdf, boolean missingRequiredCode,
            List<FileRow> codeFiles, List<FileRow> reportFiles, List<String> warnings
    ) {}

    private void assertAdmin(User actor) {
        if (actor == null || actor.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("AI Evaluation Export is currently restricted to ADMIN users.");
        }
    }

    public Map<String, Object> options(User actor, FilterRequest rawFilters) {
        assertAdmin(actor);
        FilterRequest f = rawFilters != null ? rawFilters : new FilterRequest(null, null, null, null, null, null, null, null, null);
        List<WorkRow> allWorks = loadAllAuthorizedWorks(actor);

        List<Integer> sessionYears = allWorks.stream().map(WorkRow::sessionYear).distinct().sorted(Comparator.reverseOrder()).toList();
        List<WorkRow> afterSession = apply(allWorks, f.sessionYears(), WorkRow::sessionYear);
        List<Integer> semesters = afterSession.stream().map(WorkRow::semester).distinct().sorted().toList();
        List<WorkRow> afterSem = apply(afterSession, f.semesters(), WorkRow::semester);
        List<String> branches = afterSem.stream().map(WorkRow::branch).distinct().sorted().toList();
        List<WorkRow> afterBranch = apply(afterSem, f.branches(), WorkRow::branch);
        List<String> years = afterBranch.stream().map(WorkRow::yearLevel).distinct().sorted().toList();
        List<WorkRow> afterYear = apply(afterBranch, f.years(), WorkRow::yearLevel);

        List<Map<String, Object>> courses = afterYear.stream()
                .collect(Collectors.toMap(WorkRow::courseId, w -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", w.courseId());
                    m.put("name", w.courseName());
                    m.put("code", w.courseCode());
                    m.put("branch", w.branch());
                    m.put("sessionYear", w.sessionYear());
                    m.put("semester", w.semester());
                    return m;
                }, (a, b) -> a, LinkedHashMap::new))
                .values().stream()
                .sorted(Comparator.comparing(m -> String.valueOf(m.get("name"))))
                .toList();

        List<WorkRow> afterCourse = apply(afterYear, f.courseIds(), WorkRow::courseId);
        List<Map<String, Object>> sections = afterCourse.stream()
                .collect(Collectors.toMap(WorkRow::sectionId, w -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", w.sectionId());
                    m.put("name", w.sectionName());
                    m.put("branch", w.branch());
                    m.put("yearLevel", w.yearLevel());
                    m.put("sessionYear", w.sessionYear());
                    m.put("semester", w.semester());
                    return m;
                }, (a, b) -> a, LinkedHashMap::new))
                .values().stream()
                .sorted(Comparator.comparing((Map<String, Object> m) -> String.valueOf(m.get("branch")))
                        .thenComparing(m -> String.valueOf(m.get("yearLevel")))
                        .thenComparing(m -> String.valueOf(m.get("name"))))
                .toList();

        List<WorkRow> afterSection = apply(afterCourse, f.sectionIds(), WorkRow::sectionId);
        List<Map<String, Object>> works = afterSection.stream()
                .sorted(Comparator.comparing(WorkRow::sessionYear).reversed()
                        .thenComparing(WorkRow::semester)
                        .thenComparing(WorkRow::branch)
                        .thenComparing(WorkRow::yearLevel)
                        .thenComparing(WorkRow::courseName)
                        .thenComparing(WorkRow::sectionName)
                        .thenComparingInt(WorkRow::weekNumber))
                .map(w -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("workId", w.workId());
                    m.put("labId", w.labId());
                    m.put("courseId", w.courseId());
                    m.put("courseName", w.courseName());
                    m.put("courseCode", w.courseCode());
                    m.put("sectionId", w.sectionId());
                    m.put("sectionName", w.sectionName());
                    m.put("branch", w.branch());
                    m.put("yearLevel", w.yearLevel());
                    m.put("sessionYear", w.sessionYear());
                    m.put("academicSession", w.academicSession());
                    m.put("semester", w.semester());
                    m.put("weekNumber", w.weekNumber());
                    m.put("weekTitle", w.weekTitle());
                    return m;
                }).toList();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentSessionYear", AcademicScope.currentSessionYear());
        out.put("currentSemester", AcademicScope.currentSemester());
        out.put("sessionYears", sessionYears);
        out.put("semesters", semesters);
        out.put("branches", branches);
        out.put("years", years);
        out.put("courses", courses);
        out.put("sections", sections);
        out.put("works", works);
        return out;
    }

    public Map<String, Object> preview(User actor, PreviewRequest req) {
        assertAdmin(actor);
        FilterRequest filters = req != null && req.filters() != null
                ? req.filters()
                : new FilterRequest(null, null, null, null, null, null, null, null, null);
        List<Long> explicitWorkIds = req != null && req.selectedWorkIds() != null ? cleanLongs(req.selectedWorkIds()) : List.of();
        ExportSnapshot snap = captureSnapshot(actor, filters, explicitWorkIds);

        List<Map<String, Object>> rows = new ArrayList<>();
        Set<String> distinctStudents = new HashSet<>();
        long totalAssignments = 0;
        long totalSubmitted = 0;
        long totalMissing = 0;
        long totalIncomplete = 0;
        long totalLate = 0;
        long totalFiles = 0;
        long totalEstimatedBytes = 0;

        for (WorkRow w : snap.works()) {
            List<StudentExportItem> items = snap.studentsByWork().getOrDefault(w.workId(), List.of());
            List<MaterialRow> mats = snap.materialsByWork().getOrDefault(w.workId(), List.of());
            long submitted = 0, missing = 0, missingPdf = 0, missingCode = 0, late = 0, files = 0;
            for (StudentExportItem it : items) {
                distinctStudents.add(it.studentId());
                if ("not_submitted".equals(it.submissionStatus())) {
                    missing++;
                } else {
                    submitted++;
                    if (it.missingRequiredPdf()) missingPdf++;
                    if (it.missingRequiredCode()) missingCode++;
                    if (it.late()) late++;
                    files += it.codeFiles().size() + it.reportFiles().size();
                }
            }
            long matBytes = mats.stream().mapToLong(MaterialRow::fileSize).sum();
            boolean manualAvailable = mats.stream().anyMatch(m -> "LAB_MANUAL".equalsIgnoreCase(m.role()) || m.legacyWorkbook());
            List<String> warnings = new ArrayList<>();
            if (!manualAvailable) warnings.add("No designated lab manual attached.");
            if (items.isEmpty()) warnings.add("No students match the current audience/student filters.");
            warnings.add("Lab profile mapping is not configured (lab_profile=null).");

            totalAssignments += items.size();
            totalSubmitted += submitted;
            totalMissing += missing;
            totalIncomplete += (missingPdf + missingCode);
            totalLate += late;
            totalFiles += files + mats.size();
            totalEstimatedBytes += matBytes;

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("workId", w.workId());
            r.put("labId", w.labId());
            r.put("courseId", w.courseId());
            r.put("courseName", w.courseName());
            r.put("courseCode", w.courseCode());
            r.put("sectionId", w.sectionId());
            r.put("sectionName", w.sectionName());
            r.put("branch", w.branch());
            r.put("yearLevel", w.yearLevel());
            r.put("sessionYear", w.sessionYear());
            r.put("academicSession", w.academicSession());
            r.put("semester", w.semester());
            r.put("weekNumber", w.weekNumber());
            r.put("weekTitle", w.weekTitle());
            r.put("manualAvailable", manualAvailable);
            r.put("materialCount", mats.size());
            r.put("audienceCount", items.size());
            r.put("submittedCount", submitted);
            r.put("missingCount", missing);
            r.put("missingPdfCount", missingPdf);
            r.put("missingCodeCount", missingCode);
            r.put("lateCount", late);
            r.put("fileCount", files + mats.size());
            r.put("estimatedMaterialBytes", matBytes);
            r.put("warnings", warnings);
            rows.add(r);
        }

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("batchCount", snap.works().size());
        totals.put("distinctStudents", distinctStudents.size());
        totals.put("studentAssignments", totalAssignments);
        totals.put("submittedCount", totalSubmitted);
        totals.put("missingCount", totalMissing);
        totals.put("incompleteCount", totalIncomplete);
        totals.put("lateCount", totalLate);
        totals.put("fileCount", totalFiles);
        totals.put("estimatedMaterialBytes", totalEstimatedBytes);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("schemaVersion", SCHEMA_VERSION);
        out.put("snapshotHash", snap.snapshotHash());
        out.put("generatedAt", snap.exportedAt().toString());
        out.put("rows", rows);
        out.put("totals", totals);
        return out;
    }

    public ExportDescriptor prepareDownload(User actor, DownloadRequest req) {
        assertAdmin(actor);
        if (req == null || req.selectedWorkIds() == null || cleanLongs(req.selectedWorkIds()).isEmpty()) {
            throw new IllegalArgumentException("Select at least one assignment before downloading.");
        }
        FilterRequest filters = req.filters() != null
                ? req.filters()
                : new FilterRequest(null, null, null, null, null, null, null, null, null);
        List<Long> selected = cleanLongs(req.selectedWorkIds());
        ExportSnapshot snap = captureSnapshot(actor, filters, selected);

        if (snap.works().isEmpty()) {
            throw new IllegalArgumentException("No authorized assignments match the selected export.");
        }
        if (req.expectedSnapshotHash() != null && !req.expectedSnapshotHash().isBlank()
                && !req.expectedSnapshotHash().equals(snap.snapshotHash())) {
            throw new StaleExportException("Submissions or assignment versions changed since preview. Please refresh preview and try again.");
        }

        String filename;
        if (snap.works().size() == 1) {
            WorkRow w = snap.works().get(0);
            filename = String.format("RGUKT_%s_Sem%d_%s_%s_%s_Sec%s_W%02d_WID%d.zip",
                    w.academicSession(), w.semester(), w.branchSlug(), safeSlug(w.yearLevel(), 10),
                    w.courseSlug(), w.sectionSlug(), w.weekNumber(), w.workId());
        } else {
            filename = String.format("RGUKT_LabExport_%s_%dbatches.zip",
                    FILE_TS.format(snap.exportedAt()), snap.works().size());
        }
        return new ExportDescriptor(filename, snap);
    }

    public void streamZip(ExportSnapshot snap, OutputStream out) throws IOException {
        Set<String> globalEntries = new HashSet<>();
        List<Map<String, Object>> manifestBatches = new ArrayList<>();
        Set<String> distinctStudents = new HashSet<>();
        long totalSubmitted = 0, totalMissing = 0, totalLate = 0, totalFiles = 0, totalBytes = 0;

        // Not closed after an error: closing would complete the archive, and a partial export would look whole.
        ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
        {
            for (WorkRow w : snap.works()) {
                String batchDir = w.batchDir();
                List<MaterialRow> mats = snap.materialsByWork().getOrDefault(w.workId(), List.of());
                List<StudentExportItem> students = snap.studentsByWork().getOrDefault(w.workId(), List.of());
                List<String> batchWarnings = new ArrayList<>();
                boolean hasManual = false;

                // 1. Write manual/material files for this batch (streaming + SHA-256)
                List<Map<String, Object>> manualEntries = new ArrayList<>();
                Set<String> usedManualNames = new HashSet<>();
                long pdfManualCount = mats.stream().filter(m -> m.originalFilename() != null && m.originalFilename().toLowerCase(Locale.ROOT).endsWith(".pdf")).count();
                int matOrder = 1;
                for (MaterialRow mat : mats) {
                    String safeName;
                    if (mats.size() == 1 && pdfManualCount == 1) {
                        safeName = "lab_manual.pdf";
                    } else {
                        safeName = uniqueSafeName(mat.originalFilename(), usedManualNames, "material_" + matOrder);
                    }
                    String relPath = "manual/" + safeName;
                    String fullPath = uniqueEntry(batchDir + "/" + relPath, globalEntries);
                    FileDigest digest = writeStreamEntry(zip, fullPath, mat.storageKey());
                    if ("LAB_MANUAL".equalsIgnoreCase(mat.role()) || mat.legacyWorkbook()) hasManual = true;
                    totalFiles++;
                    totalBytes += digest.sizeBytes();

                    Map<String, Object> me = new LinkedHashMap<>();
                    me.put("resource_id", mat.resourceId());
                    me.put("role", mat.role());
                    me.put("original_filename", mat.originalFilename());
                    me.put("path", relPath);
                    me.put("size_bytes", digest.sizeBytes());
                    me.put("content_type", mat.mimeType());
                    me.put("sha256", digest.sha256());
                    me.put("order", matOrder++);
                    manualEntries.add(me);
                }
                if (!hasManual) batchWarnings.add("no_designated_lab_manual");
                batchWarnings.add("lab_profile_unmapped");

                // 2. Write student submission files + metadata.json
                List<Map<String, Object>> studentEntries = new ArrayList<>();
                long bSubmitted = 0, bMissing = 0, bIncomplete = 0, bLate = 0;

                for (StudentExportItem st : students) {
                    distinctStudents.add(st.studentId());
                    String studentSlug = safeSlug(st.studentId(), 32);
                    String studentDir = batchDir + "/submissions/" + studentSlug;
                    List<String> stWarnings = new ArrayList<>(st.warnings());

                    List<Map<String, Object>> codeEntries = new ArrayList<>();
                    Set<String> usedCode = new HashSet<>();
                    int codeOrder = 1;
                    for (FileRow cf : st.codeFiles()) {
                        String safeName = uniqueSafeName(cf.originalFilename(), usedCode, "code_" + codeOrder);
                        String relPath = "code/" + safeName;
                        String fullPath = uniqueEntry(studentDir + "/" + relPath, globalEntries);
                        FileDigest digest = writeStreamEntry(zip, fullPath, cf.storageKey());
                        totalFiles++;
                        totalBytes += digest.sizeBytes();
                        Map<String, Object> fe = new LinkedHashMap<>();
                        fe.put("file_id", cf.fileId());
                        fe.put("original_filename", cf.originalFilename());
                        fe.put("path", relPath);
                        fe.put("size_bytes", digest.sizeBytes());
                        fe.put("content_type", guessContentType(cf.originalFilename()));
                        fe.put("file_category", FORMAT_REGISTRY.resolveCategory(cf.originalFilename()));
                        fe.put("evaluator_key", FORMAT_REGISTRY.resolveEvaluatorKey(cf.originalFilename()));
                        fe.put("sha256", digest.sha256());
                        fe.put("order", codeOrder++);
                        codeEntries.add(fe);
                    }

                    List<Map<String, Object>> reportEntries = new ArrayList<>();
                    int repCount = st.reportFiles().size();
                    if (repCount > 1) stWarnings.add("multiple_reports_ordered_by_file_id");
                    for (int i = 0; i < repCount; i++) {
                        FileRow rf = st.reportFiles().get(i);
                        String safeName = repCount == 1
                                ? "report.pdf"
                                : String.format("report_%02d.pdf", i + 1);
                        String relPath = "report/" + safeName;
                        String fullPath = uniqueEntry(studentDir + "/" + relPath, globalEntries);
                        FileDigest digest = writeStreamEntry(zip, fullPath, rf.storageKey());
                        totalFiles++;
                        totalBytes += digest.sizeBytes();
                        Map<String, Object> fe = new LinkedHashMap<>();
                        fe.put("file_id", rf.fileId());
                        fe.put("original_filename", rf.originalFilename());
                        fe.put("path", relPath);
                        fe.put("size_bytes", digest.sizeBytes());
                        fe.put("content_type", guessContentType(rf.originalFilename()));
                        fe.put("file_category", FORMAT_REGISTRY.resolveCategory(rf.originalFilename()));
                        fe.put("evaluator_key", FORMAT_REGISTRY.resolveEvaluatorKey(rf.originalFilename()));
                        fe.put("sha256", digest.sha256());
                        fe.put("order", i + 1);
                        reportEntries.add(fe);
                    }

                    if ("not_submitted".equals(st.submissionStatus())) {
                        bMissing++;
                        totalMissing++;
                    } else {
                        bSubmitted++;
                        totalSubmitted++;
                        if (st.missingRequiredPdf() || st.missingRequiredCode()) bIncomplete++;
                        if (st.late()) { bLate++; totalLate++; }
                    }

                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("schema_version", SCHEMA_VERSION);
                    meta.put("work_id", w.workId());
                    meta.put("student_id", st.studentId());
                    meta.put("handin_id", st.handinId());
                    meta.put("revision", st.revision());
                    meta.put("submitted_at", st.submittedMs() != null ? isoUtc(st.submittedMs()) : null);
                    meta.put("late", st.late());
                    meta.put("submission_status", st.submissionStatus());
                    meta.put("missing_required_pdf", st.missingRequiredPdf());
                    meta.put("missing_required_code", st.missingRequiredCode());
                    meta.put("code_files", codeEntries);
                    meta.put("report_files", reportEntries);
                    meta.put("warnings", stWarnings);

                    String metaRel = "submissions/" + studentSlug + "/metadata.json";
                    writeJsonEntry(zip, uniqueEntry(studentDir + "/metadata.json", globalEntries), meta);

                    Map<String, Object> se = new LinkedHashMap<>();
                    se.put("student_id", st.studentId());
                    se.put("submission_status", st.submissionStatus());
                    se.put("metadata_path", metaRel);
                    studentEntries.add(se);
                }

                // 3. Write batch.json
                Map<String, Object> batchJson = new LinkedHashMap<>();
                batchJson.put("schema_version", SCHEMA_VERSION);
                batchJson.put("session_year", w.sessionYear());
                batchJson.put("academic_session", w.academicSession());
                batchJson.put("semester", w.semester());
                batchJson.put("branch", w.branch());
                batchJson.put("year_level", w.yearLevel());
                batchJson.put("section_id", w.sectionId());
                batchJson.put("section_name", w.sectionName());
                batchJson.put("course_id", w.courseId());
                batchJson.put("course_code", w.courseCode());
                batchJson.put("course_name", w.courseName());
                batchJson.put("lab_profile", null);
                batchJson.put("lab_id", w.labId());
                batchJson.put("work_id", w.workId());
                batchJson.put("work_version", w.workVersion());
                batchJson.put("week_number", w.weekNumber());
                batchJson.put("week_title", w.weekTitle());
                batchJson.put("instructions", w.instructions());
                batchJson.put("deadline", w.deadlineMs() != null ? isoUtc(w.deadlineMs()) : null);
                batchJson.put("require_code", w.requireCode());
                batchJson.put("require_pdf", w.requirePdf());
                batchJson.put("student_filter_scope", snap.filters().studentSearch().isEmpty() && snap.filters().submissionFilters().isEmpty()
                        ? "all_assigned_audience"
                        : "filtered");
                batchJson.put("manuals", manualEntries);
                batchJson.put("students", studentEntries);
                batchJson.put("counts", Map.of(
                        "audience", students.size(),
                        "submitted", bSubmitted,
                        "missing", bMissing,
                        "incomplete", bIncomplete,
                        "late", bLate
                ));
                batchJson.put("warnings", batchWarnings);

                String batchPath = batchDir + "/batch.json";
                writeJsonEntry(zip, uniqueEntry(batchPath, globalEntries), batchJson);

                Map<String, Object> mb = new LinkedHashMap<>();
                mb.put("work_id", w.workId());
                mb.put("lab_id", w.labId());
                mb.put("course_id", w.courseId());
                mb.put("section_id", w.sectionId());
                mb.put("batch_path", batchPath);
                mb.put("completeness", bMissing == 0 && bIncomplete == 0 ? "complete" : "has_missing_or_incomplete");
                mb.put("warnings", batchWarnings);
                manifestBatches.add(mb);
            }

            // 4. Write root manifest.json (last, with exact hashes and counts)
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("schema_version", SCHEMA_VERSION);
            manifest.put("export_id", snap.exportId());
            manifest.put("exported_at", isoUtc(snap.exportedAt().toEpochMilli()));
            manifest.put("snapshot_hash", snap.snapshotHash());
            manifest.put("applied_filters", filtersToMap(snap.filters()));
            manifest.put("batch_count", manifestBatches.size());
            manifest.put("counts", Map.of(
                    "distinct_students", distinctStudents.size(),
                    "submitted", totalSubmitted,
                    "missing", totalMissing,
                    "late", totalLate,
                    "files", totalFiles,
                    "bytes", totalBytes
            ));
            manifest.put("batches", manifestBatches);
            writeJsonEntry(zip, "manifest.json", manifest);
            zip.close();
        }
    }

    private ExportSnapshot captureSnapshot(User actor, FilterRequest f, List<Long> explicitWorkIds) {
        List<WorkRow> allWorks = loadAllAuthorizedWorks(actor);
        Map<Long, WorkRow> byId = allWorks.stream().collect(Collectors.toMap(WorkRow::workId, w -> w));

        List<WorkRow> matched;
        if (!explicitWorkIds.isEmpty()) {
            matched = new ArrayList<>();
            for (Long wid : explicitWorkIds) {
                WorkRow row = byId.get(wid);
                if (row == null) {
                    throw new AccessDeniedException("Unauthorized or unknown assignment ID: " + wid);
                }
                matched.add(row);
            }
        } else {
            matched = apply(allWorks, f.sessionYears(), WorkRow::sessionYear);
            matched = apply(matched, f.semesters(), WorkRow::semester);
            matched = apply(matched, f.branches(), WorkRow::branch);
            matched = apply(matched, f.years(), WorkRow::yearLevel);
            matched = apply(matched, f.courseIds(), WorkRow::courseId);
            matched = apply(matched, f.sectionIds(), WorkRow::sectionId);
            matched = apply(matched, f.workIds(), WorkRow::workId);
        }
        matched.sort(Comparator.comparing(WorkRow::sessionYear).reversed()
                .thenComparing(WorkRow::semester)
                .thenComparing(WorkRow::branch)
                .thenComparing(WorkRow::yearLevel)
                .thenComparing(WorkRow::courseName)
                .thenComparing(WorkRow::sectionName)
                .thenComparingInt(WorkRow::weekNumber)
                .thenComparingLong(WorkRow::workId));

        if (matched.isEmpty()) {
            return new ExportSnapshot(UUID.randomUUID().toString(), Instant.now(), sha256Hex("empty"),
                    f, List.of(), Map.of(), Map.of());
        }

        List<Long> workIds = matched.stream().map(WorkRow::workId).toList();
        Map<String, Object> wp = Map.of("workIds", workIds);

        // Batch load resources (manuals & supporting files)
        Map<Long, List<MaterialRow>> materialsByWork = new HashMap<>();
        var resRows = jdbc.queryForList("""
                SELECT id, work_id, resource_type, original_filename, storage_key, mime_type, file_size, display_order
                FROM academic_work_resources
                WHERE work_id IN (:workIds)
                ORDER BY work_id, display_order, id
                """, wp);
        for (var r : resRows) {
            long wid = ((Number) r.get("work_id")).longValue();
            materialsByWork.computeIfAbsent(wid, k -> new ArrayList<>()).add(new MaterialRow(
                    ((Number) r.get("id")).longValue(),
                    str(r.get("resource_type")),
                    str(r.get("original_filename")),
                    str(r.get("storage_key")),
                    str(r.get("mime_type")),
                    r.get("file_size") instanceof Number n ? n.longValue() : 0L,
                    r.get("display_order") instanceof Number n ? n.intValue() : 0,
                    false
            ));
        }
        for (WorkRow w : matched) {
            if (w.workbookKey() != null && !w.workbookKey().isBlank()) {
                materialsByWork.computeIfAbsent(w.workId(), k -> new ArrayList<>()).add(new MaterialRow(
                        null, "LAB_MANUAL", w.workbookName() != null ? w.workbookName() : "lab_manual.pdf",
                        w.workbookKey(), guessContentType(w.workbookName()), 0L, 0, true
                ));
            }
        }

        // Batch load audience
        Map<Long, List<String>> audienceByWork = new HashMap<>();
        var audRows = jdbc.queryForList("""
                SELECT a.work_id, UPPER(a.student_id) AS student_id
                FROM academic_work_audience a JOIN academic_work w ON w.id = a.work_id
                WHERE a.work_id IN (:workIds) AND
                """ + AcademicWorkService.STILL_ASSIGNED + " ORDER BY a.work_id, a.student_id", wp);
        for (var r : audRows) {
            long wid = ((Number) r.get("work_id")).longValue();
            audienceByWork.computeIfAbsent(wid, k -> new ArrayList<>()).add(str(r.get("student_id")));
        }

        // Batch load latest handin per (work_id, student_id)
        var handinRows = jdbc.queryForList("""
                WITH latest AS (
                    SELECT work_id, UPPER(student_id) AS student_id, MAX(revision) AS max_rev
                    FROM academic_handins
                    WHERE work_id IN (:workIds)
                    GROUP BY work_id, UPPER(student_id)
                )
                SELECT h.id, h.work_id, UPPER(h.student_id) AS student_id, h.revision, h.submitted_ms, h.late
                FROM academic_handins h
                JOIN latest l ON l.work_id = h.work_id AND UPPER(h.student_id) = l.student_id AND h.revision = l.max_rev
                ORDER BY h.work_id, student_id
                """, wp);
        Map<String, Map<String, Object>> latestHandin = new HashMap<>();
        List<Long> handinIds = new ArrayList<>();
        for (var r : handinRows) {
            long wid = ((Number) r.get("work_id")).longValue();
            String sid = str(r.get("student_id"));
            latestHandin.put(wid + "::" + sid, r);
            handinIds.add(((Number) r.get("id")).longValue());
        }

        // Batch load handin files
        Map<Long, List<FileRow>> filesByHandin = new HashMap<>();
        if (!handinIds.isEmpty()) {
            var fileRows = jdbc.queryForList("""
                    SELECT id, handin_id, storage_key, filename
                    FROM academic_handin_files
                    WHERE handin_id IN (:handinIds)
                    ORDER BY handin_id, id
                    """, Map.of("handinIds", handinIds));
            for (var r : fileRows) {
                long hid = ((Number) r.get("handin_id")).longValue();
                filesByHandin.computeIfAbsent(hid, k -> new ArrayList<>()).add(new FileRow(
                        ((Number) r.get("id")).longValue(),
                        str(r.get("storage_key")),
                        str(r.get("filename"))
                ));
            }
        }

        // Assemble student items & snapshot hash
        Map<Long, List<StudentExportItem>> studentsByWork = new HashMap<>();
        StringBuilder hashInput = new StringBuilder();
        String search = f.studentSearch().toUpperCase(Locale.ROOT);
        Set<String> subFilters = new HashSet<>(f.submissionFilters());

        for (WorkRow w : matched) {
            hashInput.append(w.workId()).append(':').append(w.workVersion()).append('|');
            List<String> audience = audienceByWork.getOrDefault(w.workId(), List.of());
            List<StudentExportItem> items = new ArrayList<>();

            for (String sid : audience) {
                if (!search.isEmpty() && !sid.contains(search)) continue;
                var h = latestHandin.get(w.workId() + "::" + sid);
                if (h == null) {
                    StudentExportItem missingItem = new StudentExportItem(
                            sid, null, null, null, false, "not_submitted",
                            w.requirePdf(), w.requireCode(), List.of(), List.of(), List.of()
                    );
                    if (matchesSubmissionFilters(missingItem, subFilters)) {
                        items.add(missingItem);
                        hashInput.append(sid).append(":none;");
                    }
                } else {
                    long hid = ((Number) h.get("id")).longValue();
                    int rev = ((Number) h.get("revision")).intValue();
                    long subMs = ((Number) h.get("submitted_ms")).longValue();
                    boolean late = Boolean.TRUE.equals(h.get("late")) || (h.get("late") instanceof Number n && n.intValue() != 0);
                    List<FileRow> allFiles = filesByHandin.getOrDefault(hid, List.of());
                    List<FileRow> codeFiles = new ArrayList<>();
                    List<FileRow> reportFiles = new ArrayList<>();
                    for (FileRow fr : allFiles) {
                        String fn = fr.originalFilename() == null ? "" : fr.originalFilename().toLowerCase(Locale.ROOT);
                        if (fn.endsWith(".pdf")) {
                            reportFiles.add(fr);
                        } else if (CODE_EXT.matcher(fn).find()) {
                            codeFiles.add(fr);
                        } else {
                            codeFiles.add(fr);
                        }
                    }
                    boolean missingPdf = w.requirePdf() && reportFiles.isEmpty();
                    boolean missingCode = w.requireCode() && codeFiles.isEmpty();
                    String status = (missingPdf || missingCode) ? "incomplete" : "submitted";
                    StudentExportItem item = new StudentExportItem(
                            sid, hid, rev, subMs, late, status, missingPdf, missingCode, codeFiles, reportFiles, List.of()
                    );
                    if (matchesSubmissionFilters(item, subFilters)) {
                        items.add(item);
                        hashInput.append(sid).append(':').append(hid).append(':').append(rev).append(';');
                    }
                }
            }
            studentsByWork.put(w.workId(), items);
        }

        return new ExportSnapshot(
                UUID.randomUUID().toString(),
                Instant.now(),
                sha256Hex(hashInput.toString()),
                f, matched, materialsByWork, studentsByWork
        );
    }

    private boolean matchesSubmissionFilters(StudentExportItem item, Set<String> filters) {
        if (filters == null || filters.isEmpty()) return true;
        boolean wantLate = filters.contains("late");
        Set<String> comp = new HashSet<>(filters);
        comp.remove("late");
        if (wantLate && !item.late()) return false;
        if (comp.isEmpty()) return true;
        if (comp.contains("submitted") && !"not_submitted".equals(item.submissionStatus())) return true;
        if (comp.contains("not_submitted") && "not_submitted".equals(item.submissionStatus())) return true;
        if (comp.contains("missing_pdf") && item.missingRequiredPdf()) return true;
        if (comp.contains("missing_code") && item.missingRequiredCode()) return true;
        return false;
    }

    private List<WorkRow> loadAllAuthorizedWorks(User actor) {
        // Currently ADMIN-only: all academic_work records across all terms and branches
        var rows = jdbc.queryForList("""
                SELECT w.id AS work_id, w.version AS work_version, w.week_number, w.title, w.instructions,
                       w.require_code, w.require_pdf, w.allow_late, w.deadline_ms, w.published_ms,
                       w.workbook_key, w.workbook_name,
                       l.id AS lab_id, c.id AS course_id, c.lab_name AS course_name, c.evaluator_profile,
                       s.id AS section_id, s.section_name, s.branch, s.year_level, s.session_year, s.semester
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                ORDER BY s.session_year DESC, s.semester DESC, s.branch, s.year_level, c.lab_name, s.section_name, w.week_number
                """, Map.of());
        List<WorkRow> out = new ArrayList<>(rows.size());
        for (var r : rows) {
            String cname = str(r.get("course_name"));
            out.add(new WorkRow(
                    ((Number) r.get("work_id")).longValue(),
                    r.get("work_version") instanceof Number n ? n.intValue() : 0,
                    ((Number) r.get("week_number")).intValue(),
                    str(r.get("title")),
                    str(r.get("instructions")),
                    bool(r.get("require_code")),
                    bool(r.get("require_pdf")),
                    bool(r.get("allow_late")),
                    r.get("deadline_ms") instanceof Number n ? n.longValue() : null,
                    r.get("published_ms") instanceof Number n ? n.longValue() : null,
                    r.get("workbook_key") == null ? null : str(r.get("workbook_key")),
                    r.get("workbook_name") == null ? null : str(r.get("workbook_name")),
                    ((Number) r.get("lab_id")).longValue(),
                    ((Number) r.get("course_id")).longValue(),
                    cname,
                    extractOfficialCourseCode(cname),
                    ((Number) r.get("section_id")).longValue(),
                    str(r.get("section_name")),
                    str(r.get("branch")),
                    str(r.get("year_level")),
                    ((Number) r.get("session_year")).intValue(),
                    ((Number) r.get("semester")).intValue(),
                    (String) r.get("evaluator_profile")
            ));
        }
        return out;
    }

    private record FileDigest(long sizeBytes, String sha256) {}

    private FileDigest writeStreamEntry(ZipOutputStream zip, String entryName, String storageKey) throws IOException {
        zip.putNextEntry(new ZipEntry(entryName));
        MessageDigest md = sha256();
        long size = 0L;
        byte[] buf = new byte[8192];
        try (InputStream raw = storage.openStream(storageKey);
             DigestInputStream dis = new DigestInputStream(raw, md)) {
            int n;
            while ((n = dis.read(buf)) != -1) {
                zip.write(buf, 0, n);
                size += n;
            }
        }
        zip.closeEntry();
        return new FileDigest(size, HexFormat.of().formatHex(md.digest()));
    }

    private void writeJsonEntry(ZipOutputStream zip, String entryName, Object payload) throws IOException {
        byte[] bytes = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(payload);
        zip.putNextEntry(new ZipEntry(entryName));
        zip.write(bytes);
        zip.closeEntry();
    }

    private static Map<String, Object> filtersToMap(FilterRequest f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("session_years", f.sessionYears());
        m.put("semesters", f.semesters());
        m.put("branches", f.branches());
        m.put("years", f.years());
        m.put("course_ids", f.courseIds());
        m.put("section_ids", f.sectionIds());
        m.put("work_ids", f.workIds());
        m.put("student_search", f.studentSearch().isEmpty() ? null : f.studentSearch());
        m.put("submission_filters", f.submissionFilters());
        return m;
    }

    static String extractOfficialCourseCode(String courseName) {
        if (courseName == null) return null;
        Matcher m = COURSE_CODE_PATTERN.matcher(courseName.trim());
        return m.find() ? m.group(1).trim() : null;
    }

    static String safeSlug(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) return "item";
        String s = raw.trim().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("-+", "-").replaceAll("^[-.]+|[-.]+$", "");
        if (s.isEmpty()) s = "item";
        return s.length() > maxLen ? s.substring(0, maxLen) : s;
    }

    static String uniqueSafeName(String raw, Set<String> usedLower, String fallback) {
        String base = (raw == null || raw.isBlank()) ? fallback : raw.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        base = base.replaceAll("[\\p{Cntrl}\\\\/:*?\"<>|]+", "_").trim();
        if (base.isEmpty() || base.equals(".") || base.equals("..")) base = fallback;
        String candidate = base;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        int i = 2;
        while (!usedLower.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = stem + "_" + i++ + ext;
        }
        return candidate;
    }

    private static String uniqueEntry(String path, Set<String> globalLower) {
        String clean = path.replace('\\', '/');
        if (globalLower.add(clean.toLowerCase(Locale.ROOT))) return clean;
        int dot = clean.lastIndexOf('.');
        String stem = dot > 0 ? clean.substring(0, dot) : clean;
        String ext = dot > 0 ? clean.substring(dot) : "";
        int i = 2;
        String candidate;
        do { candidate = stem + "_" + i++ + ext; } while (!globalLower.add(candidate.toLowerCase(Locale.ROOT)));
        return candidate;
    }

    private static String guessContentType(String name) {
        return FORMAT_REGISTRY.resolveMimeType(name);
    }

    private static String isoUtc(long epochMs) {
        return OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMs), ZoneOffset.UTC).format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    private static String sha256Hex(String input) {
        return HexFormat.of().formatHex(sha256().digest(input.getBytes(StandardCharsets.UTF_8)));
    }

    private static <T> List<WorkRow> apply(List<WorkRow> rows, List<T> filter, java.util.function.Function<WorkRow, T> getter) {
        if (filter == null || filter.isEmpty()) return rows;
        Set<T> set = new HashSet<>(filter);
        return rows.stream().filter(w -> set.contains(getter.apply(w))).collect(Collectors.toCollection(ArrayList::new));
    }

    private static List<Integer> cleanInts(List<Integer> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static List<Long> cleanLongs(List<Long> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).distinct().toList();
    }

    private static List<String> cleanStrings(List<String> list) {
        return list == null ? List.of() : list.stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
    }

    private static String str(Object o) { return o == null ? "" : o.toString(); }

    private static boolean bool(Object o) {
        if (o instanceof Boolean b) return b;
        if (o instanceof Number n) return n.intValue() != 0;
        return false;
    }
}
