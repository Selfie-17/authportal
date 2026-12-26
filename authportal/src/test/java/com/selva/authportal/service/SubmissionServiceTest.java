package com.selva.authportal.service;

import com.selva.authportal.dto.SubmissionRequest;
import com.selva.authportal.dto.SubmissionResponse;
import com.selva.authportal.exception.FileValidationException;
import com.selva.authportal.exception.InvalidSubmissionException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.*;
import com.selva.authportal.repository.SubmissionFileRepository;
import com.selva.authportal.repository.SubmissionRepository;
import com.selva.authportal.service.storage.LocalStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SubmissionServiceTest {

    @Mock
    private SubmissionRepository submissionRepository;

    @Mock
    private SubmissionFileRepository submissionFileRepository;

    private StorageService storageService;
    private SubmissionService submissionService;

    @TempDir
    Path tempDir;

    private User studentUser;
    private User teacherUser;

    @BeforeEach
    void setUp() {
        LocalStorageService localStore = new LocalStorageService(tempDir.toString());
        localStore.init();
        storageService = localStore;

        submissionService = new SubmissionService(submissionRepository, submissionFileRepository, storageService);
        ReflectionTestUtils.setField(submissionService, "studentPatternRegex", "^[A-Za-z](\\d{6})@(rguktn\\.ac\\.in|rguktrkv\\.ac\\.in|rguktong\\.ac\\.in|rguktsklm\\.ac\\.in|rgukt\\.in)$");

        studentUser = User.builder()
                .id(1L)
                .name("Student User")
                .email("n210001@rguktn.ac.in")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        teacherUser = User.builder()
                .id(2L)
                .name("Teacher User")
                .email("faculty@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();
    }

    @Test
    @DisplayName("Should derive student ID correctly from institutional email across all campuses")
    void shouldDeriveStudentIdFromEmail() {
        assertThat(submissionService.deriveDefaultStudentId("n210001@rguktn.ac.in")).isEqualTo("N210001");
        assertThat(submissionService.deriveDefaultStudentId("N220999@rguktn.ac.in")).isEqualTo("N220999");
        assertThat(submissionService.deriveDefaultStudentId("r210001@rguktrkv.ac.in")).isEqualTo("R210001");
        assertThat(submissionService.deriveDefaultStudentId("o210001@rguktong.ac.in")).isEqualTo("O210001");
        assertThat(submissionService.deriveDefaultStudentId("s210001@rguktsklm.ac.in")).isEqualTo("S210001");
        assertThat(submissionService.deriveDefaultStudentId("r210001@rgukt.in")).isEqualTo("R210001");
        assertThat(submissionService.deriveDefaultStudentId("faculty@rguktn.ac.in")).isEqualTo("");
        assertThat(submissionService.deriveDefaultStudentId("")).isEqualTo("");
    }

    @Test
    @DisplayName("Should validate and normalize student ID across all campuses")
    void shouldValidateAndNormalizeStudentId() {
        assertThat(submissionService.validateAndNormalizeStudentId("n210001")).isEqualTo("N210001");
        assertThat(submissionService.validateAndNormalizeStudentId("N210001")).isEqualTo("N210001");
        assertThat(submissionService.validateAndNormalizeStudentId("r210001")).isEqualTo("R210001");
        assertThat(submissionService.validateAndNormalizeStudentId("R210001")).isEqualTo("R210001");
        assertThat(submissionService.validateAndNormalizeStudentId("o210001")).isEqualTo("O210001");
        assertThat(submissionService.validateAndNormalizeStudentId("s210001")).isEqualTo("S210001");

        assertThatThrownBy(() -> submissionService.validateAndNormalizeStudentId("invalid"))
                .isInstanceOf(InvalidSubmissionException.class);
        assertThatThrownBy(() -> submissionService.validateAndNormalizeStudentId("N123"))
                .isInstanceOf(InvalidSubmissionException.class);
    }

    @Test
    @DisplayName("Should reject non-student role from submitting")
    void shouldRejectNonStudentSubmission() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(1)
                .build();

        MockMultipartFile cFile = new MockMultipartFile("files", "main.c", "text/x-c", "#include <stdio.h>".getBytes());

        assertThatThrownBy(() -> submissionService.submitAssignment(teacherUser, request, List.of(cFile)))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Only students");
    }

    @Test
    @DisplayName("Should reject disallowed file extensions")
    void shouldRejectDisallowedExtensions() {
        MockMultipartFile exeFile = new MockMultipartFile("files", "malware.exe", "application/octet-stream", "dummy".getBytes());
        MockMultipartFile txtFile = new MockMultipartFile("files", "readme.txt", "text/plain", "hello".getBytes());

        assertThatThrownBy(() -> submissionService.validateFiles(List.of(exeFile)))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("Only .c and .pdf files are accepted");

        assertThatThrownBy(() -> submissionService.validateFiles(List.of(txtFile)))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("Only .c and .pdf files are accepted");
    }

    @Test
    @DisplayName("Should reject Windows executable binary disguised as .c file")
    void shouldRejectDisguisedWindowsExecutable() {
        byte[] mzHeader = new byte[]{'M', 'Z', 0, 0, 0, 0, 0, 0};
        MockMultipartFile fakeCFile = new MockMultipartFile("files", "exploit.c", "text/x-c", mzHeader);

        assertThatThrownBy(() -> submissionService.validateFiles(List.of(fakeCFile)))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("Executable Windows binary");
    }

    @Test
    @DisplayName("Should reject Linux ELF binary disguised as .c file")
    void shouldRejectDisguisedLinuxExecutable() {
        byte[] elfHeader = new byte[]{0x7F, 'E', 'L', 'F', 0, 0, 0, 0};
        MockMultipartFile fakeCFile = new MockMultipartFile("files", "exploit.c", "text/x-c", elfHeader);

        assertThatThrownBy(() -> submissionService.validateFiles(List.of(fakeCFile)))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("Executable Linux binary");
    }

    @Test
    @DisplayName("Should reject file exceeding 20MB limit")
    void shouldRejectFileExceeding20MBLimit() {
        MockMultipartFile oversizedFile = new MockMultipartFile(
                "files",
                "large_report.pdf",
                "application/pdf",
                new byte[1]
        ) {
            @Override
            public long getSize() {
                return (20L * 1024 * 1024) + 1; // 20MB + 1 byte
            }
        };

        assertThatThrownBy(() -> submissionService.validateFiles(List.of(oversizedFile)))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("exceeds 20MB limit");
    }

    @Test
    @DisplayName("Should reject submission with more than 20 files")
    void shouldRejectSubmissionExceeding20Files() {
        List<MultipartFile> files = new ArrayList<>();
        for (int i = 1; i <= 21; i++) {
            files.add(new MockMultipartFile("files", "file" + i + ".c", "text/x-c", "int main() {}".getBytes()));
        }

        assertThatThrownBy(() -> submissionService.validateFiles(files))
                .isInstanceOf(FileValidationException.class)
                .hasMessageContaining("Exceeded maximum allowed files per submission (20)");
    }

    @Test
    @DisplayName("Should accept submission with exactly 20 files")
    void shouldAcceptSubmissionWith20Files() {
        List<MultipartFile> files = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            files.add(new MockMultipartFile("files", "file" + i + ".c", "text/x-c", "int main() {}".getBytes()));
        }

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> submissionService.validateFiles(files));
    }

    @Test
    @DisplayName("Should create initial submission with version 1")
    void shouldCreateInitialSubmission() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E2)
                .section(2)
                .build();

        MockMultipartFile cFile = new MockMultipartFile("files", "main.c", "text/x-c", "int main() {}".getBytes());
        MockMultipartFile pdfFile = new MockMultipartFile("files", "report.pdf", "application/pdf", "%PDF-1.4 dummy".getBytes());

        when(submissionRepository.findAllByUserIdAndWeekAndYearAndSection(1L, 1, YearLevel.E2, 2))
                .thenReturn(List.of());
        when(submissionRepository.saveAndFlush(any(Submission.class))).thenAnswer(inv -> {
            Submission s = inv.getArgument(0);
            s.setId(10L);
            return s;
        });

        SubmissionResponse response = submissionService.submitAssignment(studentUser, request, List.of(cFile, pdfFile));

        assertThat(response).isNotNull();
        assertThat(response.getVersion()).isEqualTo(1);
        assertThat(response.getStatus()).isEqualTo(SubmissionStatus.SUBMITTED);
        assertThat(response.getStudentId()).isEqualTo("N210001");
        assertThat(response.getFiles()).hasSize(2);
    }

    @Test
    @DisplayName("Should increment revision counter and replace files on duplicate submission")
    void shouldIncrementRevisionOnDuplicateSubmission() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(1)
                .build();

        Submission existingSubmission = Submission.builder()
                .id(5L)
                .user(studentUser)
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(1)
                .storagePath("submissions/week-1/sec-1/N210001")
                .version(1)
                .status(SubmissionStatus.SUBMITTED)
                .files(new ArrayList<>())
                .build();

        when(submissionRepository.findAllByUserIdAndWeekAndYearAndSection(1L, 1, YearLevel.E1, 1))
                .thenReturn(List.of(existingSubmission));
        when(submissionRepository.saveAndFlush(any(Submission.class))).thenAnswer(inv -> inv.getArgument(0));

        MockMultipartFile updatedCFile = new MockMultipartFile("files", "solution.c", "text/x-c", "int main() { return 1; }".getBytes());

        SubmissionResponse response = submissionService.submitAssignment(studentUser, request, List.of(updatedCFile));

        assertThat(response.getVersion()).isEqualTo(2); // Revision incremented
        assertThat(response.getStatus()).isEqualTo(SubmissionStatus.UPDATED);
        assertThat(response.getFiles()).hasSize(1);
        assertThat(response.getFiles().get(0).getOriginalFilename()).isEqualTo("solution.c");
    }

    @Test
    @DisplayName("Should prevent student from downloading another student's submission files")
    void shouldPreventStudentFromDownloadingOthersFiles() {
        User otherStudent = User.builder().id(99L).role(Role.STUDENT).build();
        Submission submission = Submission.builder()
                .id(10L)
                .user(studentUser) // owned by studentUser (id=1)
                .build();

        when(submissionRepository.findById(10L)).thenReturn(Optional.of(submission));

        assertThatThrownBy(() -> submissionService.loadFileForDownload(otherStudent, 10L, 1L))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("You do not have permission");
    }

    @Test
    @DisplayName("Should fetch submissions and initialize files for ZIP archive")
    void shouldFetchSubmissionsForZip() {
        SubmissionFile file1 = SubmissionFile.builder().originalFilename("test.c").build();
        Submission sub = Submission.builder()
                .id(1L)
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(2)
                .files(List.of(file1))
                .build();

        when(submissionRepository.findAll(any(org.springframework.data.jpa.domain.Specification.class)))
                .thenReturn(List.of(sub));

        List<Submission> result = submissionService.getSubmissionsForZip(1, YearLevel.E1, 2, null, null, null, admin());

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getFiles()).hasSize(1);
        assertThat(result.get(0).getFiles().get(0).getOriginalFilename()).isEqualTo("test.c");
    }

    @Test
    @DisplayName("Should throw exception when week is null for ZIP fetch")
    void shouldThrowExceptionWhenWeekIsNullForZip() {
        assertThatThrownBy(() -> submissionService.getSubmissionsForZip(null, YearLevel.E1, 2, null, null, null, admin()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Week is required");
    }

    @Test
    @DisplayName("Should allow student to delete their own submission and clean up disk files")
    void shouldAllowStudentToDeleteOwnSubmission() throws IOException {
        Path subDir = tempDir.resolve("submissions/week-1/sec-2/N210921");
        Files.createDirectories(subDir);
        Files.writeString(subDir.resolve("program.c"), "int main(){}");

        Submission submission = Submission.builder()
                .id(10L)
                .user(studentUser)
                .studentId("N210921")
                .week(1)
                .section(2)
                .year(YearLevel.E1)
                .storagePath("submissions/week-1/sec-2/N210921")
                .files(List.of(SubmissionFile.builder().storedFilename("program.c").build()))
                .build();

        when(submissionRepository.findById(10L)).thenReturn(Optional.of(submission));

        submissionService.deleteSubmission(studentUser, 10L);

        verify(submissionRepository, times(1)).delete(submission);
        assertThat(Files.exists(subDir.resolve("program.c"))).isFalse();
    }

    @Test
    @DisplayName("Should prevent student from deleting another student's submission")
    void shouldPreventStudentFromDeletingOthersSubmission() {
        User otherStudent = User.builder().id(99L).role(Role.STUDENT).email("other@rguktn.ac.in").build();
        Submission submission = Submission.builder()
                .id(10L)
                .user(studentUser)
                .studentId("N210921")
                .week(1)
                .section(2)
                .build();

        when(submissionRepository.findById(10L)).thenReturn(Optional.of(submission));

        assertThatThrownBy(() -> submissionService.deleteSubmission(otherStudent, 10L))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("You do not have permission to delete this submission.");

        verify(submissionRepository, never()).delete(any(Submission.class));
    }

    @Test
    @DisplayName("Should allow admin to delete any student's submission")
    void shouldAllowAdminToDeleteAnySubmission() {
        User adminUser = User.builder().id(999L).role(Role.ADMIN).email("admin@rguktn.ac.in").build();
        Submission submission = Submission.builder()
                .id(10L)
                .user(studentUser)
                .studentId("N210921")
                .week(1)
                .section(2)
                .storagePath("submissions/week-1/sec-2/N210921")
                .build();

        when(submissionRepository.findById(10L)).thenReturn(Optional.of(submission));

        submissionService.deleteSubmission(adminUser, 10L);

        verify(submissionRepository, times(1)).delete(submission);
    }

    @Test
    @DisplayName("Should throw ResourceNotFoundException when deleting non-existent submission")
    void shouldThrowWhenDeletingNonExistentSubmission() {
        when(submissionRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> submissionService.deleteSubmission(studentUser, 999L))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Submission not found with id: 999");
    }

    @Test
    @DisplayName("Missing training consent is never treated as consent")
    void missingConsentIsNotConsent() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(3)
                .year(YearLevel.E2)
                .section(2)
                .trainingConsent(null)
                .build();

        MockMultipartFile cFile = new MockMultipartFile("files", "main.c", "text/x-c", "int main() {}".getBytes());

        when(submissionRepository.findAllByUserIdAndWeekAndYearAndSection(1L, 3, YearLevel.E2, 2))
                .thenReturn(List.of());
        when(submissionRepository.saveAndFlush(any(Submission.class))).thenAnswer(inv -> {
            Submission s = inv.getArgument(0);
            s.setId(20L);
            return s;
        });

        SubmissionResponse response = submissionService.submitAssignment(studentUser, request, List.of(cFile));

        assertThat(response.getTrainingConsent()).isFalse();
        assertThat(response.getTrainingConsentAt()).isNull();
    }

    @Test
    @DisplayName("Should persist trainingConsent as false without timestamp when student opts out")
    void shouldPersistTrainingConsentOptOut() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(4)
                .year(YearLevel.E2)
                .section(2)
                .trainingConsent(false)
                .build();

        MockMultipartFile cFile = new MockMultipartFile("files", "main.c", "text/x-c", "int main() {}".getBytes());

        when(submissionRepository.findAllByUserIdAndWeekAndYearAndSection(1L, 4, YearLevel.E2, 2))
                .thenReturn(List.of());
        when(submissionRepository.saveAndFlush(any(Submission.class))).thenAnswer(inv -> {
            Submission s = inv.getArgument(0);
            s.setId(21L);
            return s;
        });

        SubmissionResponse response = submissionService.submitAssignment(studentUser, request, List.of(cFile));

        assertThat(response.getTrainingConsent()).isFalse();
        assertThat(response.getTrainingConsentAt()).isNull();
    }

    @Test
    @DisplayName("Should update trainingConsent on replacement submission revision")
    void shouldUpdateTrainingConsentOnRevision() {
        SubmissionRequest request = SubmissionRequest.builder()
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(1)
                .trainingConsent(false)
                .build();

        Submission existingSubmission = Submission.builder()
                .id(5L)
                .user(studentUser)
                .studentId("N210001")
                .week(1)
                .year(YearLevel.E1)
                .section(1)
                .trainingConsent(true)
                .trainingConsentAt(java.time.Instant.now())
                .storagePath("submissions/week-1/sec-1/N210001")
                .version(1)
                .status(SubmissionStatus.SUBMITTED)
                .files(new ArrayList<>())
                .build();

        when(submissionRepository.findAllByUserIdAndWeekAndYearAndSection(1L, 1, YearLevel.E1, 1))
                .thenReturn(List.of(existingSubmission));
        when(submissionRepository.saveAndFlush(any(Submission.class))).thenAnswer(inv -> inv.getArgument(0));

        MockMultipartFile updatedCFile = new MockMultipartFile("files", "solution.c", "text/x-c", "int main() { return 1; }".getBytes());

        SubmissionResponse response = submissionService.submitAssignment(studentUser, request, List.of(updatedCFile));

        assertThat(response.getVersion()).isEqualTo(2);
        assertThat(response.getTrainingConsent()).isFalse();
        assertThat(response.getTrainingConsentAt()).isNull();
    }

    private static User admin() {
        return User.builder().id(999L).role(Role.ADMIN).email("admin@rguktn.ac.in").build();
    }
}
