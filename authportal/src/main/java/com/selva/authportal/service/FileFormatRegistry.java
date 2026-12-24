package com.selva.authportal.service;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Centralized, extensible registry for all supported academic submission file formats.
 * Single source of truth for validation, MIME type resolution, preview capability, and evaluator routing.
 *
 * Adding a new format requires only adding one FormatSpec entry in DEFAULT_FORMATS.
 */
@Component
public class FileFormatRegistry {

    public enum Category {
        PROGRAMMING,
        NOTEBOOK,
        DOCUMENT,
        PRESENTATION,
        SPREADSHEET,
        ARCHIVE
    }

    public enum ValidationStrategy {
        TEXT,
        PDF_MAGIC,
        JSON_NOTEBOOK,
        OLE2_MAGIC,
        OOXML_ZIP,
        ZIP_ARCHIVE
    }

    public record FormatSpec(
            String extension,
            Category category,
            String mimeType,
            long maxBytes,
            ValidationStrategy validationStrategy,
            boolean previewable,
            String evaluatorKey,
            List<String> acceptedMimeTypes
    ) {
        public Map<String, Object> toPublicDto() {
            var dto = new LinkedHashMap<String, Object>();
            dto.put("extension", extension);
            dto.put("category", category.name());
            dto.put("mimeType", mimeType);
            dto.put("maxBytes", maxBytes);
            dto.put("previewable", previewable);
            dto.put("evaluatorKey", evaluatorKey);
            return dto;
        }
    }

    public static final long DEFAULT_MAX_BYTES = 20L * 1024 * 1024;
    public static final int MAX_HANDIN_FILES = 20;
    private static final int MAX_ZIP_ENTRIES = 500;
    private static final Pattern JSON_CELLS_KEY = Pattern.compile("\"cells\"\\s*:");
    private static final Pattern JSON_NBFORMAT_KEY = Pattern.compile("\"nbformat\"\\s*:");

    private static final List<FormatSpec> DEFAULT_FORMATS = List.of(
            // Programming
            text(".c", Category.PROGRAMMING, "text/x-c", "c", List.of("text/x-c", "text/x-csrc", "text/plain")),
            text(".h", Category.PROGRAMMING, "text/x-c-header", "c", List.of("text/x-c-header", "text/x-chdr", "text/plain")),
            text(".cpp", Category.PROGRAMMING, "text/x-c++src", "cpp", List.of("text/x-c++src", "text/x-c++", "text/plain")),
            text(".hpp", Category.PROGRAMMING, "text/x-c++hdr", "cpp", List.of("text/x-c++hdr", "text/plain")),
            text(".cc", Category.PROGRAMMING, "text/x-c++src", "cpp", List.of("text/x-c++src", "text/plain")),
            text(".java", Category.PROGRAMMING, "text/x-java-source", "java", List.of("text/x-java-source", "text/x-java", "text/plain")),
            text(".py", Category.PROGRAMMING, "text/x-python", "python", List.of("text/x-python", "text/x-python3", "application/x-python-code", "text/plain")),
            text(".js", Category.PROGRAMMING, "application/javascript", "javascript", List.of("application/javascript", "text/javascript", "text/plain")),
            text(".jsx", Category.PROGRAMMING, "text/jsx", "javascript", List.of("text/jsx", "text/javascript", "application/javascript", "text/plain")),
            text(".ts", Category.PROGRAMMING, "text/typescript", "typescript", List.of("text/typescript", "application/typescript", "video/mp2t", "text/plain")),
            text(".tsx", Category.PROGRAMMING, "text/tsx", "typescript", List.of("text/tsx", "text/typescript", "text/plain")),
            text(".html", Category.PROGRAMMING, "text/html", "none", List.of("text/html", "text/plain")),
            text(".css", Category.PROGRAMMING, "text/css", "none", List.of("text/css", "text/plain")),
            text(".sql", Category.PROGRAMMING, "application/sql", "sql", List.of("application/sql", "text/x-sql", "text/plain")),

            // Notebooks
            new FormatSpec(".ipynb", Category.NOTEBOOK, "application/x-ipynb+json", DEFAULT_MAX_BYTES,
                    ValidationStrategy.JSON_NOTEBOOK, true, "notebook",
                    List.of("application/x-ipynb+json", "application/json", "text/plain")),

            // Documents
            new FormatSpec(".pdf", Category.DOCUMENT, "application/pdf", DEFAULT_MAX_BYTES,
                    ValidationStrategy.PDF_MAGIC, true, "none",
                    List.of("application/pdf")),
            new FormatSpec(".doc", Category.DOCUMENT, "application/msword", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OLE2_MAGIC, false, "none",
                    List.of("application/msword")),
            new FormatSpec(".docx", Category.DOCUMENT, "application/vnd.openxmlformats-officedocument.wordprocessingml.document", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OOXML_ZIP, false, "none",
                    List.of("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/zip")),
            text(".txt", Category.DOCUMENT, "text/plain", "none", List.of("text/plain")),
            text(".md", Category.DOCUMENT, "text/markdown", "none", List.of("text/markdown", "text/x-markdown", "text/plain")),

            // Presentations
            new FormatSpec(".ppt", Category.PRESENTATION, "application/vnd.ms-powerpoint", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OLE2_MAGIC, false, "none",
                    List.of("application/vnd.ms-powerpoint")),
            new FormatSpec(".pptx", Category.PRESENTATION, "application/vnd.openxmlformats-officedocument.presentationml.presentation", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OOXML_ZIP, false, "none",
                    List.of("application/vnd.openxmlformats-officedocument.presentationml.presentation", "application/zip")),

            // Spreadsheets
            new FormatSpec(".xls", Category.SPREADSHEET, "application/vnd.ms-excel", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OLE2_MAGIC, false, "none",
                    List.of("application/vnd.ms-excel")),
            new FormatSpec(".xlsx", Category.SPREADSHEET, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", DEFAULT_MAX_BYTES,
                    ValidationStrategy.OOXML_ZIP, false, "none",
                    List.of("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/zip")),
            text(".csv", Category.SPREADSHEET, "text/csv", "none", List.of("text/csv", "application/vnd.ms-excel", "text/plain")),

            // Archives
            new FormatSpec(".zip", Category.ARCHIVE, "application/zip", DEFAULT_MAX_BYTES,
                    ValidationStrategy.ZIP_ARCHIVE, false, "none",
                    List.of("application/zip", "application/x-zip-compressed"))
    );

