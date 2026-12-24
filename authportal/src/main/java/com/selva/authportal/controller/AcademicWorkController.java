package com.selva.authportal.controller;

import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.service.StorageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

@RestController
@RequestMapping("/api/academics")
@RequiredArgsConstructor
public class AcademicWorkController {
    private final AcademicWorkService work;
    private final StorageService storage;
    private final JwtService jwt;

    @GetMapping("/upload-config")
    @PreAuthorize("isAuthenticated()")
    public Map<String, Object> uploadConfig() {
        return work.getUploadConfig();
    }

    @GetMapping("/faculty/labs")
    @PreAuthorize("hasRole('TEACHER')")
    public List<Map<String, Object>> facultyLabs(@AuthenticationPrincipal CustomUserDetails principal) {
        return work.facultyLabs(principal.getUser());
    }

    @GetMapping("/submissions/overview")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public Map<String, Object> submissionsOverview(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(required = false) Integer sessionYear,
            @RequestParam(required = false) Integer semester,
            @RequestParam(required = false) String branch,
            @RequestParam(required = false) String engineeringYear,
            @RequestParam(required = false) String section,
            @RequestParam(required = false) Long facultyId,
            @RequestParam(required = false) Long labId,
            @RequestParam(required = false) Long workId,
            @RequestParam(required = false) Integer weekNumber,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "200") int size
    ) {
        return work.submissionsOverview(
                principal.getUser(),
                new AcademicWorkService.SubmissionsOverviewFilter(
                        sessionYear, semester, branch, engineeringYear, section,
                        facultyId, labId, workId, weekNumber, status, search, page, size
                )
        );
    }

    @GetMapping("/submissions/students")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public Map<String, Object> submissionsStudents(
            @AuthenticationPrincipal CustomUserDetails principal,
            @RequestParam(required = false) Integer sessionYear,
            @RequestParam(required = false) Integer semester,
            @RequestParam(required = false) String branch,
            @RequestParam(required = false) String engineeringYear,
            @RequestParam(required = false) String section,
            @RequestParam(required = false) Long facultyId,
            @RequestParam(required = false) Long labId,
            @RequestParam(required = false) Long workId,
            @RequestParam(required = false) Integer weekNumber,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size
    ) {
        return work.submissionsStudents(
                principal.getUser(),
                new AcademicWorkService.SubmissionsOverviewFilter(
                        sessionYear, semester, branch, engineeringYear, section,
                        facultyId, labId, workId, weekNumber, status, search, page, size
                )
        );
    }

    @GetMapping("/labs/{lab}")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public Map<String, Object> lab(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long lab) {
        return work.lab(principal.getUser(), lab);
    }

    @GetMapping("/faculty/labs/{lab}/weeks/{id}")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Object> teacherWeek(@AuthenticationPrincipal CustomUserDetails principal,
                                           @PathVariable long lab, @PathVariable long id) {
        return work.teacherWeek(principal.getUser(), lab, id);
    }

    @PostMapping("/faculty/labs/{lab}/weeks")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Long> create(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long lab,
            @RequestPart AcademicWorkService.WorkInput details, @RequestPart(required = false) MultipartFile workbook) throws IOException {
        return Map.of("id", work.save(principal.getUser(), lab, null, details, workbook));
    }

    @PostMapping("/faculty/labs/{lab}/weeks/next")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Object> createNextWeek(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long lab) {
        return work.createNextWeek(principal.getUser(), lab);
    }

    @PutMapping("/faculty/labs/{lab}/weeks/{id}")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Long> update(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long lab,
            @PathVariable long id, @RequestPart AcademicWorkService.WorkInput details,
            @RequestPart(required = false) MultipartFile workbook) throws IOException {
        return Map.of("id", work.save(principal.getUser(), lab, id, details, workbook));
    }

    @PatchMapping("/faculty/labs/{lab}/weeks/{id}")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Object> updateWeekTitle(@AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable long lab, @PathVariable long id, @RequestBody AcademicWorkService.TitleInput input) {
        return work.updateWeekTitle(principal.getUser(), lab, id, input);
    }

    @PutMapping("/faculty/labs/{lab}/weeks/{id}/publish")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Object> publishWeek(@AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable long lab, @PathVariable long id,
            @RequestBody(required = false) AcademicWorkService.TitleInput input) {
        return work.publishWeek(principal.getUser(), lab, id, input);
    }

    @PutMapping("/faculty/labs/{lab}/weeks/{id}/unpublish")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Object> unpublishWeek(@AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable long lab, @PathVariable long id) {
        return work.unpublishWeek(principal.getUser(), lab, id);
    }

    @DeleteMapping("/faculty/labs/{lab}/weeks/{id}")
    @PreAuthorize("hasRole('TEACHER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteWeek(@AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable long lab, @PathVariable long id) throws IOException {
        work.deleteWeek(principal.getUser(), lab, id);
    }

    @PostMapping("/faculty/weeks/{id}/copy/{lab}")
    @PreAuthorize("hasRole('TEACHER')")
    public Map<String, Long> copy(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long id,
                                  @PathVariable long lab) {
        return Map.of("id", work.copy(principal.getUser(), id, lab));
    }

    @GetMapping("/weeks/{id}/tracker")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public Map<String, Object> tracker(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long id) {
        return work.tracker(principal.getUser(), id);
    }

    @GetMapping("/student/labs")
    @PreAuthorize("hasRole('STUDENT')")
    public List<Map<String, Object>> studentLabs(@AuthenticationPrincipal CustomUserDetails principal, @RequestHeader("Authorization") String auth) {
        return work.studentLabs(actor(principal, auth));
    }

    @GetMapping("/student/labs/{lab}/weeks")
    @PreAuthorize("hasRole('STUDENT')")
    public List<Map<String, Object>> studentWeeks(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long lab) {
        return work.studentWorks(actor(principal, auth), lab);
    }

    @PostMapping("/student/weeks/{id}/submission")
    @PreAuthorize("hasRole('STUDENT')")
    public Map<String, Long> submit(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id, @RequestParam List<MultipartFile> files) throws IOException {
        return Map.of("id", work.submit(actor(principal, auth), id, files));
    }

    @GetMapping("/weeks/{id}/history")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public List<Map<String, Object>> history(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id, @RequestParam(required = false) String studentId) {
        return work.history(actor(principal, auth), id, studentId);
    }

    @PutMapping("/faculty/handins/{id}/review")
    @PreAuthorize("hasRole('TEACHER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void review(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long id,
                       @RequestBody AcademicWorkService.ReviewInput input) {
        work.review(principal.getUser(), id, input);
    }

    @GetMapping("/weeks/{id}/workbook")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<StreamingResponseBody> workbook(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id) {
        return download(work.workbook(actor(principal, auth), id));
    }

    @GetMapping("/weeks/{id}/resources")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public List<Map<String, Object>> resources(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id) {
        return work.listResources(actor(principal, auth), id);
    }

    @PostMapping("/faculty/weeks/{id}/resources")
    @PreAuthorize("hasRole('TEACHER')")
    public List<Map<String, Object>> uploadResources(@AuthenticationPrincipal CustomUserDetails principal,
            @PathVariable long id,
            @RequestParam("files") List<MultipartFile> files,
            @RequestParam(required = false) String resourceType,
            @RequestParam(required = false) String displayName) throws IOException {
        return work.uploadResources(principal.getUser(), id, files, resourceType, displayName);
    }

    @GetMapping("/resources/{resourceId}/download")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<StreamingResponseBody> downloadResource(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long resourceId) {
        return download(work.downloadResource(actor(principal, auth), resourceId));
    }

    @DeleteMapping("/faculty/resources/{resourceId}")
    @PreAuthorize("hasRole('TEACHER')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteResource(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long resourceId) throws IOException {
        work.deleteResource(principal.getUser(), resourceId);
    }

    @GetMapping("/files/{id}")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<StreamingResponseBody> file(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id) {
        return download(work.file(actor(principal, auth), id));
    }

    @GetMapping("/weeks/{id}/resources/zip")
    @PreAuthorize("hasAnyRole('STUDENT','TEACHER','ADMIN')")
    public ResponseEntity<StreamingResponseBody> downloadAllResources(@AuthenticationPrincipal CustomUserDetails principal,
            @RequestHeader("Authorization") String auth, @PathVariable long id) {
        var files = work.resourceZip(actor(principal, auth), id);
        StreamingResponseBody body = output -> {
            try (var zip = new ZipOutputStream(output)) {
                var usedNames = new java.util.HashSet<String>();
                for (var file : files) {
                    String entryName = uniqueZipEntryName(file.filename(), usedNames);
                    zip.putNextEntry(new ZipEntry(entryName));
                    try (var input = storage.openStream(file.key())) { input.transferTo(zip); }
                    zip.closeEntry();
                }
            }
        };
        return attachment("week-" + id + "-materials.zip").body(body);
    }

    private static String uniqueZipEntryName(String rawName, java.util.Set<String> usedNames) {
        String base = (rawName == null || rawName.isBlank()) ? "material" : rawName.replace('\\', '/');
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        if (usedNames.add(base)) return base;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        int suffix = 2;
        while (!usedNames.add(stem + " (" + suffix + ")" + ext)) {
            suffix++;
        }
        return stem + " (" + suffix + ")" + ext;
    }

    @GetMapping("/weeks/{id}/zip")
    @PreAuthorize("hasAnyRole('TEACHER','ADMIN')")
    public ResponseEntity<StreamingResponseBody> zip(@AuthenticationPrincipal CustomUserDetails principal, @PathVariable long id) {
        var files = work.zip(principal.getUser(), id);
        StreamingResponseBody body = output -> {
            try (var zip = new ZipOutputStream(output)) {
                for (var file : files) {
                    zip.putNextEntry(new ZipEntry(file.studentId() + "/" + file.fileId() + "-" + file.filename()));
                    try (var input = storage.openStream(file.key())) { input.transferTo(zip); }
                    zip.closeEntry();
                }
            }
        };
        return attachment("week-submissions.zip").body(body);
    }

    private User actor(CustomUserDetails principal, String auth) {
        User user = principal.getUser();
        if (user.getRole() == Role.STUDENT &&
                (!auth.startsWith("Bearer ") || !Boolean.TRUE.equals(jwt.extractClaim(auth.substring(7).trim(),
                        claims -> claims.get("verifiedEmail", Boolean.class))))) {
            throw new AccessDeniedException("Sign in with your institutional Google account to access assigned labs.");
        }
        return user;
    }

    private ResponseEntity<StreamingResponseBody> download(AcademicWorkService.Download file) {
        StreamingResponseBody body = output -> {
            try (var input = storage.openStream(file.key())) { input.transferTo(output); }
        };
        return attachment(file.filename()).body(body);
    }

    private ResponseEntity.BodyBuilder attachment(String name) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("Content-Disposition", ContentDisposition.attachment().filename(name, StandardCharsets.UTF_8).build().toString())
                .header("Cache-Control", "private, no-store");
    }
}
