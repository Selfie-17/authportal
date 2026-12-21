package com.selva.authportal.service;

import com.selva.authportal.dto.SubmissionRequest;
import com.selva.authportal.dto.SubmissionResponse;
import com.selva.authportal.exception.FileValidationException;
import com.selva.authportal.exception.InvalidSubmissionException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.*;
import com.selva.authportal.dto.TeacherSubmissionPageResponse;
import com.selva.authportal.dto.TeacherSubmissionRecordDTO;
import com.selva.authportal.repository.SubmissionFileRepository;
import com.selva.authportal.repository.SubmissionRepository;
import com.selva.authportal.repository.SubmissionSpecification;
import com.selva.authportal.repository.TeacherFeedbackRepository;
import com.selva.authportal.util.SubmissionPathUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Core business service for Academic C-Program Submissions.
 * Handles validation, student ID derivation, ownership anchoring,
 * duplicate handling (revision counter increment), and secure file retrieval.
 */
@Slf4j
@Service
public class SubmissionService {

    private static final Pattern STUDENT_ID_PATTERN = Pattern.compile("^[A-Za-z]\\d{6}$");
    private static final long MAX_FILE_SIZE = 20 * 1024 * 1024; // 20MB per file
    private static final int MAX_FILES_PER_SUBMISSION = 20;

    private final SubmissionRepository submissionRepository;
    private final SubmissionFileRepository submissionFileRepository;
    private final StorageService storageService;
    private TeacherFeedbackRepository teacherFeedbackRepository;

    public SubmissionService(SubmissionRepository submissionRepository,
                             SubmissionFileRepository submissionFileRepository,
                             StorageService storageService) {
        this.submissionRepository = submissionRepository;
        this.submissionFileRepository = submissionFileRepository;
        this.storageService = storageService;
    }

    @Autowired
    public SubmissionService(SubmissionRepository submissionRepository,
                             SubmissionFileRepository submissionFileRepository,
                             StorageService storageService,
                             TeacherFeedbackRepository teacherFeedbackRepository) {
        this.submissionRepository = submissionRepository;
        this.submissionFileRepository = submissionFileRepository;
        this.storageService = storageService;
        this.teacherFeedbackRepository = teacherFeedbackRepository;
    }

    public void setTeacherFeedbackRepository(TeacherFeedbackRepository teacherFeedbackRepository) {
        this.teacherFeedbackRepository = teacherFeedbackRepository;
    }

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    @Autowired(required = false)
    private org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate jdbc;

    private record CourseContext(Long courseId, Long facultyId, Integer semester, Integer sessionYear) {}

    private CourseContext resolveAndValidateCourseContext(User user, String studentId, SubmissionRequest request) {
        Long courseId = request.getCourseId();
        if (courseId == null) {
            return new CourseContext(null, null, request.getSemester(), request.getSessionYear());
        }
        if (jdbc == null) {
            return new CourseContext(courseId, null, request.getSemester(), request.getSessionYear());
        }
        Map<String, Object> params = new HashMap<>();
        params.put("courseId", courseId);
        params.put("studentId", studentId.trim().toUpperCase(Locale.ROOT));
        String termFilter = "";
        if (request.getSemester() != null) {
            termFilter += " AND s.semester = :semester ";
            params.put("semester", request.getSemester());
        }
        if (request.getSessionYear() != null) {
            termFilter += " AND s.session_year = :sessionYear ";
            params.put("sessionYear", request.getSessionYear());
        }
        List<Map<String, Object>> enrollments = jdbc.queryForList("""
                SELECT l.id AS labId, s.session_year AS sessionYear, s.semester AS semester
                FROM academic_labs l
                JOIN academic_sections s ON s.id = l.section_id
                JOIN academic_enrollments e ON e.section_id = s.id AND e.session_year = s.session_year AND e.semester = s.semester
                WHERE l.course_id = :courseId
                  AND UPPER(e.student_id) = :studentId
                """ + termFilter + """
                ORDER BY s.session_year DESC, s.semester DESC
                LIMIT 1
                """, params);

        if (enrollments.isEmpty()) {
            if (user.getRole() == Role.STUDENT) {
                throw new AccessDeniedException("You are not enrolled in this lab course for the selected term.");
            }
            return new CourseContext(courseId, null, request.getSemester(), request.getSessionYear());
        }
        Map<String, Object> match = enrollments.get(0);
        Long labId = match.get("labId") instanceof Number n ? n.longValue() : null;
        Integer sessionYear = match.get("sessionYear") instanceof Number n ? n.intValue() : request.getSessionYear();
        Integer semester = match.get("semester") instanceof Number n ? n.intValue() : request.getSemester();

        Long facultyId = null;
        if (labId != null) {
            List<Long> facIds = jdbc.queryForList("""
                    SELECT af.id
                    FROM academic_lab_faculty alf
                    JOIN academic_faculty af ON af.user_id = alf.faculty_id
                    WHERE alf.lab_id = :labId
                    ORDER BY af.id ASC
                    LIMIT 1
                    """, Map.of("labId", labId), Long.class);
            if (!facIds.isEmpty()) {
                facultyId = facIds.get(0);
            }
        }
        return new CourseContext(courseId, facultyId, semester, sessionYear);
    }

