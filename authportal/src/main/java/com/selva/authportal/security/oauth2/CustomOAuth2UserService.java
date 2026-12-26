package com.selva.authportal.security.oauth2;

import org.springframework.beans.factory.annotation.Value;
import com.selva.authportal.service.StudentRosterService;
import com.selva.authportal.service.AuditService;
import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.exception.InvalidInstitutionalEmailException;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.EmailRoleResolver;
import com.selva.authportal.security.UserCacheService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


/**
 * Custom OAuth2 user service processing Google OIDC / OAuth2 logins.
 * Enforces institutional email rules, preserves ADMIN roles, and manages safe account linking.
 */
@Slf4j
@Service
public class CustomOAuth2UserService extends DefaultOAuth2UserService {

    private final UserRepository userRepository;
    private final EmailRoleResolver emailRoleResolver;
    private UserCacheService userCacheService;

    private final StudentRosterService roster;
    private final AuditService audit;
    private final boolean rosterRequired;

    public CustomOAuth2UserService(UserRepository userRepository, EmailRoleResolver emailRoleResolver) {
        this(userRepository, emailRoleResolver, null, null, null, false);
    }

    @Autowired
    public CustomOAuth2UserService(UserRepository userRepository, EmailRoleResolver emailRoleResolver,
                                   UserCacheService userCacheService, StudentRosterService roster, AuditService audit,
                                   @Value("${app.auth.student-roster-required:true}") boolean rosterRequired) {
        this.userRepository = userRepository;
        this.emailRoleResolver = emailRoleResolver;
        this.userCacheService = userCacheService != null ? userCacheService : new UserCacheService();
        this.roster = roster;
        this.audit = audit;
        this.rosterRequired = rosterRequired && roster != null;
    }

    @Override
    @Transactional
    public OAuth2User loadUser(OAuth2UserRequest userRequest) throws OAuth2AuthenticationException {
        OAuth2User oAuth2User = super.loadUser(userRequest);

        try {
            return processOAuth2User(oAuth2User);
        } catch (OAuth2AuthenticationException e) {
            throw e;
        } catch (Exception e) {
            log.error("Error processing OAuth2 user: ", e);
            throw new OAuth2AuthenticationException(
                    new OAuth2Error("oauth_processing_error"),
                    "Google sign-in could not be completed. Please try again."
            );
        }
    }

    @Transactional
    public OAuth2User processOAuth2User(OAuth2User oAuth2User) {
        String email = oAuth2User.getAttribute("email");
        if (email == null || email.trim().isEmpty()) {
            throw refused("invalid_email", "Google did not share an email address.");
        }
        String normalizedEmail = email.trim().toLowerCase();
        Object verified = oAuth2User.getAttribute("email_verified");
        if (!Boolean.TRUE.equals(verified) && !"true".equals(verified)) {
            throw refused("email_not_verified", "Google has not verified this email address.");
        }
        String googleId = oAuth2User.getAttribute("sub");
        if (googleId == null || googleId.isBlank()) {
            throw refused("invalid_identity", "Google did not share an account identifier.");
        }

        User user = userRepository.findByEmail(normalizedEmail).orElse(null);
        if (user == null && !emailRoleResolver.isAllowedOAuthEmail(normalizedEmail)) {
            throw refused("unauthorized_account",
                    "Access denied. Use your institutional account, or ask a portal administrator to add you.");
        }
        String picture = oAuth2User.getAttribute("picture");
        if (picture != null && (picture.length() > 512 || !picture.startsWith("https://"))) picture = null;
        user = user == null
                ? provision(normalizedEmail, googleId, oAuth2User.getAttribute("name"), picture)
                : signIn(user, normalizedEmail, googleId, picture);
        userCacheService.evict(normalizedEmail);
        return new OAuth2UserPrincipal(user, oAuth2User.getAttributes());
    }

    private User signIn(User user, String email, String googleId, String picture) {
        if (user.getGoogleId() != null && !user.getGoogleId().equals(googleId)) {
            log.warn("google_sign_in result=identity_mismatch user_id={}", user.getId());
            throw refused("identity_mismatch",
                    "This email is linked to a different Google account. Ask a portal administrator for help.");
        }
        boolean linking = user.getGoogleId() == null;
        boolean changed = linking;
        if (linking) {
            user.setGoogleId(googleId);
            if (user.getPassword() != null && !user.isPasswordConfirmed()) {
                // Whoever set this password never proved they own the address. The real owner has now
                // signed in, so the password waits until that owner confirms it by email.
                user.setPasswordHeld(true);
            }
        }
        if (picture != null && !picture.isBlank() && !picture.equals(user.getProfilePicture())) {
            user.setProfilePicture(picture);
            changed = true;
        }
        // Roles set by an administrator stay as they are. Only the configured administrators are promoted.
        if (user.getRole() != Role.ADMIN && emailRoleResolver.isGoogleAdmin(email)) {
            if (audit != null) audit.done("ROLE_CHANGED", "USER", user.getId(), user.getRole() + " to ADMIN, configured administrator");
            user.setRole(Role.ADMIN);
            changed = true;
        }
        if (changed) user = userRepository.save(user);
        if (linking && user.isPasswordHeld()) {
            userRepository.flush();
            userRepository.endSessions(user.getId());
        }
        if (linking && audit != null) {
            audit.done("GOOGLE_LINKED", "USER", user.getId(), user.isPasswordHeld() ? "Password held until confirmed" : null);
        }
        log.info("google_sign_in result=success user_id={} role={}", user.getId(), user.getRole());
        return user;
    }

    private User provision(String email, String googleId, String name, String picture) {
        Role role;
        try {
            role = emailRoleResolver.resolveOAuthRole(email);
        } catch (InvalidInstitutionalEmailException e) {
            throw refused("unauthorized_registration", e.getMessage());
        }
        if (role == Role.STUDENT && rosterRequired && !roster.isOnRoster(email)) {
            throw refused("not_on_roster",
                    "Your student ID is not on the portal's roster yet. Ask your department to add you.");
        }
        User.UserBuilder builder = User.builder()
                .email(email)
                .name(name == null || name.isBlank() ? email.split("@")[0] : name)
                .googleId(googleId).profilePicture(picture).role(role)
                .authProvider(AuthProvider.GOOGLE).enabled(true);
        if (role == Role.STUDENT && roster != null) {
            UserResponse official = roster.applyVerifiedStudentProfile(UserResponse.builder().email(email).build());
            builder.branch(official.getBranch()).academicYear(official.getAcademicYear()).section(official.getSection());
        }
        User user = userRepository.save(builder.build());
        if (audit != null) audit.done("USER_PROVISIONED", "USER", user.getId(), "role=" + role);
        log.info("google_sign_in result=account_created user_id={} role={}", user.getId(), role);
        return user;
    }

    private static OAuth2AuthenticationException refused(String code, String message) {
        return new OAuth2AuthenticationException(new OAuth2Error(code), message);
    }
}
