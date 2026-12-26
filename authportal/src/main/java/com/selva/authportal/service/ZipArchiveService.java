package com.selva.authportal.service;

import com.selva.authportal.model.Submission;
import com.selva.authportal.model.SubmissionFile;
import com.selva.authportal.util.SubmissionPathUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Generates structured ZIP archives for teacher batch evaluation.
 *
 * Folder structure:
 * When section is specified:
 *   week-{week}-sec-{section}/
 *   └── {studentId}/
 *       ├── program.c
 *       └── assignment.pdf
 *
 * When section is null (entire week):
 *   week-{week}/
 *   └── sec-{section}/
 *       └── {studentId}/
 *           ├── program.c
 *           └── assignment.pdf
 *
 * Files are selected from Aiven submission_files.storage_key (exact B2 object keys).
 * This service never lists a broad B2 prefix such as "submissions/".
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ZipArchiveService {

    private final StorageService storageService;

    public record ZipSourceFile(
            String studentId,
            int section,
            String originalFilename,
            String storageKey,
            Instant createdAt
    ) {
    }

    /**
     * Copies ZIP metadata off Hibernate entities so async streaming does not touch a closed persistence context.
     */
    public List<ZipSourceFile> snapshotSourceFiles(List<Submission> submissions) {
        List<ZipSourceFile> sources = new ArrayList<>();
        if (submissions == null) {
            return sources;
        }
        for (Submission submission : submissions) {
            if (submission.getFiles() == null || submission.getFiles().isEmpty()) {
                continue;
            }
            for (SubmissionFile file : submission.getFiles()) {
                String storageKey = (file.getStorageKey() != null && !file.getStorageKey().trim().isEmpty())
                        ? file.getStorageKey()
                        : SubmissionPathUtils.buildStorageKey(submission.getStoragePath(), file.getStoredFilename());
                sources.add(new ZipSourceFile(
                        submission.getStudentId(),
                        submission.getSection(),
                        file.getOriginalFilename(),
                        storageKey,
                        file.getCreatedAt()
                ));
            }
        }
        return sources;
    }

    /**
     * Streams a compressed ZIP archive containing all matching lab submissions.
     * Empty submissions lists produce a ZIP containing a descriptive README.txt notice.
     */
    public void generateSubmissionsZip(List<Submission> submissions, Integer week, Integer section, OutputStream outputStream) throws IOException {
        writeZip(snapshotSourceFiles(submissions), submissions == null ? 0 : submissions.size(), week, section, outputStream);
    }

    public void writeZip(List<ZipSourceFile> sources, int submissionCount, Integer week, Integer section, OutputStream outputStream) throws IOException {
        List<ZipDownload.Item> items = (sources == null ? List.<ZipSourceFile>of() : sources).stream().map(file -> new ZipDownload.Item(
                section != null
                        ? "week-%d-sec-%d/%s/%s".formatted(week, section, file.studentId(), file.originalFilename())
                        : "week-%d/sec-%d/%s/%s".formatted(week, file.section(), file.studentId(), file.originalFilename()),
                file.storageKey(), file.createdAt())).toList();
        ZipDownload.write(outputStream, storageService, items, submissionCount == 0
                ? "No submissions found matching criteria for Week " + week + (section != null ? ", Section " + section : "") + ".\n"
                : "The " + submissionCount + " matching submissions have no files.\n");
    }

    /**
     * Determines the suggested filename for the downloaded ZIP archive.
     */
    public String getArchiveFilename(Integer week, Integer section) {
        if (section != null) {
            return String.format("week-%d-sec-%d.zip", week, section);
        }
        return String.format("week-%d.zip", week);
    }
}