    private static final Map<String, FormatSpec> BY_EXTENSION;

    static {
        var map = new LinkedHashMap<String, FormatSpec>();
        for (FormatSpec spec : DEFAULT_FORMATS) {
            map.put(spec.extension(), spec);
        }
        BY_EXTENSION = Collections.unmodifiableMap(map);
    }

    private static FormatSpec text(String ext, Category cat, String mime, String evaluatorKey, List<String> accepted) {
        return new FormatSpec(ext, cat, mime, DEFAULT_MAX_BYTES, ValidationStrategy.TEXT, true, evaluatorKey, accepted);
    }

    public Collection<FormatSpec> getAllFormats() {
        return BY_EXTENSION.values();
    }

    public Optional<FormatSpec> findByFilename(String filename) {
        String ext = extractExtension(filename);
        return ext.isEmpty() ? Optional.empty() : Optional.ofNullable(BY_EXTENSION.get(ext));
    }

    public Optional<FormatSpec> findByExtension(String ext) {
        if (ext == null || ext.isBlank()) return Optional.empty();
        String norm = ext.trim().toLowerCase(Locale.ROOT);
        if (!norm.startsWith(".")) norm = "." + norm;
        return Optional.ofNullable(BY_EXTENSION.get(norm));
    }

    public String extractExtension(String filename) {
        if (filename == null) return "";
        String clean = filename.replace('\\', '/');
        int slash = clean.lastIndexOf('/');
        String base = slash >= 0 ? clean.substring(slash + 1) : clean;
        int dot = base.lastIndexOf('.');
        return dot >= 0 && dot < base.length() - 1 ? base.substring(dot).toLowerCase(Locale.ROOT) : "";
    }

    public String resolveMimeType(String filename) {
        return findByFilename(filename).map(FormatSpec::mimeType).orElse("application/octet-stream");
    }

    public String resolveCategory(String filename) {
        return findByFilename(filename).map(f -> f.category().name()).orElse("OTHER");
    }