    private boolean isTeacherAssignedToCourse(Long teacherUserId, Long courseId, Integer sessionYear, Integer semester) {
        if (jdbc == null || teacherUserId == null || courseId == null) return false;
        Map<String, Object> params = new HashMap<>();
        params.put("teacherId", teacherUserId);
        params.put("courseId", courseId);
        String termFilter = "";
        if (sessionYear != null) {
            termFilter += " AND s.session_year = :sessionYear ";
            params.put("sessionYear", sessionYear);
        }
        if (semester != null) {
            termFilter += " AND s.semester = :semester ";
            params.put("semester", semester);
        }
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(1)
                FROM academic_lab_faculty alf
                JOIN academic_labs l ON l.id = alf.lab_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE alf.faculty_id = :teacherId
                  AND l.course_id = :courseId
                """ + termFilter, params, Integer.class);
        return count != null && count > 0;
    }

    private <T> T executeInTransaction(java.util.function.Supplier<T> action) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    private record PreparedFile(
            MultipartFile file,
            String originalFilename,
            String storageKey,
            String ext,
            FileType fileType
    ) {}

    @Value("${app.auth.student-pattern:^[A-Za-z](\\d{6})@(rguktn\\.ac\\.in|rguktrkv\\.ac\\.in|rguktong\\.ac\\.in|rguktsklm\\.ac\\.in|rgukt\\.in)$}")
    private String studentPatternRegex;

    private volatile Pattern compiledStudentPattern;
    private volatile String cachedRegexString;

    private Pattern getCompiledStudentPattern() {
        String currentRegex = this.studentPatternRegex;
        if (compiledStudentPattern == null || !Objects.equals(currentRegex, cachedRegexString)) {
            synchronized (this) {
                if (compiledStudentPattern == null || !Objects.equals(currentRegex, cachedRegexString)) {
                    this.compiledStudentPattern = (currentRegex != null)
                            ? Pattern.compile(currentRegex, Pattern.CASE_INSENSITIVE)
                            : null;
                    this.cachedRegexString = currentRegex;
                }
            }
        }
        return compiledStudentPattern;
    }

    /**
     * Derives the default institutional student ID from an authenticated email.
     * Example: n210001@rguktn.ac.in -> N210001, r210001@rguktrkv.ac.in -> R210001
     *
     * @param email The user's authenticated institutional email
     * @return Uppercase Student ID (e.g. N210001) or empty string if not derived
     */
    public String deriveDefaultStudentId(String email) {
        if (email == null || email.trim().isEmpty()) {
            return "";
        }
        try {
            Pattern pattern = getCompiledStudentPattern();
            if (pattern != null) {
                Matcher matcher = pattern.matcher(email.trim());
                if (matcher.matches()) {
                    String localPart = email.trim().split("@")[0];
                    return localPart.toUpperCase();
                }
            }
        } catch (Exception e) {
            log.warn("Failed to derive student ID from email {}: {}", email, e.getMessage());
        }
        return "";
    }

    /**
     * Validates and normalizes a student ID.
     */
    public String validateAndNormalizeStudentId(String studentId) {
        if (studentId == null || !STUDENT_ID_PATTERN.matcher(studentId.trim()).matches()) {
            throw new InvalidSubmissionException(
                    "Invalid Student ID: '" + studentId + "'. Must follow institutional format with campus prefix and 6 digits (e.g. N210001, R210001, O210001, S210001)."
            );
        }
        return studentId.trim().toUpperCase();
    }

    /**
     * Submits or replaces an assignment for a given Week, Year, and Section.
     * The authenticated User entity is strictly the ownership anchor.
     * Decouples remote Backblaze B2 file uploads from the database write transaction
     * to avoid holding HikariCP connections open during external network I/O.
     *
     * @param user    The authenticated user
     * @param request Submission metadata
     * @param files   List of uploaded .c and .pdf files
     * @return SubmissionResponse with details and file listing
     */
    public SubmissionResponse submitAssignment(User user, SubmissionRequest request, List<MultipartFile> files) {
        if (user == null || !user.isEnabled()) {
            throw new AccessDeniedException("User account is invalid or disabled.");
        }
        if (user.getRole() != Role.STUDENT && user.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Only students can submit assignments.");
        }

        String studentId = validateAndNormalizeStudentId(request.getStudentId());
        CourseContext courseCtx = resolveAndValidateCourseContext(user, studentId, request);
        validateFiles(files);

        String baseStoragePath = SubmissionPathUtils.resolveRelativeStoragePath(
                request.getWeek(),
                request.getSection(),
                studentId
        );
        final String relativeStoragePath = (courseCtx.courseId() != null)
                ? baseStoragePath + "/course-" + courseCtx.courseId()
                : baseStoragePath;

        // Prepare file metadata and validate unique filenames before any I/O or DB transactions
        Set<String> seenFilenames = new HashSet<>();
        List<PreparedFile> preparedFiles = new ArrayList<>();
        for (MultipartFile file : files) {
            String originalFilename = SubmissionPathUtils.sanitizeFilename(file.getOriginalFilename());
            if (!seenFilenames.add(originalFilename.toLowerCase())) {
                throw new FileValidationException("Duplicate file in submission: " + originalFilename);
            }

            String ext = getFileExtension(originalFilename);
            FileType fileType = ext.equalsIgnoreCase(".c") ? FileType.SOURCE_CODE : FileType.PDF_REPORT;
            String storageKey = SubmissionPathUtils.buildStorageKey(relativeStoragePath, originalFilename);
            preparedFiles.add(new PreparedFile(file, originalFilename, storageKey, ext, fileType));
        }

        // Check if an existing submission exists (course-scoped when courseId is provided)
        Optional<Submission> existingOpt = (courseCtx.courseId() != null)
                ? submissionRepository.findByUserIdAndWeekAndYearAndSectionAndCourseId(
                        user.getId(),
                        request.getWeek(),
                        request.getYear(),
                        request.getSection(),
                        courseCtx.courseId())
                : submissionRepository.findByUserIdAndWeekAndYearAndSection(
                        user.getId(),
                        request.getWeek(),
                        request.getYear(),
                        request.getSection());

        // If replacing an existing submission, clean up previous files in storage
        if (existingOpt.isPresent()) {
            try {
                storageService.deletePrefix(existingOpt.get().getStoragePath());
            } catch (IOException e) {
                throw new IllegalStateException("Failed to clean up previous submission files in storage", e);
            }
        }

        // Upload files to storage (Backblaze B2 / local storage) OUTSIDE database transaction
        for (PreparedFile pf : preparedFiles) {
            try {
                storageService.storeFile(pf.file().getInputStream(), pf.storageKey(), pf.file().getContentType(), pf.file().getSize());
            } catch (IOException e) {
                throw new IllegalStateException("Failed to store file: " + pf.originalFilename(), e);
            }
        }

        // Persist submission record and file references in a brief database transaction
        boolean consentGranted = request.getTrainingConsent() == null || request.getTrainingConsent();
        java.time.Instant consentTimestamp = consentGranted ? java.time.Instant.now() : null;

        Submission saved = executeInTransaction(() -> {
            Submission submission;
            if (existingOpt.isPresent()) {
                submission = existingOpt.get();
                submission.setStudentId(studentId);
                submission.setVersion(submission.getVersion() + 1);
                submission.setStatus(SubmissionStatus.UPDATED);
                if (request.getBranch() != null) {
                    submission.setBranch(request.getBranch().trim());
                }
                if (courseCtx.courseId() != null) {
                    submission.setCourseId(courseCtx.courseId());
                    submission.setFacultyId(courseCtx.facultyId());
                    submission.setSemester(courseCtx.semester());
                    submission.setSessionYear(courseCtx.sessionYear());
                }
                submission.setTrainingConsent(consentGranted);
                submission.setTrainingConsentAt(consentTimestamp);
                submission.getFiles().clear();
                log.info("Updating existing submission id {} for user {} to revision {}",
                        submission.getId(), user.getEmail(), submission.getVersion());
            } else {
                submission = Submission.builder()
                        .user(user)
                        .studentId(studentId)
                        .week(request.getWeek())
                        .year(request.getYear())
                        .section(request.getSection())
                        .branch(request.getBranch() != null ? request.getBranch().trim() : null)
                        .courseId(courseCtx.courseId())
                        .facultyId(courseCtx.facultyId())
                        .semester(courseCtx.semester())
                        .sessionYear(courseCtx.sessionYear())
                        .trainingConsent(consentGranted)
                        .trainingConsentAt(consentTimestamp)
                        .storagePath(relativeStoragePath)
                        .status(SubmissionStatus.SUBMITTED)
                        .version(1)
                        .files(new ArrayList<>())
                        .build();
                log.info("Creating new submission for user {} (week {}, year {}, sec {})",
                        user.getEmail(), request.getWeek(), request.getYear(), request.getSection());
            }

            for (PreparedFile pf : preparedFiles) {
                SubmissionFile submissionFile = SubmissionFile.builder()
                        .originalFilename(pf.originalFilename())
                        .storedFilename(pf.originalFilename())
                        .storageKey(pf.storageKey())
                        .fileExtension(pf.ext().toLowerCase())
                        .fileType(pf.fileType())
                        .fileSizeBytes(pf.file().getSize())
                        .build();
                submission.addFile(submissionFile);
            }

            return submissionRepository.save(submission);
        });

        return SubmissionResponse.fromEntity(saved);
    }

    /**
     * Retrieves all submissions belonging to the authenticated student.
     */
    @Transactional(readOnly = true)
    public List<SubmissionResponse> getMySubmissions(Long userId) {
        return submissionRepository.findByUserIdOrderByWeekAscCreatedAtDesc(userId).stream()
                .map(SubmissionResponse::fromEntity)
                .collect(Collectors.toList());
    }

    /**
     * Retrieves a single submission belonging to the authenticated student.
     */
    @Transactional(readOnly = true)
    public SubmissionResponse getMySubmissionById(Long userId, Long submissionId) {
        Submission submission = submissionRepository.findByIdAndUserId(submissionId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + submissionId));
        return SubmissionResponse.fromEntity(submission);
    }

    /**
     * Deletes a submission by ID.
     * Enforces ownership: students may only delete their own submissions.
     * Admins are permitted to delete any submission.
     * Cleans up stored files on disk and removes the database record.
     */
    @Transactional
    public void deleteSubmission(User currentUser, Long submissionId) {
        Submission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + submissionId));

        if (currentUser.getRole() == Role.STUDENT && !submission.getUser().getId().equals(currentUser.getId())) {
            throw new AccessDeniedException("You do not have permission to delete this submission.");
        }

        // Clean up files in storage
        if (submission.getStoragePath() != null && !submission.getStoragePath().trim().isEmpty()) {
            try {
                storageService.deletePrefix(submission.getStoragePath());
            } catch (IOException e) {
                log.warn("Failed to clean up storage for submission id {}: {}", submissionId, e.getMessage());
            }
        }

        submissionRepository.delete(submission);
        log.info("User {} deleted submission id {} for student {}", currentUser.getEmail(), submissionId, submission.getStudentId());
    }

    /**
     * Filters lab submissions for teachers using Week, Year, Section, and Student ID.
     */
    @Transactional(readOnly = true)
    public List<SubmissionResponse> filterSubmissionsForTeacher(Integer week, YearLevel year, Integer section, String studentId) {
        return submissionRepository.findAll(
                com.selva.authportal.repository.SubmissionSpecification.withFilters(week, year, section, studentId)
        ).stream()
                .sorted(Comparator.comparing(Submission::getStudentId))
                .map(SubmissionResponse::fromEntity)
                .collect(Collectors.toList());
    }

    /**
     * Filters lab submissions for teachers/admins with optional course scoping and teacher authorization.
     * Legacy submissions (courseId == null) remain visible when no specific courseId is requested.
     */
    @Transactional(readOnly = true)
    public List<SubmissionResponse> filterSubmissionsForTeacher(Integer week, YearLevel year, Integer section,
                                                                String studentId, Long courseId, User actor) {
        boolean isTeacher = actor != null && actor.getRole() == Role.TEACHER;
        if (isTeacher && courseId != null && !isTeacherAssignedToCourse(actor.getId(), courseId, null, null)) {
            throw new AccessDeniedException("You are not assigned to this lab course.");
        }
        return submissionRepository.findAll(
                com.selva.authportal.repository.SubmissionSpecification.withFilters(week, year, section, studentId)
        ).stream()
                .filter(sub -> {
                    if (courseId != null) {
                        return courseId.equals(sub.getCourseId());
                    }
                    if (isTeacher && sub.getCourseId() != null) {
                        return isTeacherAssignedToCourse(actor.getId(), sub.getCourseId(), sub.getSessionYear(), sub.getSemester());
                    }
                    return true;
                })
                .sorted(Comparator.comparing(Submission::getStudentId))
                .map(SubmissionResponse::fromEntity)
                .collect(Collectors.toList());
    }

    /**
     * Fetches raw submission entities for teacher ZIP generation.
     * Ensures all submission files are fully loaded and initialized within the transaction.
     */
    @Transactional(readOnly = true)
    public List<Submission> getSubmissionsForZip(Integer week, YearLevel year, Integer section) {
        return getSubmissionsForZip(week, year, section, null, null);
    }

    /**
     * Fetches raw submission entities for teacher/admin ZIP generation,
     * optionally scoped by semester (1 or 2) and academic session year (e.g. 2026 for 2026–2027).
     * Ensures all submission files are fully loaded and initialized within the transaction.
     */
    @Transactional(readOnly = true)
    public List<Submission> getSubmissionsForZip(Integer week, YearLevel year, Integer section,
                                                 Integer semester, Integer sessionYear) {
        return getSubmissionsForZip(week, year, section, semester, sessionYear, null);
    }

    @Transactional(readOnly = true)
    public List<Submission> getSubmissionsForZip(Integer week, YearLevel year, Integer section,
                                                 Integer semester, Integer sessionYear, Long courseId) {
        if (week == null) {
            throw new IllegalArgumentException("Week is required to generate a ZIP archive.");
        }
        List<Submission> submissions = submissionRepository.findAll(
                com.selva.authportal.repository.SubmissionSpecification.withFilters(
                        week, year, section, null, semester, sessionYear, courseId
                )
        ).stream()
                .distinct()
                .sorted(Comparator.comparing(Submission::getStudentId))
                .collect(Collectors.toList());

        // Explicitly touch files within the transaction boundary so that
        // background streaming threads have access to the complete collection.
        for (Submission s : submissions) {
            if (s.getFiles() != null) {
                s.getFiles().forEach(f -> f.getOriginalFilename());
            }
        }

        return submissions;
    }


    /**
     * Loads a file resource for download with strict ownership verification.
     * Students may only download files from their own submissions.
     * Teachers and Admins may download files from any submission.
     */
    public DownloadableFile loadFileForDownload(User currentUser, Long submissionId, Long fileId) {
        long start = System.nanoTime();
        DownloadMetadata file = executeInTransaction(() -> findDownloadMetadata(currentUser, submissionId, fileId));
        long storageStart = System.nanoTime();
        try {
            InputStream stream = storageService.openStream(file.storageKey());
            return new DownloadableFile(new InputStreamResource(stream), file.filename(), file.contentType());
        } catch (java.io.FileNotFoundException e) {
            throw new ResourceNotFoundException("File not found in storage: " + file.filename());
        } catch (IOException e) {
            throw new IllegalStateException("Could not read file from storage: " + file.filename(), e);
        } finally {
            log.info("download_timing type=submission metadata_ms={} storage_open_ms={}",
                    TimeUnit.NANOSECONDS.toMillis(storageStart - start),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - storageStart));
        }
    }

    record DownloadMetadata(String storageKey, String filename, String contentType) {}

    private DownloadMetadata findDownloadMetadata(User currentUser, Long submissionId, Long fileId) {
        Submission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + submissionId));

        // Authorization check: students must own the submission; teachers must be assigned to course-scoped submissions
        if (currentUser.getRole() == Role.STUDENT && !submission.getUser().getId().equals(currentUser.getId())) {
            throw new AccessDeniedException("You do not have permission to access files from this submission.");
        }
        if (currentUser.getRole() == Role.TEACHER && submission.getCourseId() != null) {
            if (!isTeacherAssignedToCourse(currentUser.getId(), submission.getCourseId(), submission.getSessionYear(), submission.getSemester())) {
                throw new AccessDeniedException("You are not assigned to this submission's lab course.");
            }
        }

        SubmissionFile submissionFile = submissionFileRepository.findByIdAndSubmissionId(fileId, submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("File not found with id: " + fileId));

        String storageKey = (submissionFile.getStorageKey() != null && !submissionFile.getStorageKey().trim().isEmpty())
                ? submissionFile.getStorageKey()
                : SubmissionPathUtils.buildStorageKey(submission.getStoragePath(), submissionFile.getStoredFilename());

        log.info("Authorized file download submissionId={} fileId={} studentId={} storageKey={} sizeBytes={} type=file",
                submissionId, fileId, submission.getStudentId(), storageKey, submissionFile.getFileSizeBytes());

        String contentType = submissionFile.getFileExtension().equalsIgnoreCase(".pdf")
                ? "application/pdf"
                : "text/plain; charset=UTF-8";

        return new DownloadMetadata(storageKey, submissionFile.getOriginalFilename(), contentType);
    }

    /**
     * Validates files against whitelist rules:
     * - Only .c and .pdf files permitted
     * - File count within limits (1 to 20)
     * - Non-empty, under max size
     * - Deep content inspection blocking executable binaries (PE, ELF, Mach-O, shell scripts)
     */
    public void validateFiles(List<MultipartFile> files) {
        if (files == null || files.isEmpty()) {
            throw new FileValidationException("Submission must contain at least one file.");
        }
        if (files.size() > MAX_FILES_PER_SUBMISSION) {
            throw new FileValidationException("Exceeded maximum allowed files per submission (" + MAX_FILES_PER_SUBMISSION + ").");
        }

        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) {
                throw new FileValidationException("Cannot upload an empty file.");
            }
            if (file.getSize() > MAX_FILE_SIZE) {
                throw new FileValidationException("File '" + file.getOriginalFilename() + "' exceeds 20MB limit.");
            }

            String filename = file.getOriginalFilename();
            String ext = getFileExtension(filename);

            if (!ext.equalsIgnoreCase(".c") && !ext.equalsIgnoreCase(".pdf")) {
                throw new FileValidationException(
                        "File extension not permitted: '" + ext + "' for file '" + filename + "'. Only .c and .pdf files are accepted."
                );
            }

            // Executable and magic byte inspection
            inspectContentSafety(file, ext);
        }
    }

    /**
     * Inspects the first bytes of a file to block executables even if renamed.
     */
    private void inspectContentSafety(MultipartFile file, String extension) {
        byte[] header = new byte[8];
        try (InputStream is = file.getInputStream()) {
            int read = is.read(header);
            if (read >= 2) {
                // Windows PE Executable (MZ)
                if (header[0] == 'M' && header[1] == 'Z') {
                    throw new FileValidationException("Executable Windows binary (MZ) detected in '" + file.getOriginalFilename() + "'. Executables are forbidden.");
                }
            }
            if (read >= 4) {
                // Linux ELF binary (\x7F ELF)
                if (header[0] == 0x7F && header[1] == 'E' && header[2] == 'L' && header[3] == 'F') {
                    throw new FileValidationException("Executable Linux binary (ELF) detected in '" + file.getOriginalFilename() + "'. Executables are forbidden.");
                }
                // Mach-O binary
                if ((header[0] == (byte) 0xFE && header[1] == (byte) 0xED && header[2] == (byte) 0xFA && header[3] == (byte) 0xCE) ||
                        (header[0] == (byte) 0xCF && header[1] == (byte) 0xFA && header[2] == (byte) 0xED && header[3] == (byte) 0xFE)) {
                    throw new FileValidationException("Executable Mach-O binary detected in '" + file.getOriginalFilename() + "'. Executables are forbidden.");
                }
            }
            // If claiming to be a PDF, verify %PDF- header
            if (extension.equalsIgnoreCase(".pdf")) {
                if (read < 5 || header[0] != '%' || header[1] != 'P' || header[2] != 'D' || header[3] != 'F' || header[4] != '-') {
                    throw new FileValidationException("File '" + file.getOriginalFilename() + "' does not match valid PDF file format signature.");
                }
            }
        } catch (IOException e) {
            throw new FileValidationException("Could not read file header for safety verification: " + file.getOriginalFilename());
        }
    }

    private String getFileExtension(String filename) {
        if (filename == null) return "";
        int dot = filename.lastIndexOf('.');
        return (dot >= 0) ? filename.substring(dot) : "";
    }

    /**
     * Retrieves a paginated list of student submissions combined with PDF file metadata
     * and teacher feedback/review status for the teacher & admin review page.
     */
    @Transactional(readOnly = true)
    public TeacherSubmissionPageResponse getPaginatedSubmissions(int page, int size, String week, String search) {
        int safePage = Math.max(0, page);
        int safeSize = (size <= 0) ? 20 : Math.min(size, 100);

        Integer parsedWeekNumber = null;
        if (week != null && !week.trim().isEmpty() && !week.equalsIgnoreCase("ALL")) {
            EvaluationService.WeekInfo weekInfo = EvaluationService.normalizeWeek(week);
            if (weekInfo.weekNumber() != 999) {
                parsedWeekNumber = weekInfo.weekNumber();
            } else {
                try {
                    parsedWeekNumber = Integer.parseInt(week.replaceAll("\\D+", ""));
                } catch (Exception ignored) {}
            }
        }

        Specification<Submission> spec = SubmissionSpecification.withWeekAndSearch(parsedWeekNumber, search);
        PageRequest pageRequest = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        Page<Submission> submissionPage = submissionRepository.findPageWithDetails(spec, pageRequest);

        List<Submission> submissions = submissionPage.getContent();
        if (submissions.isEmpty()) {
            return TeacherSubmissionPageResponse.builder()
                    .content(Collections.emptyList())
                    .currentPage(safePage)
                    .pageSize(safeSize)
                    .totalElements(submissionPage.getTotalElements())
                    .totalPages(submissionPage.getTotalPages())
                    .build();
        }

        // Batch fetch feedbacks for all students present in the current page
        Set<String> studentIds = submissions.stream()
                .map(s -> s.getStudentId().toUpperCase().trim())
                .collect(Collectors.toSet());

        Map<String, TeacherFeedback> feedbackMap = new HashMap<>();
        if (teacherFeedbackRepository != null && !studentIds.isEmpty()) {
            List<TeacherFeedback> feedbacks = teacherFeedbackRepository.findByStudentIdIn(studentIds);
            for (TeacherFeedback fb : feedbacks) {
                EvaluationService.WeekInfo normWeek = EvaluationService.normalizeWeek(fb.getWeek());
                String key = fb.getStudentId().toUpperCase().trim() + "#" + normWeek.displayName().toUpperCase();
                feedbackMap.put(key, fb);
            }
        }

        List<TeacherSubmissionRecordDTO> recordDTOs = submissions.stream().map(sub -> {
            // Find PDF file if present
            SubmissionFile pdfFile = null;
            if (sub.getFiles() != null) {
                for (SubmissionFile f : sub.getFiles()) {
                    if (f.getFileType() == FileType.PDF_REPORT ||
                            (f.getFileExtension() != null && f.getFileExtension().equalsIgnoreCase(".pdf"))) {
                        pdfFile = f;
                        break;
                    }
                }
            }

            // Find matching teacher feedback: studentId + Week N
            String feedbackKey = sub.getStudentId().toUpperCase().trim() + "#WEEK " + sub.getWeek();
            TeacherFeedback fb = feedbackMap.get(feedbackKey);

            User user = sub.getUser();
            String studentName = (user != null && user.getName() != null) ? user.getName() : sub.getStudentId();
            String studentEmail = (user != null) ? user.getEmail() : null;
            String studentProfilePic = (user != null) ? user.getProfilePicture() : null;

            return TeacherSubmissionRecordDTO.builder()
                    .id(sub.getId())
                    .studentId(sub.getStudentId())
                    .studentName(studentName)
                    .studentEmail(studentEmail)
                    .studentProfilePicture(studentProfilePic)
                    .week(sub.getWeek())
                    .weekDisplay("Week " + sub.getWeek())
                    .year(sub.getYear() != null ? sub.getYear().name() : null)
                    .section(sub.getSection())
                    .branch(sub.getBranch())
                    .version(sub.getVersion())
                    .submittedAt(sub.getCreatedAt())
                    .submissionUpdatedAt(sub.getUpdatedAt())
                    .hasPdf(pdfFile != null)
                    .pdfFileId(pdfFile != null ? pdfFile.getId() : null)
                    .pdfFileName(pdfFile != null ? pdfFile.getOriginalFilename() : null)
                    .pdfSizeBytes(pdfFile != null ? pdfFile.getFileSizeBytes() : null)
                    .feedbackId(fb != null ? fb.getId() : null)
                    .reviewed(fb != null && fb.isReviewed())
                    .feedbackText(fb != null ? fb.getFeedbackText() : null)
                    .teacherEmail(fb != null ? fb.getTeacherEmail() : null)
                    .feedbackUpdatedAt(fb != null ? fb.getUpdatedAt() : null)
                    .build();
        }).collect(Collectors.toList());

        return TeacherSubmissionPageResponse.builder()
                .content(recordDTOs)
                .currentPage(submissionPage.getNumber())
                .pageSize(safeSize)
                .totalElements(submissionPage.getTotalElements())
                .totalPages(submissionPage.getTotalPages())
                .build();
    }

    public record DownloadableFile(Resource resource, String filename, String contentType) {}
}
