package com.selva.authportal.service;

import com.selva.authportal.dto.ChangePasswordRequest;
import com.selva.authportal.dto.UpdateProfileRequest;
import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.exception.InvalidCredentialsException;
import com.selva.authportal.exception.InvalidSubmissionException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.UserCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service managing user profile details and password changes.
 * Enforces security constraints:
 * - Prevents role or email alteration through self-service profile APIs
 * - Strictly forbids local password operations on Google OAuth accounts
 */
@Slf4j
@Service
public class ProfileService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final ProfileDatabaseLookupService profileDatabaseLookupService;
    private UserCacheService userCacheService;

    /** Null only in unit tests. */
    @Autowired(required = false)
    private StudentRosterService roster;
    @Autowired(required = false)
    private AuditService audit;

    @Autowired
    public ProfileService(UserRepository userRepository,
                          PasswordEncoder passwordEncoder,
                          ProfileDatabaseLookupService profileDatabaseLookupService,
                          UserCacheService userCacheService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.profileDatabaseLookupService = profileDatabaseLookupService;
        this.userCacheService = userCacheService != null ? userCacheService : new UserCacheService();
    }

    // Compatibility constructors for standalone test instantiations
    public ProfileService(UserRepository userRepository, PasswordEncoder passwordEncoder) {
        this(userRepository, passwordEncoder, new ProfileDatabaseLookupService(userRepository), new UserCacheService());
    }

    public ProfileService(UserRepository userRepository, PasswordEncoder passwordEncoder, UserCacheService userCacheService) {
        this(userRepository, passwordEncoder, new ProfileDatabaseLookupService(userRepository), userCacheService);
    }

    /**
     * Retrieves current user profile.
     * Transaction-free on the common in-memory path: maps the existing User entity
     * directly into UserResponse without acquiring a database connection.
     * On missing or incomplete user entities, delegates to the transactional
     * ProfileDatabaseLookupService through a Spring proxy boundary.
     */
    public UserResponse getProfile(User user) {
        if (isFullyPopulated(user)) {
            return official(UserResponse.fromEntity(user));
        }
        if (user == null || user.getId() == null) {
            throw new ResourceNotFoundException("User not found with id: " + (user != null ? user.getId() : "null"));
        }
        User fresh = profileDatabaseLookupService.fetchUserById(user.getId());
        return official(UserResponse.fromEntity(fresh));
    }

    /** Shows a student's name and class as the college recorded them. */
    private UserResponse official(UserResponse profile) {
        return roster != null && profile.getRole() == Role.STUDENT ? roster.applyVerifiedStudentProfile(profile) : profile;
    }

    private boolean isFullyPopulated(User user) {
        return user != null
                && user.getId() != null
                && user.getEmail() != null
                && user.getRole() != null;
    }

    /**
     * Updates display name and avatar picture.
     * Email and Role remain strictly immutable.
     */
    @Transactional
    public UserResponse updateProfile(User user, UpdateProfileRequest request) {
        User existing = userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Your account was not found."));

        existing.setName(request.getName().trim());
        if (request.getProfilePicture() != null) {
            existing.setProfilePicture(request.getProfilePicture().trim());
        }
        // A student's class comes from the college roster, never from the student.
        boolean ownClass = existing.getRole() != Role.STUDENT;
        if (ownClass && request.getBranch() != null) {
            existing.setBranch(request.getBranch().trim());
        }
        if (ownClass && request.getAcademicYear() != null) {
            existing.setAcademicYear(request.getAcademicYear().trim());
        }
        if (ownClass && request.getSection() != null) {
            existing.setSection(request.getSection().trim());
        }

        User saved = userRepository.save(existing);
        if (userCacheService != null) {
            userCacheService.evict(saved.getEmail());
        }
        log.info("profile_updated user_id={}", saved.getId());
        return official(UserResponse.fromEntity(saved));
    }

    /**
     * Changes password for local email/password authenticated accounts.
     * Throws an exception if user authenticated via Google OAuth.
     * Ends every other session and returns the user for issuing a new one.
     */
    @Transactional
    public User changePassword(User user, ChangePasswordRequest request) {
        User existing = userRepository.findById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Your account was not found."));

        // Google OAuth users cannot perform local password change
        if (existing.getPassword() == null) {
            throw new InvalidSubmissionException(
                    "Password cannot be changed for accounts authenticated via Google. Your credentials are managed by Google."
            );
        }

        // Validate current password
        if (!passwordEncoder.matches(request.getCurrentPassword(), existing.getPassword())) {
            throw new InvalidCredentialsException("Current password does not match.");
        }

        // Validate new password confirmation
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            throw new InvalidSubmissionException("New password and confirmation do not match.");
        }

        // Prevent reusing the same password
        if (passwordEncoder.matches(request.getNewPassword(), existing.getPassword())) {
            throw new InvalidSubmissionException("New password cannot be identical to your current password.");
        }

        PasswordRules.check(request.getNewPassword());
        existing.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.saveAndFlush(existing);
        userRepository.endSessions(existing.getId());
        if (userCacheService != null) {
            userCacheService.evict(existing.getEmail());
        }
        existing.setTokenVersion(userRepository.tokenVersion(existing.getId()));
        if (audit != null) audit.done("PASSWORD_CHANGED", "USER", existing.getId(), null);
        log.info("password_changed user_id={}", existing.getId());
        return existing;
    }
}
