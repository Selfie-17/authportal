package com.selva.authportal.controller;

import com.selva.authportal.service.ZipDownload;
import com.selva.authportal.service.AdminSubmissionService;
import com.selva.authportal.dto.*;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.model.YearLevel;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.AdminService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Controller exposing role-protected administrative endpoints.
 * Requires ROLE_ADMIN authority for all operations.
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminController {

    private final AdminService adminService;
    private final com.selva.authportal.service.SubmissionService submissionService;
    private final UserRepository userRepository;
    private final com.selva.authportal.service.AuditService auditService;
    private final AdminSubmissionService adminSubmissions;
    private final com.selva.authportal.service.StorageService storage;

    /**
     * Aggregates metrics and counts for the admin dashboard.
     */
    @GetMapping("/stats")
    public ResponseEntity<AdminStatsResponse> getStats() {
        AdminStatsResponse stats = adminService.getSystemStats();
        return ResponseEntity.ok(stats);
    }

    /**
     * Lists system users with optional search query and role filter.
     */
    @GetMapping(value = "/users", params = "!page")
    public ResponseEntity<List<UserResponse>> listUsers(
            @RequestParam(value = "query", required = false) String query,
            @RequestParam(value = "role", required = false) Role role
    ) {
        List<UserResponse> users = adminService.getAllUsers(query, role);
        return ResponseEntity.ok(users);
    }

    @GetMapping(value = "/users", params = "page")
    public ResponseEntity<AdminUsersPageResponse> listUsersPage(
            @RequestParam(value = "query", required = false) String query,
            @RequestParam(value = "role", required = false) Role role,
            @RequestParam("page") int page,
            @RequestParam(value = "size", defaultValue = "8") int size
    ) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid user page or page size. Page size must be between 1 and 100.");
        }
        return ResponseEntity.ok(adminService.getUsersPage(query, role, page, size));
    }

    /**
     * Retrieves an individual user's profile.
     */
    @GetMapping("/users/{id}")
    public ResponseEntity<UserResponse> getUser(@PathVariable("id") Long id) {
        UserResponse user = adminService.getUserById(id);
        return ResponseEntity.ok(user);
    }

    /**
     * Provisions a new user directly with an administrative role assignment.
     */
    @PostMapping("/users")
    public ResponseEntity<UserResponse> createUser(@Valid @RequestBody CreateUserRequest request) {
        UserResponse created = adminService.createUser(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    /**
     * Updates a user's role. Protects against demoting the final administrator.
     */
    @PatchMapping("/users/{id}/role")
    public ResponseEntity<UserResponse> updateUserRole(
            @PathVariable("id") Long id,
            @Valid @RequestBody UpdateRoleRequest request,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        User currentAdmin = resolveCurrentUser(userDetails);
        UserResponse updated = adminService.updateUserRole(id, request.getRole(), currentAdmin);
        return ResponseEntity.ok(updated);
    }

    /**
     * Enables or disables a user account.
     */
    @PatchMapping("/users/{id}/status")
    public ResponseEntity<UserResponse> updateUserStatus(
            @PathVariable("id") Long id,
            @Valid @RequestBody UpdateUserStatusRequest request,
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        User currentAdmin = resolveCurrentUser(userDetails);
        UserResponse updated = adminService.toggleUserStatus(id, request.getEnabled(), currentAdmin);
        return ResponseEntity.ok(updated);
    }

    /**
     * Lists all submissions across the portal with optional filters.
     */
    @GetMapping(value = "/submissions", params = "!page")
    public ResponseEntity<List<SubmissionResponse>> listSubmissions(
            @RequestParam(value = "week", required = false) Integer week,
            @RequestParam(value = "year", required = false) YearLevel year,
            @RequestParam(value = "section", required = false) Integer section,
            @RequestParam(value = "studentId", required = false) String studentId,
            @RequestParam(value = "semester", required = false) Integer semester,
            @RequestParam(value = "sessionYear", required = false) Integer sessionYear,
            @RequestParam(value = "courseId", required = false) Long courseId
    ) {
        List<SubmissionResponse> submissions = (semester == null && sessionYear == null && courseId == null)
                ? adminService.getAllSubmissions(week, year, section, studentId)
                : (courseId == null
                        ? adminService.getAllSubmissions(week, year, section, studentId, semester, sessionYear)
                        : adminService.getAllSubmissions(week, year, section, studentId, semester, sessionYear, courseId));
        return ResponseEntity.ok(submissions);
    }

    @GetMapping(value = "/submissions", params = "page")
    public AdminSubmissionService.Page listSubmissionsPage(
            AdminSubmissionService.Filter filter,
            @RequestParam(value = "sort", defaultValue = "SUBMITTED") AdminSubmissionService.Sort sort,
            @RequestParam(value = "ascending", defaultValue = "false") boolean ascending,
            @RequestParam("page") int page,
            @RequestParam(value = "size", defaultValue = "12") int size
    ) {
        requirePage(page, size);
        return adminSubmissions.page(filter, sort, ascending, page, size);
    }

    private static void requirePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid page or page size. Page size must be between 1 and 100.");
        }
    }

    @GetMapping("/submissions/filters")
    public java.util.Map<String, Object> getSubmissionFilters() {
        return adminSubmissions.filterOptions();
    }

    /** The files of every submission in the filtered list, not only of the page on screen. */
    @GetMapping("/submissions/zip")
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> downloadSubmissionsZip(
            AdminSubmissionService.Filter filter) {
        var items = adminSubmissions.zipItems(filter);
        String name = "week-" + filter.week() + (filter.section() == null ? "" : "-sec-" + filter.section()) + ".zip";
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + name + "\"")
                .header("Cache-Control", "no-store")
                .header("X-Accel-Buffering", "no")
                .contentType(org.springframework.http.MediaType.parseMediaType("application/zip"))
                .body(output -> ZipDownload.write(output, storage, items, "No submitted files match the chosen filters.\n"));
    }

    @DeleteMapping("/submissions/lab/{id}")
    public ApiResponse deleteLabSubmission(@PathVariable("id") long id) {
        adminSubmissions.deleteLabSubmission(id);
        return ApiResponse.builder().success(true).message("Submission deleted successfully.").build();
    }

    /**
     * Deletes a submission record and purges its stored files on disk.
     */
    @DeleteMapping("/submissions/{id}")
    public ResponseEntity<ApiResponse> deleteSubmission(
            @org.springframework.security.core.annotation.AuthenticationPrincipal com.selva.authportal.security.CustomUserDetails principal,
            @PathVariable("id") Long id) {
        submissionService.deleteSubmission(principal.getUser(), id);
        return ResponseEntity.ok(ApiResponse.builder()
                .success(true)
                .message("Submission deleted successfully.")
                .build());
    }

    /**
     * Lists all teacher feedbacks with optional filters for student ID, week, teacher email, reviewed, and query.
     */
    @GetMapping(value = "/feedbacks", params = "!page")
    public ResponseEntity<List<TeacherFeedbackResponse>> listFeedbacks(
            @RequestParam(value = "studentId", required = false) String studentId,
            @RequestParam(value = "week", required = false) String week,
            @RequestParam(value = "teacherEmail", required = false) String teacherEmail,
            @RequestParam(value = "reviewed", required = false) Boolean reviewed,
            @RequestParam(value = "query", required = false) String query
    ) {
        List<TeacherFeedbackResponse> feedbacks = adminService.getAllFeedbacks(studentId, week, teacherEmail, reviewed, query);
        return ResponseEntity.ok(feedbacks);
    }

    @GetMapping(value = "/feedbacks", params = "page")
    public AdminService.FeedbackPage listFeedbacksPage(
            @RequestParam(value = "studentId", required = false) String studentId,
            @RequestParam(value = "week", required = false) String week,
            @RequestParam(value = "teacherEmail", required = false) String teacherEmail,
            @RequestParam(value = "reviewed", required = false) Boolean reviewed,
            @RequestParam(value = "query", required = false) String query,
            @RequestParam("page") int page,
            @RequestParam(value = "size", defaultValue = "50") int size
    ) {
        requirePage(page, size);
        return adminService.getFeedbacksPage(studentId, week, teacherEmail, reviewed, query, page, size);
    }

    /**
     * Deletes a teacher feedback entry by ID.
     */
    @DeleteMapping("/feedbacks/{id}")
    public ResponseEntity<ApiResponse> deleteFeedback(@PathVariable("id") Long id) {
        adminService.deleteFeedback(id);
        return ResponseEntity.ok(ApiResponse.builder()
                .success(true)
                .message("Teacher feedback deleted successfully.")
                .build());
    }

    private User resolveCurrentUser(UserDetails userDetails) {
        if (userDetails instanceof CustomUserDetails customUserDetails) {
            return customUserDetails.getUser();
        }
        return userRepository.findByEmail(userDetails.getUsername())
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userDetails.getUsername()));
    }

    /** Who changed what, newest first. */
    @GetMapping("/audit-events")
    public com.selva.authportal.service.AuditService.Page auditEvents(
            com.selva.authportal.service.AuditService.Filter filter,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return auditService.list(filter, page, size);
    }

    @GetMapping("/audit-events/options")
    public java.util.Map<String, Object> auditOptions() {
        return auditService.options();
    }
}
