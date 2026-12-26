package com.selva.authportal.service;

import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;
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

    /** Counts both submission systems the way the submissions list does. */
    @Autowired(required = false)
    private AdminSubmissionService submissions;

    @Autowired(required = false)
    private AuditService audit;

    private void audit(String action, String targetType, Object targetId, String details) {
        if (audit != null) audit.done(action, targetType, targetId, details);
    }

    /** Refuses a change that would leave no administrator able to sign in. */
    private void requireAnotherEnabledAdmin(User target, String message) {
        if (target.getRole() != Role.ADMIN || !target.isEnabled()) return;
        if (userRepository.lockEnabledAdminIds().stream().noneMatch(id -> !id.equals(target.getId()))) {
            throw new InvalidSubmissionException(message);
        }
    }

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

        PasswordRules.check(request.getPassword());
        String hashedPassword = passwordEncoder.encode(request.getPassword());

        User user = User.builder()
                .name(request.getName().trim())
                .email(normalizedEmail)
                .password(hashedPassword)
                .passwordConfirmed(true)
                .role(request.getRole())
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        User saved = userRepository.save(user);
        audit("USER_CREATED", "USER", saved.getId(), "role=" + request.getRole());
        log.info("user_created user_id={} role={}", saved.getId(), request.getRole());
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

        if (newRole != Role.ADMIN) {
            requireAnotherEnabledAdmin(user, "Cannot change role: this is the final remaining administrator in the system.");
        }

        Role previous = user.getRole();
        user.setRole(newRole);
        User updated = userRepository.saveAndFlush(user);
        if (previous != newRole) {
            userRepository.endSessions(userId);
            audit("ROLE_CHANGED", "USER", userId, previous + " to " + newRole);
        }
        if (userCacheService != null) {
            userCacheService.evict(user.getEmail());
        }
        log.info("role_changed user_id={} from={} to={}", userId, previous, newRole);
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

        if (!enabled) {
            requireAnotherEnabledAdmin(user, "Cannot disable the final remaining administrator in the system.");
        }

        boolean previous = user.isEnabled();
        user.setEnabled(enabled);
        User updated = userRepository.saveAndFlush(user);
        if (previous != enabled) {
            userRepository.endSessions(userId);
            audit(enabled ? "USER_ENABLED" : "USER_DISABLED", "USER", userId, null);
        }
        if (userCacheService != null) {
            userCacheService.evict(user.getEmail());
        }
        log.info("user_status_changed user_id={} enabled={}", userId, enabled);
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

    /**
     * Lists all teacher feedbacks with optional filters for studentId, week, teacherEmail, reviewed, and text query.
     */
    @Transactional(readOnly = true)
    public List<TeacherFeedbackResponse> getAllFeedbacks(String studentId, String week, String teacherEmail, Boolean reviewed, String query) {
        return feedbackRepository.findAll(matching(studentId, week, teacherEmail, reviewed, query), NEWEST).stream()
                .map(TeacherFeedbackResponse::fromEntity).toList();
    }

    public record FeedbackPage(List<TeacherFeedbackResponse> feedbacks, long totalItems) {}

    private static final Sort NEWEST = Sort.by(Sort.Direction.DESC, "updatedAt", "id");

    @Transactional(readOnly = true)
    public FeedbackPage getFeedbacksPage(String studentId, String week, String teacherEmail, Boolean reviewed, String query,
                                         int page, int size) {
        var found = feedbackRepository.findAll(matching(studentId, week, teacherEmail, reviewed, query), PageRequest.of(page, size, NEWEST));
        return new FeedbackPage(found.map(TeacherFeedbackResponse::fromEntity).getContent(), found.getTotalElements());
    }

    private static Specification<TeacherFeedback> matching(String studentId, String week, String teacherEmail, Boolean reviewed, String query) {
        return (root, q, cb) -> {
            var parts = new java.util.ArrayList<Predicate>();
            if (given(studentId)) parts.add(cb.equal(root.get("studentId"), studentId.trim()));
            if (given(week)) parts.add(cb.equal(root.get("week"), week.trim()));
            if (given(teacherEmail)) parts.add(cb.like(root.get("teacherEmail"), contains(teacherEmail), '\\'));
            if (reviewed != null) parts.add(cb.equal(root.get("reviewed"), reviewed));
            if (given(query)) {
                parts.add(cb.or(java.util.stream.Stream.of("studentId", "teacherEmail", "feedbackText", "week")
                        .map(field -> cb.like(root.get(field), contains(query), '\\')).toArray(Predicate[]::new)));
            }
            return cb.and(parts.toArray(Predicate[]::new));
        };
    }

    private static boolean given(String value) {
        return value != null && !value.isBlank();
    }

    private static String contains(String value) {
        return "%" + AcademicWorkService.literal(value.trim()) + "%";
    }

    /**
     * Deletes a feedback entry by ID.
     */
    @Transactional
    public void deleteFeedback(Long feedbackId) {
        TeacherFeedback feedback = feedbackRepository.findById(feedbackId)
                .orElseThrow(() -> new ResourceNotFoundException("Feedback not found with id: " + feedbackId));
        if (feedback.isReviewed()) {
            throw new com.selva.authportal.exception.ConflictException(
                    "This feedback is part of a finished review. The teacher must mark it as not reviewed before it can be deleted.");
        }
        feedbackRepository.delete(feedback);
        audit("FEEDBACK_DELETED", "FEEDBACK", feedbackId, feedback.getWeek() + ", semester " + feedback.getSemester());
        log.info("Deleted teacher feedback id={}", feedbackId);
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
                .totalSubmissions(submissions != null ? submissions.count() : counts.getTotalSubmissions())
                .totalFeedbacks(counts.getTotalFeedbacks())
                .build();
    }
}
