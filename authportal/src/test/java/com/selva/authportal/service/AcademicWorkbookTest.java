package com.selva.authportal.service;

import com.selva.authportal.model.Role;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AcademicWorkbookTest {
    @Test
    void confirmedImportSkipsInvalidRowsAndAllowsAValidLaterRowForTheSameStudent() throws IOException {
        var jdbc = mock(NamedParameterJdbcTemplate.class);
        var emails = mock(EmailRoleResolver.class);
        when(emails.resolveOAuthRole(anyString())).thenReturn(Role.STUDENT);
        when(jdbc.queryForObject(contains("SELECT s.id FROM academic_sections"), anyMap(), eq(Long.class))).thenReturn(1L);
        var service = new AcademicAdminService(jdbc, emails);
        var target = new AcademicAdminService.ImportTarget(2026, 2, "");
        var file = workbook("<worksheet><sheetData>"
                + excelRow("Student ID", "Name", "Email", "Branch", "Year", "Section")
                + excelRow("N240001", "Invalid row", "bad@example.test", "CSE", "E1", "1")
                + excelRow("N240001", "Valid row", "n240001@rguktn.ac.in", "CSE", "E1", "1")
                + "</sheetData></worksheet>");
        var preview = service.preview(target, file, "", "");
        assertThat(preview.additions()).isEqualTo(1);
        assertThat(preview.invalid()).isEqualTo(1);

        var result = service.apply(target, file, "", "", preview.fingerprint());
        assertThat(result.rows()).extracting(AcademicAdminService.ImportRow::action).containsExactly("Invalid", "Add");
        verify(jdbc).update(contains("INSERT INTO student_roster"), eq(Map.of(
                "id", "N240001", "name", "Valid row", "email", "n240001@rguktn.ac.in",
                "branch", "CSE", "year", "E1", "section", "1")));
    }

    @Test
    void importsCampusRosterLayoutsAndIgnoresRoomLabelsAndDuplicateTabs() throws IOException {
        var emails = mock(EmailRoleResolver.class);
        when(emails.resolveOAuthRole(anyString())).thenReturn(Role.STUDENT);
        var service = new AcademicAdminService(mock(NamedParameterJdbcTemplate.class), emails);
        var target = new AcademicAdminService.ImportTarget(2026, 2, "");
        var layouts = List.of(
                new Layout("Sheet1", new String[]{"S.No", "ID", "Name of the Student", "Gender", "Calss Code", "Section"},
                        new String[]{"1", "N240001", "Synthetic Student", "F", "E1 AIML1", "AB2-F7"},
                        "CSE AI & ML", "E1", "1"),
                new Layout("Total list", new String[]{"ID.No", "ID", "Name of the Student", "Gender", "Section", "Class code"},
                        new String[]{"1", "N240001", "Synthetic Student", "F", "E1CSE5", "AB2-F6"},
                        "CSE", "E1", "5"),
                new Layout("Total List", new String[]{"Rank", "ID number", "Name", "Branch"},
                        new String[]{"1", "N240001", "Synthetic Student", "CSE", "E2CSE3", "AB2-T3"},
                        "CSE", "E2", "3"),
                new Layout("Sheet1", new String[]{"S. No", "ID number", "Name", "Branch"},
                        new String[]{"1", "N240001", "Synthetic Student", "AI&amp;ML", "E2AI&amp;ML1", "AB2-T10"},
                        "CSE AI & ML", "E2", "1"),
                new Layout("Total Lcass List", new String[]{"S.No.", "ID No.", "Name", "Year", "Sem", "AY", "Class", "Room No"},
                        new String[]{"1", "N240001", "Synthetic Student", "E3", "Sem2", "2025-2026", "E3CSE6", "AB2-F10"},
                        "CSE", "E3", "6"),
                new Layout("Total Students List", new String[]{"S.No", "ID Num", "Name of the Student", "Section", "Section"},
                        new String[]{"1", "N240001", "Synthetic Student", "CSE-01", "AB3-T9"},
                        "CSE", "E4", "1"));

        for (Layout layout : layouts) {
            String row = excelRow(layout.data());
            String extra = "<c t=\"str\"><f>cached email formula</f><v>N240001@rguktn.ac.in</v></c>";
            if ("E4".equals(layout.year())) extra += "<c t=\"inlineStr\"><is><t>E4 CSE-01</t></is></c>";
            String sheet = "<worksheet><sheetData>" + excelRow(layout.headers())
                    + row.replace("</row>", extra + "</row>") + "</sheetData></worksheet>";
            var result = service.preview(target, workbook(layout.sheet(), sheet), "", "");
            assertThat(result.invalid()).as(layout.sheet()).isZero();
            assertThat(result.rows()).hasSize(1);
            var student = result.rows().getFirst();
            assertThat(student.studentId()).isEqualTo("N240001");
            assertThat(student.email()).isEqualTo("n240001@rguktn.ac.in");
            assertThat(student.branch()).isEqualTo(layout.branch());
            assertThat(student.year()).isEqualTo(layout.year());
            assertThat(student.section()).isEqualTo(layout.section());
            assertThat(result.sheet()).isEqualTo(layout.sheet());
            if ("E3".equals(layout.year())) assertThat(result.sessionWarning()).contains("2025-2026", "2026-2027");
        }
    }

    private record Layout(String sheet, String[] headers, String[] data, String branch, String year, String section) {}
    @Test
    void rosterUploadAcceptsMultipleBranchesAndBranchUploadChecksItsScope() throws IOException {
        var emails = mock(EmailRoleResolver.class);
        when(emails.resolveOAuthRole(anyString())).thenReturn(Role.STUDENT);
        var service = new AcademicAdminService(mock(NamedParameterJdbcTemplate.class), emails);
        var file = workbook("<worksheet><sheetData>"
                + excelRow("Student ID", "Name", "Email", "Branch", "Year", "Section")
                + excelRow("N240001", "First student", "n240001@rguktn.ac.in", "CSE", "E2", "1")
                + excelRow("N240002", "Second student", "n240002@rguktn.ac.in", "ME", "E2", "2")
                + "</sheetData></worksheet>");

        var allBranches = service.preview(new AcademicAdminService.ImportTarget(2026, 2, ""), file, "", "");
        assertThat(allBranches.additions()).isEqualTo(2);
        assertThat(allBranches.rows()).extracting(AcademicAdminService.ImportRow::branch).containsExactly("CSE", "MECH");
        var oneBranch = service.preview(new AcademicAdminService.ImportTarget(2026, 2, "CSE"), file, "", "");
        assertThat(oneBranch.invalid()).isEqualTo(1);
        assertThat(oneBranch.rows().getLast().error()).contains("selected branch");
        assertThatThrownBy(() -> service.apply(new AcademicAdminService.ImportTarget(2026, 1, ""), file, "", "",
                allBranches.fingerprint())).hasMessageContaining("Preview the import again");
    }

    @Test
    void followsTheStudentsSheetRelationshipAndReadsSparseColumns() throws IOException {
        var workbook = workbook("""
                <worksheet><sheetData>
                  <row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" t="inlineStr"><is><t>Name</t></is></c></row>
                  <row r="3"><c r="A3" t="inlineStr"><is><t>N240001</t></is></c>
                    <c r="C3" t="inlineStr"><is><r><t>Example </t></r><r><t>Student</t></r></is></c>
                    <c r="F3"><f>1+1</f><v>2</v></c>
                  </row>
                </sheetData></worksheet>
                """);
        var rows = AcademicWorkbook.read(workbook);
        assertThat(rows).hasSize(2);
        assertThat(rows.getFirst().cells()).containsExactlyInAnyOrderEntriesOf(Map.of(0, "Student ID", 2, "Name"));
        assertThat(rows.getLast().number()).isEqualTo(3);
        assertThat(rows.getLast().cells()).containsExactlyInAnyOrderEntriesOf(Map.of(0, "N240001", 2, "Example Student"));
    }

    @Test
    void rejectsDocumentTypeDeclarationsInWorkbookParts() throws IOException {
        assertThatThrownBy(() -> AcademicWorkbook.read(workbook("<!DOCTYPE worksheet><worksheet/>")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private MockMultipartFile workbook(String sheet) throws IOException {
        return workbook("Students", sheet);
    }

    private MockMultipartFile workbook(String name, String sheet) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            Map<String, String> parts = Map.of(
                    "xl/workbook.xml", """
                            <workbook xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                              <sheets>%s</sheets>
                            </workbook>
                            """.formatted(name.equals("Sheet1")
                            ? "<sheet name=\"Sheet1\" r:id=\"rId2\"/><sheet name=\"Attendance\" r:id=\"rId1\"/>"
                            : "<sheet name=\"CSE1\" r:id=\"rId1\"/><sheet name=\"" + name + "\" r:id=\"rId2\"/>"),
                    "xl/_rels/workbook.xml.rels", """
                            <Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/>
                              <Relationship Id="rId2" Target="/xl/worksheets/sheet2.xml"/></Relationships>
                            """,
                    "xl/sharedStrings.xml", "<sst><si><t>Student ID</t></si></sst>",
                    "xl/worksheets/sheet1.xml", "<worksheet><sheetData/></worksheet>",
                    "xl/worksheets/sheet2.xml", sheet);
            for (var part : parts.entrySet()) {
                zip.putNextEntry(new ZipEntry(part.getKey()));
                zip.write(part.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new MockMultipartFile("workbook", "roster.xlsx", "application/octet-stream", output.toByteArray());
    }

    private static String excelRow(String... cells) {
        var row = new StringBuilder("<row>");
        for (String cell : cells) row.append("<c t=\"inlineStr\"><is><t>").append(cell).append("</t></is></c>");
        return row.append("</row>").toString();
    }
}