    public String resolveEvaluatorKey(String filename) {
        return findByFilename(filename).map(FormatSpec::evaluatorKey).orElse("none");
    }

    public boolean isCodeOrNotebook(String filename) {
        return findByFilename(filename)
                .map(f -> f.category() == Category.PROGRAMMING
                        || f.category() == Category.NOTEBOOK
                        || f.category() == Category.ARCHIVE)
                .orElse(false);
    }

    public boolean isDocumentLike(String filename) {
        return findByFilename(filename)
                .map(f -> f.category() == Category.DOCUMENT
                        || f.category() == Category.PRESENTATION
                        || f.category() == Category.SPREADSHEET)
                .orElse(false);
    }

    public boolean isPdf(String filename) {
        return ".pdf".equals(extractExtension(filename));
    }

    public Map<String, Object> toConfigResponse() {
        var groups = new LinkedHashMap<String, List<String>>();
        for (FormatSpec spec : DEFAULT_FORMATS) {
            groups.computeIfAbsent(spec.category().name(), k -> new ArrayList<>()).add(spec.extension());
        }
        var response = new LinkedHashMap<String, Object>();
        response.put("maxFilesPerSubmission", MAX_HANDIN_FILES);
        response.put("maxFileSizeBytes", DEFAULT_MAX_BYTES);
        response.put("formats", DEFAULT_FORMATS.stream().map(FormatSpec::toPublicDto).toList());
        response.put("categories", groups);
        response.put("allExtensions", DEFAULT_FORMATS.stream().map(FormatSpec::extension).toList());
        return response;
    }

