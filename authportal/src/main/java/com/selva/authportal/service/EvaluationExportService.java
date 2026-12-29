package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.StorageUnavailableException;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * ZIP of finished AI evaluations: result, OCR text, report pages and every file that the student handed in,
 * with the lab manual PDF of the week.
 * An administrator only gets their own evaluations, as on the page.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EvaluationExportService {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final AiExportService exports;
    private final StorageService storage;

    /** Either one job, or weeks. For weeks the newest report of each student is used. */
    public record ExportRequest(String jobId, List<Long> workIds) {}

    private record Item(String jobId, long createdMs, int runNo, String evaluator, LabEvaluationService.Result result) {}

    public class Archive {
        private final String filename;
        private final Map<Long, List<Item>> weeks;
        private final Map<Long, AiExportService.WorkRow> works = new HashMap<>();
        private final Map<Long, List<AiExportService.MaterialRow>> materials;
        private final List<String> unavailable = new ArrayList<>();
        private Path copy;
        private int failuresInARow;

        private Archive(String filename, Map<Long, List<Item>> weeks, AiExportService.ExportSnapshot snapshot) {
            this.filename = filename;
            this.weeks = weeks;
            if (snapshot != null) snapshot.works().forEach(work -> works.put(work.workId(), work));
            this.materials = snapshot == null ? Map.of() : snapshot.materialsByWork();
        }

        public String filename() { return filename; }

        public void write(OutputStream out) throws IOException {
            copy = Files.createTempFile("zip-item-", ".tmp");
            try { writeAll(out); }
            finally { Files.deleteIfExists(copy); }
        }

        private void writeAll(OutputStream out) throws IOException {
            // Not closed after an error: a partial archive must not look whole.
            ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
            var manifest = new LinkedHashMap<String, Object>();
            manifest.put("exported_at", Instant.now().toString());
            manifest.put("note", "Private AI drafts. Check the original record and code before using any mark.");
            var weekList = new ArrayList<Map<String, Object>>();
            for (var week : weeks.entrySet()) weekList.add(writeWeek(zip, week.getKey(), week.getValue()));
            manifest.put("weeks", weekList);
            manifest.put("unavailable_files", unavailable);
            if (!unavailable.isEmpty()) text(zip, ZipDownload.NOTICE, unavailable.size()
                    + " files could not be included in this download:\n\n - " + String.join("\n - ", unavailable) + "\n");
            text(zip, "manifest.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest));
            zip.finish();
            zip.flush();
        }

        private Map<String, Object> writeWeek(ZipOutputStream zip, long workId, List<Item> items) throws IOException {
            var work = works.get(workId);
            String folder = work == null ? "Work-" + workId : String.format("Week-%02d__W%d", work.weekNumber(), workId);
            var info = new LinkedHashMap<String, Object>();
            info.put("work_id", workId);
            if (work != null) {
                info.put("week_number", work.weekNumber());
                info.put("week_title", work.weekTitle());
                info.put("course", work.courseName());
                info.put("branch", work.branch());
                info.put("section", work.sectionName());
            }
            var manuals = new ArrayList<String>();
            var missing = new ArrayList<String>();
            var used = new HashSet<String>();
            for (var pdf : manuals(materials.getOrDefault(workId, List.of()))) {
                String path = folder + "/lab-manual/" + AiExportService.uniqueSafeName(pdf.originalFilename(), used, "lab-manual.pdf");
                if (file(zip, path, pdf.storageKey())) manuals.add(path); else missing.add("lab manual PDF");
            }
            if (manuals.isEmpty() && missing.isEmpty()) missing.add("lab manual PDF");
            info.put("lab_manuals", manuals);
            info.put("missing", missing);
            var students = new ArrayList<Map<String, Object>>();
            for (Item item : items) students.add(writeStudent(zip, folder + "/students/" + AiExportService.safeSlug(item.result().studentId(), 32), item));
            info.put("students", students);
            return info;
        }

        private Map<String, Object> writeStudent(ZipOutputStream zip, String folder, Item item) throws IOException {
            var result = item.result();
            var files = new ArrayList<String>();
            var missing = new ArrayList<String>();
            if (result.evaluation() != null) {
                text(zip, folder + "/evaluation.json", mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result.evaluation()));
                files.add("evaluation.json");
            } else {
                // No student may look forgotten: say in the folder itself why there is no report.
                text(zip, folder + "/why_no_report.txt", "This student has no evaluation report.\nStatus: " + result.status() + "\nReason: "
                        + (result.message() == null || result.message().isBlank() ? "not recorded" : result.message()) + "\n");
                files.add("why_no_report.txt");
            }
            var saved = db.queryForList("SELECT transcript,report_html,student_html FROM lab_evaluation_artifacts WHERE job_id=? AND work_id=? AND student_id=?",
                    item.jobId(), result.workId(), result.studentId()).stream().findFirst().orElse(Map.of());
            if (saved.get("report_html") != null) {
                text(zip, folder + "/report.html", (String) saved.get("report_html"));
                files.add("report.html");
            } else if (result.evaluation() != null) missing.add("report.html");
            if (saved.get("student_html") != null) {
                text(zip, folder + "/student_report.html", (String) saved.get("student_html"));
                files.add("student_report.html");
            }
            if (saved.get("transcript") != null) {
                String transcript = (String) saved.get("transcript");
                var pages = mapper.readTree(transcript);
                text(zip, folder + "/ocr.txt", ocrText(pages, "text"));
                text(zip, folder + "/ocr.json", transcript);
                files.addAll(List.of("ocr.txt", "ocr.json"));
                if (pages.path("sections").path(0).has("first_reading")) {
                    text(zip, folder + "/ocr_first_reading.txt", ocrText(pages, "first_reading"));
                    files.add("ocr_first_reading.txt");
                }
            } else missing.add("ocr.txt");
            // Exactly the hand-in that was evaluated, also if the student handed in again later.
            var originals = new ArrayList<Map<String, Object>>();
            var used = new HashSet<String>();
            for (var stored : db.queryForList("""
                    SELECT f.storage_key,f.filename FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id
                    WHERE h.id=? AND h.work_id=? AND h.student_id=? ORDER BY f.id
                    """, result.handinId(), result.workId(), result.studentId())) {
                String name = (String) stored.get("filename");
                String path = "original_files/" + AiExportService.uniqueSafeName(name, used, "file");
                boolean included = file(zip, folder + "/" + path, (String) stored.get("storage_key"));
                (included ? files : missing).add(path);
                originals.add(Map.of("name", name, "path", path, "included", included));
            }
            if (originals.isEmpty()) {
                missing.add("original_files");
                unavailable.add(folder + "/original_files (no stored files belong to the evaluated submission)");
            }
            var info = new LinkedHashMap<String, Object>();
            info.put("student_id", result.studentId());
            info.put("status", result.status());
            info.put("message", result.message());
            info.put("submission_revision", result.revision());
            info.put("evaluated_job", item.jobId());
            info.put("evaluation_run", item.runNo());
            info.put("evaluator", item.evaluator());
            info.put("original_files", originals);
            info.put("queued_at", Instant.ofEpochMilli(item.createdMs()).toString());
            info.put("files", files);
            info.put("missing", missing);
            return info;
        }

        private void text(ZipOutputStream zip, String path, String content) throws IOException {
            zip.putNextEntry(new ZipEntry(path));
            zip.write(content.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }

        /** False if the file could not be read. It is copied first, so a file that breaks off halfway never ends up damaged in the ZIP. */
        private boolean file(ZipOutputStream zip, String path, String storageKey) throws IOException {
            String problem = null;
            if (failuresInARow >= 3) problem = "file storage is not responding";
            else if (storageKey == null) problem = "missing from file storage";
            else try (InputStream in = storage.openStream(storageKey)) {
                Files.copy(in, copy, StandardCopyOption.REPLACE_EXISTING);
                failuresInARow = 0;
            } catch (FileNotFoundException e) {
                problem = "missing from file storage";
            } catch (IOException | StorageUnavailableException e) {
                failuresInARow++;
                log.warn("ai_job action=export result=unreadable", e);
                problem = "could not be read, please try again";
            }
            if (problem != null) {
                unavailable.add(path + " (" + problem + ")");
                return false;
            }
            zip.putNextEntry(new ZipEntry(path));
            Files.copy(copy, zip);
            zip.closeEntry();
            return true;
        }
    }

    public Archive prepare(User actor, ExportRequest request) {
        LabEvaluationService.admin(actor);
        boolean oneJob = request != null && request.jobId() != null;
        if (request == null || oneJob == (request.workIds() != null && !request.workIds().isEmpty())) {
            throw new IllegalArgumentException("Choose one evaluation job or at least one week.");
        }
        Map<Long, List<Item>> weeks = oneJob ? job(actor, request.jobId()) : newest(actor, request.workIds().stream().filter(Objects::nonNull).collect(java.util.stream.Collectors.toSet()));
        if (weeks.isEmpty()) {
            throw new IllegalArgumentException(oneJob ? "This job has no results to export yet." : "There are no evaluations for the selected weeks yet.");
        }
        int students = weeks.values().stream().mapToInt(List::size).sum();
        log.info("ai_job action=export actor_id={} weeks={} students={}", actor.getId(), weeks.size(), students);
        var snapshot = snapshot(actor, new ArrayList<>(weeks.keySet()));
        String name = "RGUKT_Evaluations_" + (snapshot != null && snapshot.works().size() == 1
                ? String.format("W%02d_WID%d", snapshot.works().getFirst().weekNumber(), snapshot.works().getFirst().workId())
                : weeks.size() + "weeks") + ".zip";
        return new Archive(name, weeks, snapshot);
    }

    private Map<Long, List<Item>> job(User actor, String jobId) {
        var items = db.query("SELECT id,created_ms,run_no,evaluator,evaluator_version,result_json FROM lab_evaluation_jobs WHERE id=? AND owner_id=?",
                (rs, n) -> items(rs.getString(1), rs.getLong(2), rs.getInt(3), LabEvaluationService.evaluatorName(rs.getString(4), rs.getString(5)), rs.getString(6)), jobId, actor.getId())
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Job not found."));
        var weeks = new TreeMap<Long, List<Item>>();
        items.forEach(item -> weeks.computeIfAbsent(item.result().workId(), id -> new ArrayList<>()).add(item));
        return weeks;
    }

    /** One result per student: the newest report, or the newest other result if there is no report. */
    private Map<Long, List<Item>> newest(User actor, Set<Long> workIds) {
        var chosen = new TreeMap<Long, TreeMap<String, Item>>();
        db.query("SELECT id,created_ms,run_no,evaluator,evaluator_version,result_json,work_ids FROM lab_evaluation_jobs WHERE owner_id=? AND result_json IS NOT NULL ORDER BY created_ms DESC, run_no DESC",
                rs -> {
                    if (Arrays.stream(read(rs.getString(7), Long[].class)).noneMatch(workIds::contains)) return;
                    for (Item item : items(rs.getString(1), rs.getLong(2), rs.getInt(3), LabEvaluationService.evaluatorName(rs.getString(4), rs.getString(5)), rs.getString(6))) {
                        if (!workIds.contains(item.result().workId())) continue;
                        chosen.computeIfAbsent(item.result().workId(), id -> new TreeMap<>()).merge(item.result().studentId(), item,
                                (kept, older) -> !"DRAFT".equals(kept.result().status()) && "DRAFT".equals(older.result().status()) ? older : kept);
                    }
                }, actor.getId());
        var weeks = new TreeMap<Long, List<Item>>();
        chosen.forEach((work, students) -> weeks.put(work, new ArrayList<>(students.values())));
        return weeks;
    }

    private List<Item> items(String jobId, long createdMs, int runNo, String evaluator, String json) {
        if (json == null) return List.of();
        return read(json, LabEvaluationService.ResultBatch.class).results().stream().map(row -> new Item(jobId, createdMs, runNo, evaluator, row)).toList();
    }

    /** Null if the weeks were removed after the evaluation. The reports can still be exported then. */
    private AiExportService.ExportSnapshot snapshot(User actor, List<Long> workIds) {
        try {
            var filters = new AiExportService.FilterRequest(null, null, null, null, null, null, workIds, null, null);
            return exports.prepareDownload(actor, new AiExportService.DownloadRequest(filters, workIds, null)).snapshot();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static List<AiExportService.MaterialRow> manuals(List<AiExportService.MaterialRow> materials) {
        var pdfs = materials.stream().filter(m -> m.originalFilename() != null
                && m.originalFilename().toLowerCase(Locale.ROOT).endsWith(".pdf")).toList();
        var designated = pdfs.stream().filter(m -> "LAB_MANUAL".equalsIgnoreCase(m.role()) || m.legacyWorkbook()).toList();
        return designated.isEmpty() ? pdfs : designated;
    }

    /** field: "text" is what the evaluation used. From V2.2 on, "first_reading" is the other OCR result, for comparing. */
    static String ocrText(JsonNode transcript, String field) {
        var text = new StringBuilder("Automatic transcription. Check the original record.\n");
        for (JsonNode section : transcript.path("sections")) {
            var pages = new StringJoiner(", ");
            section.path("pages").forEach(page -> pages.add(page.asText()));
            text.append("\n=== Page ").append(pages).append(" (legibility: ").append(section.path("legibility").asText("unknown")).append(") ===\n")
                    .append(section.path(field).asText()).append('\n');
        }
        return text.toString();
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot read stored evaluations", ex);
        }
    }
}
