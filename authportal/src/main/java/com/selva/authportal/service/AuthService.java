package com.selva.authportal.service;

import org.springframework.beans.factory.annotation.Value;
import com.selva.authportal.exception.PasswordConfirmationRequiredException;
import com.selva.authportal.exception.TooManyRequestsException;
import com.selva.authportal.dto.AuthResponse;
import com.selva.authportal.dto.LoginRequest;
import com.selva.authportal.dto.UserResponse;
import com.selva.authportal.exception.InvalidCredentialsException;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.exception.UserDisabledException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.security.LoginRateLimiter;
import com.selva.authportal.security.UserCacheService;
import com.selva.authportal.security.UserDatabaseLookupService;
import com.selva.authportal.security.oauth2.OAuth2ExchangeCodeStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Service orchestrating local authentication, and session token issuance.
 */
@Slf4j
@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailRoleResolver emailRoleResolver;
    private final JwtService jwtService;
    private final OAuth2ExchangeCodeStore exchangeCodeStore;
    private final UserDatabaseLookupService userDatabaseLookupService;
    private final StudentRosterService studentRosterService;
    private LoginRateLimiter loginRateLimiter;
    private UserCacheService userCacheService;

    /** Asks for email proof before accepting any password that predates verified accounts. */
    @Value("${app.auth.require-confirmed-passwords:false}")
    private boolean requireConfirmedPasswords;
    /** Hash of a random value nobody knows. */
    private final String unknownAccountHash;

    @Autowired
    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       EmailRoleResolver emailRoleResolver,
                       JwtService jwtService,
                       OAuth2ExchangeCodeStore exchangeCodeStore,
                       UserDatabaseLookupService userDatabaseLookupService,
                       LoginRateLimiter loginRateLimiter,
                       UserCacheService userCacheService,
                       StudentRosterService studentRosterService) {
        this.userRepository = userRepository;
        this.unknownAccountHash = passwordEncoder.encode(java.util.UUID.randomUUID().toString());
        this.passwordEncoder = passwordEncoder;
        this.emailRoleResolver = emailRoleResolver;
        this.jwtService = jwtService;
        this.exchangeCodeStore = exchangeCodeStore;
        this.userDatabaseLookupService = userDatabaseLookupService;
        this.studentRosterService = studentRosterService;
        this.loginRateLimiter = loginRateLimiter != null ? loginRateLimiter : new LoginRateLimiter();
        this.userCacheService = userCacheService != null ? userCacheService : new UserCacheService();
    }

    // Compatibility constructors for standalone test instantiations
    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       EmailRoleResolver emailRoleResolver,
                       JwtService jwtService,
                       OAuth2ExchangeCodeStore exchangeCodeStore) {
        this(userRepository, passwordEncoder, emailRoleResolver, jwtService, exchangeCodeStore,
             new UserDatabaseLookupService(userRepository), new LoginRateLimiter(), new UserCacheService(), null);
    }

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       EmailRoleResolver emailRoleResolver,
                       JwtService jwtService,
                       OAuth2ExchangeCodeStore exchangeCodeStore,
                       LoginRateLimiter loginRateLimiter,
                       UserCacheService userCacheService) {
        this(userRepository, passwordEncoder, emailRoleResolver, jwtService, exchangeCodeStore,
             new UserDatabaseLookupService(userRepository), loginRateLimiter, userCacheService, null);
    }

    /**
     * Authenticates a user using local email and password.
     * Transaction-free at the orchestrator level: User lookup executes in an isolated,
     * short read-only transaction through UserDatabaseLookupService and immediately releases
     * the database connection back to HikariCP before CPU-bound BCrypt password verification
     * and JWT generation execute.
     */
    public AuthResponse login(LoginRequest request) {
        return login(request, "");
    }

    public AuthResponse login(LoginRequest request, String clientAddress) {
        String normalizedEmail = request.getEmail().trim().toLowerCase();

        // 0. Brute-force & rate-limiting check (zero DB)
        long wait = loginRateLimiter.retryAfterSeconds(normalizedEmail, clientAddress);
        if (wait > 0) {
            log.warn("login result=failed reason=too_many_attempts");
            throw new TooManyRequestsException("Too many failed sign-in attempts. Please try again in "
                    + (wait <= 60 ? "one minute." : (wait + 59) / 60 + " minutes."), wait);
        }

        // 1. Locate user via isolated transactional query; connection is checked out for findByEmail
        // and released immediately when UserDatabaseLookupService returns.
        long stamp = userCacheService == null ? 0 : userCacheService.stamp();
        User user = timeLoginStep("database lookup", () ->
                userDatabaseLookupService.findUserByEmail(normalizedEmail).orElse(null));

        // 2. Verify password (CPU-bound BCrypt execution occurs with ZERO database connections held)
        if (user == null || user.getPassword() == null || !timeLoginStep("password verification", () ->
                passwordEncoder.matches(request.getPassword(), user.getPassword()))) {
            if (user == null || user.getPassword() == null) {
                // Take as long as a wrong password would, so timing does not reveal which accounts exist.
                passwordEncoder.matches(request.getPassword(), unknownAccountHash);
            }
            loginRateLimiter.recordFailure(normalizedEmail, clientAddress);
            log.info("login result=failed reason={} user_id={}", user == null ? "unknown_account"
                    : user.getPassword() == null ? "no_password" : "wrong_password", user == null ? "none" : user.getId());
            throw new InvalidCredentialsException("Invalid email or password.");
        }

        // 3. Check account enabled status
        if (!user.isEnabled()) {
            log.info("login result=failed reason=account_disabled user_id={}", user.getId());
            throw new UserDisabledException("Your account is disabled. Please contact administration.");
        }

        // A password that may have been set by someone else needs proof from the address's owner.
        if (user.isPasswordHeld() || (requireConfirmedPasswords && !user.isPasswordConfirmed())) {
            log.info("login result=password_unconfirmed user_id={}", user.getId());
            throw new PasswordConfirmationRequiredException();
        }

        loginRateLimiter.recordSuccess(normalizedEmail, clientAddress);
        log.info("login result=success method=password user_id={} role={}", user.getId(), user.getRole());

        // Warm user cache immediately to avoid DB round-trips on subsequent authenticated requests
        if (userCacheService != null) {
            userCacheService.put(normalizedEmail, new CustomUserDetails(user), stamp);
        }

        // 4. Generate JWT (in-memory CPU work with zero DB connection held)
        String token = jwtService.generateToken(user);

        return AuthResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtService.getExpirationMs() / 1000)
                .user(UserResponse.fromEntity(user))
                .build();
    }

    private <T> T timeLoginStep(String step, Supplier<T> operation) {
        long start = System.nanoTime();
        try {
            return operation.get();
        } finally {
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (elapsedMs >= 1000) {
                log.warn("Slow password login step '{}': {} ms", step, elapsedMs);
            }
        }
    }

    /**
     * Retrieves profile information for the authenticated user.
     */
    @Transactional(readOnly = true)
    public UserResponse getCurrentUser(String email) {
        User user = userRepository.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new ResourceNotFoundException("Your account was not found."));
        UserResponse profile = UserResponse.fromEntity(user);
        return studentRosterService != null && user.getRole() == Role.STUDENT
                ? studentRosterService.applyVerifiedStudentProfile(profile) : profile;
    }

    /** Ends every session of this user, on all devices. */
    @Transactional
    public void logout(User user) {
        userRepository.endSessions(user.getId());
        userCacheService.evict(user.getEmail());
        log.info("logout user_id={}", user.getId());
    }

    /**
     * Exchanges a short-lived, single-use authorization code for an application JWT.
     * Burns the code upon exchange and returns standard AuthResponse.
     */
    public AuthResponse exchangeOAuthCode(String code) {
        var payload = exchangeCodeStore.consumePayload(code)
                .orElseThrow(() -> new InvalidCredentialsException("Invalid or expired OAuth authorization code."));
        String email = payload.email();

        User user = userDatabaseLookupService.findUserByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Your account was not found."));

        if (!user.isEnabled()) {
            throw new UserDisabledException("Your account is disabled. Please contact administration.");
        }

        String token = jwtService.generateToken(user, payload.verifiedEmail());
        log.info("login result=success method=google user_id={} role={}", user.getId(), user.getRole());
        UserResponse profile = UserResponse.fromEntity(user);
        if (payload.verifiedEmail() && user.getRole() == Role.STUDENT && studentRosterService != null) {
            profile = studentRosterService.applyVerifiedStudentProfile(profile);
        }

        return AuthResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .expiresIn(jwtService.getExpirationMs() / 1000)
                .user(profile)
                .build();
    }
}
