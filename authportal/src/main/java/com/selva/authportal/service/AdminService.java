package com.selva.authportal.service;

import com.selva.authportal.dto.*;
import com.selva.authportal.exception.InvalidSubmissionException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.UserAlreadyExistsException;
import com.selva.authportal.model.*;
import com.selva.authportal.repository.SubmissionRepository;
import com.selva.authportal.repository.SubmissionSpecification;
import com.selva.authportal.repository.TeacherFeedbackRepository;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.repository.UserSpecification;
import com.selva.authportal.security.UserCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Service managing administrative operations (user provisioning, role management,
 * status toggling, submission oversight, feedback oversight, and physical deletion).
 */
@Slf4j
@Service
public class AdminService {

    private final UserRepository userRepository;
    private final SubmissionRepository submissionRepository;
    private final TeacherFeedbackRepository feedbackRepository;
    private final StorageService storageService;
    private final PasswordEncoder passwordEncoder;
    private UserCacheService userCacheService;

    @Autowired(required = false)
    private org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate jdbc;

    public AdminService(UserRepository userRepository,
                        SubmissionRepository submissionRepository,
                        TeacherFeedbackRepository feedbackRepository,
                        StorageService storageService,
                        PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.submissionRepository = submissionRepository;
        this.feedbackRepository = feedbackRepository;
        this.storageService = storageService;
        this.passwordEncoder = passwordEncoder;
        this.userCacheService = new UserCacheService();
    }

    @Autowired
    public AdminService(UserRepository userRepository,
                        SubmissionRepository submissionRepository,
                        TeacherFeedbackRepository feedbackRepository,
                        StorageService storageService,
                        PasswordEncoder passwordEncoder,
                        UserCacheService userCacheService) {
        this.userRepository = userRepository;
        this.submissionRepository = submissionRepository;
        this.feedbackRepository = feedbackRepository;
        this.storageService = storageService;
        this.passwordEncoder = passwordEncoder;
        this.userCacheService = userCacheService != null ? userCacheService : new UserCacheService();
    }

    /**
     * Lists all system users matching optional search query and role filter.
     */
    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers(String query, Role role) {
        return userRepository.findAll(UserSpecification.withFilters(query, role)).stream()
                .sorted(Comparator.comparing(User::getCreatedAt).reversed())
                .map(UserResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public AdminUsersPageResponse getUsersPage(String query, Role role, int page, int size) {
        PageRequest request = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        Page<UserResponse> users = userRepository.findAll(UserSpecification.withFilters(query, role), request)
                .map(UserResponse::fromEntity);
        return new AdminUsersPageResponse(users.getContent(), users.getTotalElements());
    }

    /**
     * Retrieves an individual user by ID.
     */
    @Transactional(readOnly = true)
    public UserResponse getUserById(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
        return UserResponse.fromEntity(user);
    }

    /**
     * Creates a new user with an administrator-specified role.
     */
    @Transactional
    public UserResponse createUser(CreateUserRequest request) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();

        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new UserAlreadyExistsException("An account with email " + normalizedEmail + " already exists.");
        }

        String hashedPassword = passwordEncoder.encode(request.getPassword());

        User user = User.builder()
                .name(request.getName().trim())
                .email(normalizedEmail)
                .password(hashedPassword)
                .role(request.getRole())
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        User saved = userRepository.save(user);
        log.info("Admin created new user {} with role {}", normalizedEmail, request.getRole());
        return UserResponse.fromEntity(saved);
    }

    /**
     * Updates a user's system role.
     * Prevents demoting the final remaining administrator in the database.
     */
    @Transactional
    public UserResponse updateUserRole(Long userId, Role newRole, User currentAdmin) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        if (user.getRole() == Role.ADMIN && newRole != Role.ADMIN) {
            long adminCount = userRepository.countByRole(Role.ADMIN);
            if (adminCount <= 1) {
                throw new InvalidSubmissionException("Cannot change role: this is the final remaining administrator in the system.");
            }
        }

