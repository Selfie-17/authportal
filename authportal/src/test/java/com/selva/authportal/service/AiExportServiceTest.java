package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class AiExportServiceTest {

    @Autowired private AiExportService aiExportService;
    @Autowired private StorageService storageService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    private User admin() { return User.builder().id(1L).email("admin@rguktn.ac.in").role(Role.ADMIN).enabled(true).build(); }
    private User teacher() { return User.builder().id(2L).email("t@rguktn.ac.in").role(Role.TEACHER).enabled(true).build(); }
    private User student() { return User.builder().id(3L).email("s@rguktn.ac.in").role(Role.STUDENT).enabled(true).build(); }

    @Test
    void deniesTeacherAndStudentAndRejectsUnknownWorkId() {
        var req = new AiExportService.FilterRequest(null, null, null, null, null, null, null, null, null);
        assertThatThrownBy(() -> aiExportService.options(teacher(), req)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> aiExportService.options(student(), req)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> aiExportService.preview(teacher(), new AiExportService.PreviewRequest(req, List.of())))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> aiExportService.prepareDownload(admin(),
                new AiExportService.DownloadRequest(req, List.of(999999999L), null)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void exportsSingleAndMultiBatchZipWithExactHashesAndLatestRevision() throws Exception {
        // Synthetic isolated academic setup (session 2097)
        jdbc.update("INSERT INTO academic_sections (session_year, semester, branch, year_level, section_name) VALUES (2097, 2, 'CSE', 'E1', 'CSE-01')");
        jdbc.update("INSERT INTO academic_sections (session_year, semester, branch, year_level, section_name) VALUES (2097, 1, 'MTECH', 'PG1', 'MT-01')");
        Long sec1 = jdbc.queryForObject("SELECT id FROM academic_sections WHERE session_year=2097 AND semester=2 AND branch='CSE'", Long.class);
        Long sec2 = jdbc.queryForObject("SELECT id FROM academic_sections WHERE session_year=2097 AND semester=1 AND branch='MTECH'", Long.class);

        jdbc.update("INSERT INTO academic_lab_courses (session_year, semester, branch, lab_name) VALUES (2097, 2, 'CSE', 'Data Structures Lab (26CS1282)')");
        jdbc.update("INSERT INTO academic_lab_courses (session_year, semester, branch, lab_name) VALUES (2097, 1, 'MTECH', 'Python ADS Lab')");
        Long c1 = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2097 AND semester=2 AND branch='CSE'", Long.class);
        Long c2 = jdbc.queryForObject("SELECT id FROM academic_lab_courses WHERE session_year=2097 AND semester=1 AND branch='MTECH'", Long.class);

        jdbc.update("INSERT INTO academic_labs (section_id, course_id) VALUES (?, ?), (?, ?)", sec1, c1, sec2, c2);
        Long l1 = jdbc.queryForObject("SELECT id FROM academic_labs WHERE section_id=? AND course_id=?", Long.class, sec1, c1);
        Long l2 = jdbc.queryForObject("SELECT id FROM academic_labs WHERE section_id=? AND course_id=?", Long.class, sec2, c2);

        jdbc.update("INSERT INTO academic_work (lab_id, week_number, title, instructions, require_code, require_pdf, allow_late, published_ms, version) VALUES (?, 1, 'Arrays', 'Solve all', 1, 1, 1, 1000, 1)", l1);
        jdbc.update("INSERT INTO academic_work (lab_id, week_number, title, instructions, require_code, require_pdf, allow_late, published_ms, version) VALUES (?, 1, 'Trees', 'Implement BST', 1, 1, 1, 1000, 1)", l2);
        Long w1 = jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=? AND week_number=1", Long.class, l1);
        Long w2 = jdbc.queryForObject("SELECT id FROM academic_work WHERE lab_id=? AND week_number=1", Long.class, l2);

        // Attach manual to w1 only
        byte[] manualBytes = "%PDF-1.4 synthetic manual".getBytes(StandardCharsets.UTF_8);
        String manualKey = "test-ai-export/manual-" + w1 + ".pdf";
        storageService.storeFile(new ByteArrayInputStream(manualBytes), manualKey, "application/pdf", manualBytes.length);
        jdbc.update("INSERT INTO academic_work_resources (work_id, display_name, original_filename, resource_type, storage_key, mime_type, file_size, display_order) VALUES (?, 'Manual', 'ds_manual.pdf', 'LAB_MANUAL', ?, 'application/pdf', ?, 1)", w1, manualKey, manualBytes.length);

        // Same synthetic student S999001 in both works; S999002 missing in w1
        jdbc.update("INSERT INTO student_roster (student_id, name, email, branch, academic_year, section) VALUES ('S999001', 'Synthetic One', 's999001@rguktn.ac.in', 'CSE', 'E1', 'CSE-01')");
        jdbc.update("INSERT INTO student_roster (student_id, name, email, branch, academic_year, section) VALUES ('S999002', 'Synthetic Two', 's999002@rguktn.ac.in', 'CSE', 'E1', 'CSE-01')");
        jdbc.update("INSERT INTO student_roster (student_id, name, email, branch, academic_year, section) VALUES ('S999003', 'Synthetic Three', 's999003@rguktn.ac.in', 'CSE', 'E1', 'CSE-01')");
        jdbc.update("INSERT INTO academic_enrollments (session_year, semester, student_id, section_id) VALUES (2097, 2, 'S999001', ?), (2097, 2, 'S999002', ?), (2097, 1, 'S999001', ?)", sec1, sec1, sec2);
        // S999003 was assigned this week but has left the class without handing anything in, so it is not exported.
        jdbc.update("INSERT INTO academic_work_audience (work_id, student_id) VALUES (?, 'S999001'), (?, 'S999002'), (?, 'S999001'), (?, 'S999003')", w1, w1, w2, w1);

        // Old revision 1 (must NOT be merged!)
        jdbc.update("INSERT INTO academic_handins (work_id, student_id, revision, submitted_ms, late) VALUES (?, 'S999001', 1, 2000, 0)", w1);
        Long h1Old = jdbc.queryForObject("SELECT id FROM academic_handins WHERE work_id=? AND student_id='S999001' AND revision=1", Long.class, w1);
        byte[] oldCode = "/* old rev */".getBytes(StandardCharsets.UTF_8);
        storageService.storeFile(new ByteArrayInputStream(oldCode), "test-ai-export/old.c", "text/x-c", oldCode.length);
        jdbc.update("INSERT INTO academic_handin_files (handin_id, storage_key, filename) VALUES (?, 'test-ai-export/old.c', 'old.c')", h1Old);

        // Latest revision 2 (late, with code + 2 PDFs)
        jdbc.update("INSERT INTO academic_handins (work_id, student_id, revision, submitted_ms, late) VALUES (?, 'S999001', 2, 3000, 1)", w1);
        Long h1New = jdbc.queryForObject("SELECT id FROM academic_handins WHERE work_id=? AND student_id='S999001' AND revision=2", Long.class, w1);
        byte[] newCode = "int main(){return 0;}".getBytes(StandardCharsets.UTF_8);
        byte[] pdf1 = "%PDF-1.4 part1".getBytes(StandardCharsets.UTF_8);
        byte[] pdf2 = "%PDF-1.4 part2".getBytes(StandardCharsets.UTF_8);
        storageService.storeFile(new ByteArrayInputStream(newCode), "test-ai-export/main.c", "text/x-c", newCode.length);
        storageService.storeFile(new ByteArrayInputStream(pdf1), "test-ai-export/p1.pdf", "application/pdf", pdf1.length);
        storageService.storeFile(new ByteArrayInputStream(pdf2), "test-ai-export/p2.pdf", "application/pdf", pdf2.length);
        jdbc.update("INSERT INTO academic_handin_files (handin_id, storage_key, filename) VALUES (?, 'test-ai-export/main.c', '../evil/main.c')", h1New);
        jdbc.update("INSERT INTO academic_handin_files (handin_id, storage_key, filename) VALUES (?, 'test-ai-export/p1.pdf', 'r1.pdf')", h1New);
        jdbc.update("INSERT INTO academic_handin_files (handin_id, storage_key, filename) VALUES (?, 'test-ai-export/p2.pdf', 'r2.pdf')", h1New);

        // Preview & verify stale detection
        var filters = new AiExportService.FilterRequest(List.of(2097), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), "", List.of());
        Map<String, Object> prev = aiExportService.preview(admin(), new AiExportService.PreviewRequest(filters, List.of()));
        @SuppressWarnings("unchecked") Map<String, Object> totals = (Map<String, Object>) prev.get("totals");
        assertThat(totals.get("batchCount")).isEqualTo(2);
        assertThat(totals.get("distinctStudents")).isEqualTo(2);
        assertThat(totals.get("studentAssignments")).isEqualTo(3L);
        String snapHash = (String) prev.get("snapshotHash");

        assertThatThrownBy(() -> aiExportService.prepareDownload(admin(),
                new AiExportService.DownloadRequest(filters, List.of(w1, w2), "bad-hash")))
                .isInstanceOf(AiExportService.StaleExportException.class);

        // Download multi-batch ZIP & verify contents + hashes + no emails/traversal
        var desc = aiExportService.prepareDownload(admin(),
                new AiExportService.DownloadRequest(filters, List.of(w1, w2), snapHash));
        assertThat(desc.filename()).contains("2batches.zip");

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        aiExportService.streamZip(desc.snapshot(), baos);
        Map<String, byte[]> entries = unzip(baos.toByteArray());

        // A file that cannot be read must break the export, never shorten it to an archive that still opens.
        storageService.deleteFile("test-ai-export/p2.pdf");
        ByteArrayOutputStream broken = new ByteArrayOutputStream();
        assertThatThrownBy(() -> aiExportService.streamZip(desc.snapshot(), broken)).isInstanceOf(java.io.IOException.class);
        assertThat(broken.toString(StandardCharsets.ISO_8859_1)).startsWith("PK").doesNotContain("PK\5\6").doesNotContain("PK\1\2");

        assertThat(entries).containsKey("manifest.json");
        for (String name : entries.keySet()) {
            assertThat(name).doesNotContain("..").doesNotStartWith("/");
        }

        JsonNode manifest = objectMapper.readTree(entries.get("manifest.json"));
        assertThat(manifest.get("schema_version").asText()).isEqualTo("2.0");
        assertThat(manifest.get("batch_count").asInt()).isEqualTo(2);

        String expectedCodeSha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(newCode));
        boolean verifiedCodeHash = false;
        for (JsonNode b : manifest.get("batches")) {
            String bp = b.get("batch_path").asText();
            assertThat(entries).containsKey(bp);
            JsonNode batchJson = objectMapper.readTree(entries.get(bp));
            String batchDir = bp.substring(0, bp.lastIndexOf('/'));
            for (JsonNode s : batchJson.get("students")) {
                String mp = batchDir + "/" + s.get("metadata_path").asText();
                assertThat(entries).containsKey(mp);
                String metaText = new String(entries.get(mp), StandardCharsets.UTF_8);
                assertThat(metaText).doesNotContain("@rguktn.ac.in").doesNotContain("old.c");
                JsonNode meta = objectMapper.readTree(metaText);
                if (meta.get("work_id").asLong() == w1 && "S999001".equals(meta.get("student_id").asText())) {
                    assertThat(meta.get("revision").asInt()).isEqualTo(2);
                    assertThat(meta.get("late").asBoolean()).isTrue();
                    assertThat(meta.get("report_files")).hasSize(2);
                    assertThat(meta.get("code_files").get(0).get("sha256").asText()).isEqualTo(expectedCodeSha);
                    verifiedCodeHash = true;
                }
            }
        }
        assertThat(verifiedCodeHash).isTrue();
    }

    private Map<String, byte[]> unzip(byte[] zipBytes) throws Exception {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                out.put(e.getName(), zis.readAllBytes());
            }
        }
        return out;
    }
}