    /**
     * Validates a single uploaded student file against extension allow-list, size,
     * declared MIME type (allowing browser application/octet-stream fallback), executable signatures,
     * and format-specific content signatures.
     */
    public FormatSpec validateFile(MultipartFile file, String safeFilename) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Each submitted file must be non-empty.");
        }
        String ext = extractExtension(safeFilename);
        FormatSpec spec = BY_EXTENSION.get(ext);
        if (spec == null) {
            throw new IllegalArgumentException("Unsupported submission file type: " + (ext.isEmpty() ? safeFilename : ext));
        }
        if (file.getSize() > spec.maxBytes()) {
            throw new IllegalArgumentException(
                    safeFilename + " exceeds the maximum size limit of " + (spec.maxBytes() / (1024 * 1024)) + " MB.");
        }

        validateDeclaredMime(file.getContentType(), spec, safeFilename);
        validateSignature(file, spec, safeFilename);
        return spec;
    }

    private static void validateDeclaredMime(String contentType, FormatSpec spec, String safeFilename) {
        if (contentType == null || contentType.isBlank()) return;
        String baseMime = contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        if (baseMime.isEmpty() || "application/octet-stream".equals(baseMime)) {
            // Many browsers send application/octet-stream for .c/.ipynb/.ts/.md; rely on signature validation
            return;
        }
        if (!spec.acceptedMimeTypes().contains(baseMime)) {
            throw new IllegalArgumentException(
                    "File MIME type '" + baseMime + "' does not match extension " + spec.extension() + " for " + safeFilename + ".");
        }
    }

    private static void validateSignature(MultipartFile file, FormatSpec spec, String safeFilename) throws IOException {
        byte[] head;
        try (InputStream in = file.getInputStream()) {
            head = in.readNBytes(16);
        }
        rejectExecutables(head, safeFilename);

        switch (spec.validationStrategy()) {
            case PDF_MAGIC -> {
                if (head.length < 5 || head[0] != '%' || head[1] != 'P' || head[2] != 'D' || head[3] != 'F' || head[4] != '-') {
                    throw new IllegalArgumentException("Uploaded PDF file '" + safeFilename + "' must have a valid PDF signature.");
                }
            }
            case OLE2_MAGIC -> {
                boolean isOle2 = head.length >= 8
                        && (head[0] & 0xFF) == 0xD0 && (head[1] & 0xFF) == 0xCF
                        && (head[2] & 0xFF) == 0x11 && (head[3] & 0xFF) == 0xE0
                        && (head[4] & 0xFF) == 0xA1 && (head[5] & 0xFF) == 0xB1
                        && (head[6] & 0xFF) == 0x1A && (head[7] & 0xFF) == 0xE1;
                if (!isOle2) {
                    throw new IllegalArgumentException("Uploaded Office file '" + safeFilename + "' does not match a valid " + spec.extension() + " document signature.");
                }
            }
            case OOXML_ZIP -> {
                if (head.length < 4 || head[0] != 'P' || head[1] != 'K') {
                    throw new IllegalArgumentException("Uploaded Office file '" + safeFilename + "' must be a valid " + spec.extension() + " archive.");
                }
                validateOoxmlZipSafety(file, safeFilename);
            }
            case ZIP_ARCHIVE -> {
                if (head.length < 2 || head[0] != 'P' || head[1] != 'K') {
                    throw new IllegalArgumentException("Uploaded ZIP file '" + safeFilename + "' must be a valid ZIP archive.");
                }
                validateZipSafety(file, safeFilename);
            }
            case JSON_NOTEBOOK -> validateNotebookJson(file, safeFilename);
            case TEXT -> validateTextNotBinary(head, safeFilename);
        }
    }

    private static void rejectExecutables(byte[] head, String safeFilename) {
        if (head.length >= 2 && head[0] == 'M' && head[1] == 'Z') {
            throw new IllegalArgumentException("Executable files are not allowed: " + safeFilename);
        }
        if (head.length >= 4 && head[0] == 0x7F && head[1] == 'E' && head[2] == 'L' && head[3] == 'F') {
            throw new IllegalArgumentException("Executable files are not allowed: " + safeFilename);
        }
        if (head.length >= 4) {
            boolean macho = ((head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xED && (head[2] & 0xFF) == 0xFA && ((head[3] & 0xFF) == 0xCE || (head[3] & 0xFF) == 0xCF))
                    || ((head[0] & 0xFF) == 0xCE && (head[1] & 0xFF) == 0xFA && (head[2] & 0xFF) == 0xED && (head[3] & 0xFF) == 0xFE)
                    || ((head[0] & 0xFF) == 0xCF && (head[1] & 0xFF) == 0xFA && (head[2] & 0xFF) == 0xED && (head[3] & 0xFF) == 0xFE);
            if (macho) {
                throw new IllegalArgumentException("Executable files are not allowed: " + safeFilename);
            }
        }
    }

    private static void validateTextNotBinary(byte[] head, String safeFilename) {
        for (byte b : head) {
            if (b == 0) {
                throw new IllegalArgumentException("Binary content is not allowed in text/source file: " + safeFilename);
            }
        }
    }

    private static void validateNotebookJson(MultipartFile file, String safeFilename) throws IOException {
        String content;
        try (InputStream in = file.getInputStream()) {
            content = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
        if (!content.startsWith("{") || !content.endsWith("}")
                || !JSON_NBFORMAT_KEY.matcher(content).find()
                || !JSON_CELLS_KEY.matcher(content).find()) {
            throw new IllegalArgumentException(
                    "Uploaded Jupyter Notebook '" + safeFilename + "' must be a valid .ipynb JSON document containing 'nbformat' and 'cells'.");
        }
    }

    private static void validateZipSafety(MultipartFile file, String safeFilename) throws IOException {
        int entries = 0;
        try (var zis = new ZipInputStream(file.getInputStream(), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("Archive '" + safeFilename + "' contains too many entries (limit " + MAX_ZIP_ENTRIES + ").");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("../")) {
                    throw new IllegalArgumentException("Archive '" + safeFilename + "' contains unsafe path entries.");
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Archive '" + safeFilename + "' could not be read as a valid ZIP file.");
        }
    }

    private static void validateOoxmlZipSafety(MultipartFile file, String safeFilename) throws IOException {
        boolean hasContentTypes = false;
        int entries = 0;
        try (var zis = new ZipInputStream(file.getInputStream(), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("Office file '" + safeFilename + "' contains too many archive entries.");
                }
                String name = entry.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("../")) {
                    throw new IllegalArgumentException("Office file '" + safeFilename + "' contains unsafe archive paths.");
                }
                if ("[Content_Types].xml".equals(name)) {
                    hasContentTypes = true;
                }
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("Office file '" + safeFilename + "' is not a valid OOXML document.");
        }
        if (!hasContentTypes) {
            throw new IllegalArgumentException("Office file '" + safeFilename + "' is missing required OOXML metadata ([Content_Types].xml).");
        }
    }
}