        user.setRole(newRole);
        User updated = userRepository.save(user);
        if (userCacheService != null) {
            userCacheService.evict(user.getEmail());
        }
        log.info("Admin {} updated role of user {} to {}", currentAdmin.getEmail(), user.getEmail(), newRole);
        return UserResponse.fromEntity(updated);
    }

    /**
     * Enables or disables a user account.
     * Prevents an administrator from disabling their own account or disabling the final administrator.
     */
    @Transactional
    public UserResponse toggleUserStatus(Long userId, boolean enabled, User currentAdmin) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));

        if (user.getId().equals(currentAdmin.getId()) && !enabled) {
            throw new InvalidSubmissionException("Administrators cannot disable their own active account.");
        }

        if (user.getRole() == Role.ADMIN && !enabled) {
            long adminCount = userRepository.countByRole(Role.ADMIN);
            if (adminCount <= 1) {
                throw new InvalidSubmissionException("Cannot disable the final remaining administrator in the system.");
            }
        }

        user.setEnabled(enabled);
        User updated = userRepository.save(user);
        if (userCacheService != null) {
            userCacheService.evict(user.getEmail());
        }
        log.info("Admin {} changed enabled status of user {} to {}", currentAdmin.getEmail(), user.getEmail(), enabled);
        return UserResponse.fromEntity(updated);
    }

    /**
     * Fetches all submissions across all students with optional filters for admin oversight.
     */
    @Transactional(readOnly = true)
    public List<SubmissionResponse> getAllSubmissions(Integer week, YearLevel year, Integer section, String studentId) {
        return getAllSubmissions(week, year, section, studentId, null, null);
    }

    @Transactional(readOnly = true)
    public List<SubmissionResponse> getAllSubmissions(Integer week, YearLevel year, Integer section, String studentId,
                                                      Integer semester, Integer sessionYear) {
        return getAllSubmissions(week, year, section, studentId, semester, sessionYear, null);
    }

    @Transactional(readOnly = true)
    public List<SubmissionResponse> getAllSubmissions(Integer week, YearLevel year, Integer section, String studentId,
                                                      Integer semester, Integer sessionYear, Long courseId) {
        return submissionRepository.findAll(
                        SubmissionSpecification.withFilters(week, year, section, studentId, semester, sessionYear, courseId)
                ).stream()
                .sorted(Comparator.comparing(Submission::getCreatedAt).reversed())
                .map(SubmissionResponse::fromEntity)
                .collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public SubmissionPageResponse getSubmissionsPage(Integer week, YearLevel year, Integer section, String studentId,
                                                     int page, int size) {
        return getSubmissionsPage(week, year, section, studentId, null, null, null, page, size);
    }

    @Transactional(readOnly = true)
    public SubmissionPageResponse getSubmissionsPage(Integer week, YearLevel year, Integer section, String studentId,
                                                     Integer semester, Integer sessionYear,
                                                     int page, int size) {
        return getSubmissionsPage(week, year, section, studentId, semester, sessionYear, null, page, size);
    }

    @Transactional(readOnly = true)
    public SubmissionPageResponse getSubmissionsPage(Integer week, YearLevel year, Integer section, String studentId,
                                                     Integer semester, Integer sessionYear, Long courseId,
                                                     int page, int size) {
        var request = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        var submissions = submissionRepository.findPageWithDetails(
                SubmissionSpecification.withFilters(week, year, section, studentId, semester, sessionYear, courseId), request)
                .map(SubmissionResponse::fromEntity);
        return new SubmissionPageResponse(submissions.getContent(), submissions.getTotalElements());
    }

    @Transactional(readOnly = true)
    public java.util.Map<String, Object> getSubmissionFilters() {
        List<String> years = submissionRepository.findDistinctYears().stream()
                .map(Enum::name)
                .toList();
        List<Integer> sections = submissionRepository.findDistinctSections();
        List<java.util.Map<String, Object>> courses = jdbc != null
                ? jdbc.queryForList("""
                        SELECT id AS courseId, lab_name AS labName, branch, semester, session_year AS sessionYear
                        FROM academic_lab_courses
                        ORDER BY session_year DESC, semester DESC, lab_name, branch
                        """, java.util.Map.of())
                : List.of();
        return java.util.Map.of("years", years, "sections", sections, "courses", courses);
    }

    /**
     * Deletes a submission from the database and cleans up its physical directory on disk.
     */
    @Transactional
    public void deleteSubmission(Long submissionId) {
        Submission submission = submissionRepository.findById(submissionId)
                .orElseThrow(() -> new ResourceNotFoundException("Submission not found with id: " + submissionId));

        // Clean up files in storage
        if (submission.getStoragePath() != null && !submission.getStoragePath().trim().isEmpty()) {
            try {
                storageService.deletePrefix(submission.getStoragePath());
            } catch (IOException e) {
                log.warn("Failed to clean up storage for submission id {}: {}", submissionId, e.getMessage());
            }
        }

        submissionRepository.delete(submission);
        log.info("Deleted submission id {} for student {}", submissionId, submission.getStudentId());
    }

    /**
     * Lists all teacher feedbacks with optional filters for studentId, week, teacherEmail, reviewed, and text query.
     */
    @Transactional(readOnly = true)
    public List<TeacherFeedbackResponse> getAllFeedbacks(String studentId, String week, String teacherEmail, Boolean reviewed, String query) {
        return feedbackRepository.findAll().stream()
                .filter(fb -> {
                    if (studentId != null && !studentId.trim().isEmpty()) {
                        if (fb.getStudentId() == null || !fb.getStudentId().equalsIgnoreCase(studentId.trim())) {
                            return false;
                        }
                    }
                    if (week != null && !week.trim().isEmpty()) {
                        if (fb.getWeek() == null || !fb.getWeek().equalsIgnoreCase(week.trim())) {
                            return false;
                        }
                    }
                    if (teacherEmail != null && !teacherEmail.trim().isEmpty()) {
                        if (fb.getTeacherEmail() == null || !fb.getTeacherEmail().toLowerCase().contains(teacherEmail.trim().toLowerCase())) {
                            return false;
                        }
                    }
                    if (reviewed != null) {
                        if (fb.isReviewed() != reviewed) {
                            return false;
                        }
                    }
                    if (query != null && !query.trim().isEmpty()) {
                        String q = query.trim().toLowerCase();
                        boolean matchId = fb.getStudentId() != null && fb.getStudentId().toLowerCase().contains(q);
                        boolean matchEmail = fb.getTeacherEmail() != null && fb.getTeacherEmail().toLowerCase().contains(q);
                        boolean matchText = fb.getFeedbackText() != null && fb.getFeedbackText().toLowerCase().contains(q);
                        boolean matchWeek = fb.getWeek() != null && fb.getWeek().toLowerCase().contains(q);
                        if (!matchId && !matchEmail && !matchText && !matchWeek) {
                            return false;
                        }
                    }
                    return true;
                })
                .sorted(Comparator.comparing(TeacherFeedback::getUpdatedAt, Comparator.nullsLast(Comparator.naturalOrder())).reversed())
                .map(TeacherFeedbackResponse::fromEntity)
                .collect(Collectors.toList());
    }

    /**
     * Deletes a feedback entry by ID.
     */
    @Transactional
    public void deleteFeedback(Long feedbackId) {
        TeacherFeedback feedback = feedbackRepository.findById(feedbackId)
                .orElseThrow(() -> new ResourceNotFoundException("Feedback not found with id: " + feedbackId));
        feedbackRepository.delete(feedback);
        log.info("Deleted teacher feedback id {} for student {} week {}", feedbackId, feedback.getStudentId(), feedback.getWeek());
    }

    /**
     * Aggregates key system metrics for the administrative dashboard.
     */
    @Transactional(readOnly = true)
    public AdminStatsResponse getSystemStats() {
        UserRepository.AdminCounts counts = userRepository.countAdminStats();
        return AdminStatsResponse.builder()
                .totalUsers(counts.getTotalUsers())
                .studentCount(counts.getStudentCount())
                .teacherCount(counts.getTeacherCount())
                .adminCount(counts.getAdminCount())
                .totalSubmissions(counts.getTotalSubmissions())
                .totalFeedbacks(counts.getTotalFeedbacks())
                .build();
    }
}
