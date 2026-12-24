package com.selva.authportal.service;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileFormatRegistryTest {

    private final FileFormatRegistry registry = new FileFormatRegistry();

    private static final byte[] OLE2_MAGIC = new byte[]{
            (byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1,
            0x00, 0x00, 0x00, 0x00
    };

    private static byte[] zipBytes(String... entryNames) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zos = new ZipOutputStream(out)) {
            for (String name : entryNames) {
                zos.putNextEntry(new ZipEntry(name));
                zos.write("ok".getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        }
        return out.toByteArray();
    }

    @Test
    void acceptsAllSupportedFormatsWithValidSignatures() throws Exception {
        String validNotebook = "{\"nbformat\":4,\"nbformat_minor\":5,\"metadata\":{},\"cells\":[]}";
        byte[] validOoxml = zipBytes("[Content_Types].xml", "word/document.xml");
        byte[] validZip = zipBytes("main.c", "README.md");

        var files = new MockMultipartFile[]{
                new MockMultipartFile("f", "main.c", "text/x-c", "int main(){return 0;}".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "util.h", "text/plain", "#pragma once".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "app.cpp", "text/x-c++src", "int main(){}".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "app.hpp", "text/plain", "#pragma once".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "Main.java", "text/x-java-source", "class Main{}".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "script.py", "text/x-python", "print('hi')".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "index.js", "application/javascript", "console.log(1);".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "app.ts", "text/typescript", "const x: number = 1;".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "lab.ipynb", "application/json", validNotebook.getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "report.pdf", "application/pdf", "%PDF-1.4\n%test".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "notes.doc", "application/msword", OLE2_MAGIC),
                new MockMultipartFile("f", "notes.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", validOoxml),
                new MockMultipartFile("f", "readme.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "guide.md", "text/markdown", "# Guide".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "slides.ppt", "application/vnd.ms-powerpoint", OLE2_MAGIC),
                new MockMultipartFile("f", "slides.pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", validOoxml),
                new MockMultipartFile("f", "sheet.xls", "application/vnd.ms-excel", OLE2_MAGIC),
                new MockMultipartFile("f", "sheet.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", validOoxml),
                new MockMultipartFile("f", "data.csv", "text/csv", "a,b\n1,2".getBytes(StandardCharsets.UTF_8)),
                new MockMultipartFile("f", "bundle.zip", "application/zip", validZip)
        };

        for (var f : files) {
            var spec = registry.validateFile(f, f.getOriginalFilename());
            assertThat(spec).isNotNull();
        }
        assertThat(registry.resolveEvaluatorKey("main.c")).isEqualTo("c");
        assertThat(registry.resolveEvaluatorKey("Main.java")).isEqualTo("java");
        assertThat(registry.resolveEvaluatorKey("script.py")).isEqualTo("python");
        assertThat(registry.resolveEvaluatorKey("lab.ipynb")).isEqualTo("notebook");
        assertThat(registry.resolveEvaluatorKey("report.pdf")).isEqualTo("none");
        assertThat(registry.resolveCategory("slides.pptx")).isEqualTo("PRESENTATION");
        assertThat(registry.resolveCategory("data.csv")).isEqualTo("SPREADSHEET");
    }

    @Test
    void rejectsUnsupportedExtensionsAndMacroOfficeFiles() {
        var exe = new MockMultipartFile("f", "malware.exe", "application/octet-stream", "MZ\u0090\u0000".getBytes(StandardCharsets.ISO_8859_1));
        var docm = new MockMultipartFile("f", "macro.docm", "application/octet-stream", "PK\u0003\u0004".getBytes(StandardCharsets.ISO_8859_1));
        assertThatThrownBy(() -> registry.validateFile(exe, "malware.exe"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported submission file type");
        assertThatThrownBy(() -> registry.validateFile(docm, "macro.docm"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported submission file type");
    }

    @Test
    void rejectsDisguisedExecutablesMimeMismatchAndInvalidSignatures() throws Exception {
        byte[] elf = new byte[]{0x7F, 'E', 'L', 'F', 0x02, 0x01, 0x01, 0x00};
        byte[] mz = new byte[]{'M', 'Z', (byte) 0x90, 0x00, 0x03, 0x00};
        var elfAsC = new MockMultipartFile("f", "main.c", "text/plain", elf);
        var mzAsPdf = new MockMultipartFile("f", "report.pdf", "application/pdf", mz);
        var fakePdf = new MockMultipartFile("f", "report.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8));
        var badMime = new MockMultipartFile("f", "report.pdf", "image/png", "%PDF-1.4\n".getBytes(StandardCharsets.UTF_8));
        var badNotebook = new MockMultipartFile("f", "bad.ipynb", "application/json", "{\"hello\":\"world\"}".getBytes(StandardCharsets.UTF_8));
        var badDocx = new MockMultipartFile("f", "fake.docx", "application/zip", zipBytes("random.txt"));
        var zipSlip = new MockMultipartFile("f", "evil.zip", "application/zip", zipBytes("../../etc/passwd"));

        assertThatThrownBy(() -> registry.validateFile(elfAsC, "main.c"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Executable");
        assertThatThrownBy(() -> registry.validateFile(mzAsPdf, "report.pdf"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Executable");
        assertThatThrownBy(() -> registry.validateFile(fakePdf, "report.pdf"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("PDF signature");
        assertThatThrownBy(() -> registry.validateFile(badMime, "report.pdf"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("MIME type");
        assertThatThrownBy(() -> registry.validateFile(badNotebook, "bad.ipynb"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Jupyter Notebook");
        assertThatThrownBy(() -> registry.validateFile(badDocx, "fake.docx"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("OOXML");
        assertThatThrownBy(() -> registry.validateFile(zipSlip, "evil.zip"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("unsafe path");
    }

    @Test
    void exposesPublicUploadConfigWithAllCategories() {
        var cfg = registry.toConfigResponse();
        assertThat(cfg).containsKeys("maxFilesPerSubmission", "maxFileSizeBytes", "formats", "categories", "allExtensions");
        @SuppressWarnings("unchecked")
        var allExts = (java.util.List<String>) cfg.get("allExtensions");
        assertThat(allExts).contains(".c", ".cpp", ".h", ".hpp", ".java", ".py", ".js", ".ts", ".ipynb",
                ".pdf", ".doc", ".docx", ".txt", ".md", ".ppt", ".pptx", ".xls", ".xlsx", ".csv", ".zip");
    }
}
