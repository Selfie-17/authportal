package com.selva.authportal;

import com.jayway.jsonpath.JsonPath;
import com.selva.authportal.email.EmailSendResult;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.service.AcademicScope;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.JwtService;
import com.selva.authportal.security.LoginRateLimiter;
import com.selva.authportal.security.oauth2.CustomOAuth2UserService;
import com.selva.authportal.security.oauth2.OAuth2ExchangeCodeStore;
import com.selva.authportal.service.AcademicAdminService;
import com.selva.authportal.service.AcademicWorkService;
import com.selva.authportal.testsupport.LabFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The complete sign-in rules, over HTTP, with real transactions and a synthetic Google identity. */
@SpringBootTest
class AuthenticationFlowTest {

    private static final String PASSWORD = "Synthetic-pass-1";
    private static final AcademicScope SCOPE = new AcademicScope(2090, 1, "CSE");

    @Autowired private WebApplicationContext context;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder encoder;
    @Autowired private NamedParameterJdbcTemplate jdbc;
    @Autowired private CustomOAuth2UserService google;
    @Autowired private OAuth2ExchangeCodeStore codes;
    @Autowired private LoginRateLimiter limiter;
    @Autowired private AcademicWorkService works;
    @Autowired private AcademicAdminService academicAdmin;
    @Autowired private JwtService jwt;
    @Autowired private com.selva.authportal.security.UserCacheService userCache;
    @Autowired private com.selva.authportal.service.PasswordRecoveryService recovery;
    @MockitoBean private EmailService email;
    @MockitoSpyBean private com.selva.authportal.security.CustomUserDetailsService sessions;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean(com.selva.authportal.web.RequestContextFilter.class)).apply(springSecurity()).build();
        limiter.reset();
        when(email.isConfigured()).thenReturn(true);
        when(email.sendEmail(any(), any(), any())).thenReturn(EmailSendResult.builder().success(true).build());
        clean();
    }

    @AfterEach
    void clean() {
        org.mockito.Mockito.reset(sessions);
        userCache.clear();
        for (String sql : List.of(
                "DELETE FROM academic_labs WHERE section_id IN (SELECT id FROM academic_sections WHERE session_year=2090)",
                "DELETE FROM academic_lab_courses WHERE session_year=2090",
                "DELETE FROM academic_enrollments WHERE student_id LIKE 'N29%'",
                "DELETE FROM academic_sections WHERE session_year=2090",
                "DELETE FROM academic_email_challenges WHERE user_id IN (SELECT id FROM users WHERE email LIKE 'auth.%' OR email LIKE 'n29%')",
                "DELETE FROM academic_faculty WHERE email LIKE 'auth.%'",
                "DELETE FROM student_roster WHERE student_id LIKE 'N29%'",
                "DELETE FROM users WHERE email LIKE 'auth.%' OR email LIKE 'n29%'")) {
            jdbc.update(sql, Map.of());
        }
    }

    // --- Password sign-in -----------------------------------------------------------------------

    @Test
    void everyRoleSignsInWithAnExistingPassword() throws Exception {
        for (Role role : Role.values()) {
            String address = role == Role.STUDENT ? "n290001@rguktn.ac.in" : "auth." + role.name().toLowerCase() + "@rguktn.ac.in";
            account(address, role, PASSWORD);
            String token = token(login(address, PASSWORD).andExpect(status().isOk())
                    .andExpect(jsonPath("$.user.role").value(role.name())));
            mvc.perform(as(token, get("/api/auth/me"))).andExpect(status().isOk());
        }
    }

    @Test
    void wrongPasswordUnknownAddressAndDisabledAccountAreRefused() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String wrong = login(user.getEmail(), "wrong-password").andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS")).andReturn().getResponse().getContentAsString();
        String unknown = login("auth.nobody@rguktn.ac.in", "wrong-password").andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(unknown, "$.message")).isEqualTo(JsonPath.<String>read(wrong, "$.message"));

        jdbc.update("UPDATE users SET enabled=FALSE WHERE id=:id", Map.of("id", user.getId()));
        login(user.getEmail(), PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCOUNT_DISABLED"));
    }

    @Test
    void repeatedFailuresAreSlowedOnlyForTheAttacker() throws Exception {
        account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        for (int i = 0; i < 5; i++) loginFrom("203.0.113.9", "auth.one@rguktn.ac.in", "guess-" + i);
        loginFrom("203.0.113.9", "auth.one@rguktn.ac.in", PASSWORD).andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"));
        login("auth.one@rguktn.ac.in", PASSWORD).andExpect(status().isOk());
    }

    // --- Google sign-in -------------------------------------------------------------------------

    @Test
    void rosterStudentApprovedTeacherAndExistingAdministratorSignInWithGoogle() throws Exception {
        roster("N290001", "ECE");
        googleSignIn("n290001@rguktn.ac.in", "sub-student", true);
        User student = users.findByEmail("n290001@rguktn.ac.in").orElseThrow();
        assertThat(student.getRole()).isEqualTo(Role.STUDENT);
        assertThat(student.getBranch()).isEqualTo("ECE");
        String code = codes.createCode(student.getEmail(), true);
        post("/api/auth/oauth2/exchange", null, "{\"code\":\"" + code + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.user.role").value("STUDENT"));

        jdbc.update("INSERT INTO academic_faculty(name, department, email, active) VALUES ('Synthetic Teacher','CSE',:email,TRUE)",
                Map.of("email", "auth.teacher@rguktn.ac.in"));
        googleSignIn("auth.teacher@rguktn.ac.in", "sub-teacher", true);
        assertThat(users.findByEmail("auth.teacher@rguktn.ac.in").orElseThrow().getRole()).isEqualTo(Role.TEACHER);

        // An administrator with an ordinary address, who is not in the configured list, keeps the role.
        account("auth.admin@example.edu", Role.ADMIN, null);
        googleSignIn("auth.admin@example.edu", "sub-admin", true);
        assertThat(users.findByEmail("auth.admin@example.edu").orElseThrow().getRole()).isEqualTo(Role.ADMIN);
    }

    @Test
    void googleSignInRefusesUnprovenUnapprovedAndMismatchedPeople() {
        roster("N290001", "CSE");
        assertRefused("n290001@rguktn.ac.in", "sub-1", false, "email_not_verified");
        assertRefused("n290002@rguktn.ac.in", "sub-2", true, "not_on_roster");
        assertRefused("auth.office@rguktn.ac.in", "sub-3", true, "unauthorized_registration");
        assertRefused("auth.stranger@example.com", "sub-4", true, "unauthorized_account");
        assertRefused("n290001@rguktn.ac.in", null, true, "invalid_identity");
        assertThat(users.findByEmail("auth.office@rguktn.ac.in")).isEmpty();

        googleSignIn("n290001@rguktn.ac.in", "sub-1", true);
        assertRefused("n290001@rguktn.ac.in", "sub-other", true, "identity_mismatch");
    }

    @Test
    void linkingGoogleSuspendsAPasswordNobodyProvedAndRecoveryRestoresIt() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String earlier = token(login(user.getEmail(), PASSWORD));

        googleSignIn(user.getEmail(), "sub-1", true);
        mvc.perform(as(earlier, get("/api/auth/me"))).andExpect(status().isUnauthorized());
        login(user.getEmail(), PASSWORD).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CONFIRMATION_REQUIRED"));
        login(user.getEmail(), "wrong-password").andExpect(status().isUnauthorized());
        assertThat(users.findByEmail(user.getEmail()).orElseThrow().getRole()).isEqualTo(Role.TEACHER);

        post("/api/auth/password/reset", null, resetBody(recoveryToken(user.getEmail()), "Chosen-by-owner-1")).andExpect(status().isOk());
        login(user.getEmail(), "Chosen-by-owner-1").andExpect(status().isOk());
        googleSignIn(user.getEmail(), "sub-1", true);
        login(user.getEmail(), "Chosen-by-owner-1").andExpect(status().isOk());
    }

    @Test
    void aPasswordSetByAnAdministratorKeepsWorkingAfterGoogleIsLinked() throws Exception {
        account("auth.admin@rguktn.ac.in", Role.ADMIN, PASSWORD);
        String admin = token(login("auth.admin@rguktn.ac.in", PASSWORD));
        post("/api/admin/users", admin, """
                {"name":"New Teacher","email":"auth.new@rguktn.ac.in","password":"Given-by-admin-1","role":"TEACHER"}
                """).andExpect(status().is2xxSuccessful());
        login("auth.new@rguktn.ac.in", "Given-by-admin-1").andExpect(status().isOk());
        googleSignIn("auth.new@rguktn.ac.in", "sub-new", true);
        login("auth.new@rguktn.ac.in", "Given-by-admin-1").andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE target_type='USER' AND target_id=:id",
                Map.of("id", users.findByEmail("auth.new@rguktn.ac.in").orElseThrow().getId().toString()), String.class))
                .contains("USER_CREATED", "GOOGLE_LINKED");
    }

    // --- Sign-up, passwords and sessions ----------------------------------------------------------

    @Test
    void publicSignUpIsClosed() throws Exception {
        post("/api/auth/register", null, """
                {"name":"Someone","email":"n290009@rguktn.ac.in","password":"Synthetic-pass-1","role":"ADMIN"}
                """).andExpect(status().isGone());
        assertThat(users.findByEmail("n290009@rguktn.ac.in")).isEmpty();
    }

    @Test
    void changingAPasswordEndsOtherSessionsAndKeepsThisOne() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String here = token(login(user.getEmail(), PASSWORD));
        String elsewhere = token(login(user.getEmail(), PASSWORD));
        String body = "{\"currentPassword\":\"%s\",\"newPassword\":\"%s\",\"confirmPassword\":\"%s\"}";

        post("/api/profile/change-password", here, body.formatted("not-it-at-all", "Another-pass-1", "Another-pass-1"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        post("/api/profile/change-password", here, body.formatted(PASSWORD, "x".repeat(73), "x".repeat(73)))
                .andExpect(status().isBadRequest());
        String renewed = token(post("/api/profile/change-password", here,
                body.formatted(PASSWORD, "Another-pass-1", "Another-pass-1")).andExpect(status().isOk()));

        mvc.perform(as(renewed, get("/api/auth/me"))).andExpect(status().isOk());
        for (String old : List.of(here, elsewhere)) {
            mvc.perform(as(old, get("/api/auth/me"))).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        }
        login(user.getEmail(), PASSWORD).andExpect(status().isUnauthorized());
        login(user.getEmail(), "Another-pass-1").andExpect(status().isOk());
    }

    @Test
    void recoveryLinkWorksOnceAndAnswersTheSameForEveryone() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String session = token(login(user.getEmail(), PASSWORD));
        String known = post("/api/auth/password/forgot", null, "{\"email\":\"" + user.getEmail() + "\"}")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        String unknown = post("/api/auth/password/forgot", null, "{\"email\":\"auth.nobody@rguktn.ac.in\"}")
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(unknown, "$.message")).isEqualTo(JsonPath.<String>read(known, "$.message"));

        String token = tokenFromMail(user.getEmail());
        verify(email, after(300).never()).sendEmail(eq("auth.nobody@rguktn.ac.in"), any(), any());
        assertThat(jdbc.queryForList("SELECT HEX(token_hash) FROM password_reset_tokens WHERE user_id=:id",
                Map.of("id", user.getId()), String.class)).hasSize(1).doesNotContain(token);

        post("/api/auth/password/reset", null, resetBody(token, "short")).andExpect(status().isBadRequest());
        post("/api/auth/password/reset", null, resetBody(token, "Recovered-pass-1")).andExpect(status().isOk());
        post("/api/auth/password/reset", null, resetBody(token, "Recovered-pass-2")).andExpect(status().isBadRequest());
        mvc.perform(as(session, get("/api/auth/me"))).andExpect(status().isUnauthorized());
        login(user.getEmail(), "Recovered-pass-1").andExpect(status().isOk());
    }

    @Test
    void aFailedRecoveryEmailDoesNotUseUpTheNextAttemptAndTheDayHasALimit() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        when(email.sendEmail(eq(user.getEmail()), any(), any())).thenThrow(new IllegalStateException("mail server away"))
                .thenReturn(EmailSendResult.builder().success(true).build());
        post("/api/auth/password/forgot", null, "{\"email\":\"" + user.getEmail() + "\"}").andExpect(status().isAccepted());
        verify(email, timeout(5000)).sendEmail(eq(user.getEmail()), any(), any());
        for (int i = 0; i < 100 && tokens() > 0; i++) Thread.sleep(20);
        assertThat(tokens()).isZero();

        org.springframework.test.util.ReflectionTestUtils.setField(target(recovery), "dailyLimit", 0);
        try {
            post("/api/auth/password/forgot", null, "{\"email\":\"" + user.getEmail() + "\"}").andExpect(status().isAccepted());
            verify(email, after(400).times(1)).sendEmail(eq(user.getEmail()), any(), any());
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(target(recovery), "dailyLimit", 100);
        }
        post("/api/auth/password/forgot", null, "{\"email\":\"" + user.getEmail() + "\"}").andExpect(status().isAccepted());
        verify(email, timeout(5000).times(2)).sendEmail(eq(user.getEmail()), any(), any());
    }

    private static Object target(Object proxy) {
        return org.springframework.test.util.AopTestUtils.getUltimateTargetObject(proxy);
    }

    private int tokens() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_tokens t JOIN users u ON u.id=t.user_id WHERE u.email='auth.one@rguktn.ac.in'", Map.of(), Integer.class);
    }

    @Test
    void anAccountChangedDuringSignInIsNotRememberedInItsOldState() {
        var old = new com.selva.authportal.security.CustomUserDetails(account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD));
        long stamp = userCache.stamp();
        userCache.evict("auth.one@rguktn.ac.in"); // an administrator disables the account at this moment
        userCache.put("auth.one@rguktn.ac.in", old, stamp);
        assertThat(userCache.get("auth.one@rguktn.ac.in")).isNull();
        userCache.put("auth.one@rguktn.ac.in", old, userCache.stamp());
        assertThat(userCache.get("auth.one@rguktn.ac.in")).isNotNull();
    }

    @Test
    void expiredRecoveryLinkIsRefused() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String token = recoveryToken(user.getEmail());
        jdbc.update("UPDATE password_reset_tokens SET expires_ms=1 WHERE user_id=:id", Map.of("id", user.getId()));
        post("/api/auth/password/reset", null, resetBody(token, "Recovered-pass-1")).andExpect(status().isBadRequest());
        login(user.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void logoutRoleChangeAndDeactivationEndSessions() throws Exception {
        User admin = account("auth.admin@rguktn.ac.in", Role.ADMIN, PASSWORD);
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String adminToken = token(login(admin.getEmail(), PASSWORD));

        String first = token(login(user.getEmail(), PASSWORD));
        post("/api/auth/logout", first, "").andExpect(status().isOk());
        mvc.perform(as(first, get("/api/auth/me"))).andExpect(status().isUnauthorized());

        String second = token(login(user.getEmail(), PASSWORD));
        mvc.perform(as(adminToken, patch("/api/admin/users/{id}/role", user.getId()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":\"STUDENT\"}")).andExpect(status().isOk());
        mvc.perform(as(second, get("/api/auth/me"))).andExpect(status().isUnauthorized());

        String third = token(login(user.getEmail(), PASSWORD));
        mvc.perform(as(adminToken, patch("/api/admin/users/{id}/status", user.getId()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).andExpect(status().isOk());
        mvc.perform(as(third, get("/api/auth/me"))).andExpect(status().isUnauthorized());
        login(user.getEmail(), PASSWORD).andExpect(status().isForbidden());
    }

    @Test
    void tokensIssuedBeforeThisVersionStillWorkUntilTheSessionEnds() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String old = jwt.buildToken(Map.of("role", "TEACHER"), user.getEmail(), 60_000);
        mvc.perform(as(old, get("/api/auth/me"))).andExpect(status().isOk());
        post("/api/auth/logout", old, "").andExpect(status().isOk());
        mvc.perform(as(old, get("/api/auth/me"))).andExpect(status().isUnauthorized());
    }

    @Test
    void expiredSessionIs401AndDatabaseFailureIs503() throws Exception {
        User user = account("auth.one@rguktn.ac.in", Role.TEACHER, PASSWORD);
        String expired = new JwtService(context.getEnvironment().getRequiredProperty("app.jwt.secret"), -60_000).generateToken(user);
        mvc.perform(as(expired, get("/api/auth/me"))).andExpect(status().isUnauthorized())
                .andExpect(header().exists("X-Request-Id")).andExpect(jsonPath("$.requestId").exists());

        String valid = token(login(user.getEmail(), PASSWORD));
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("down")).when(sessions).loadUserByUsername(any());
        mvc.perform(as(valid, get("/api/auth/me"))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
        org.mockito.Mockito.reset(sessions);
        mvc.perform(as(valid, get("/api/auth/me"))).andExpect(status().isOk());
    }

    // --- Students ---------------------------------------------------------------------------------

    @Test
    void studentWithAPasswordReachesLabsAfterVerifyingTheirEmail() throws Exception {
        var fixture = new LabFixture(works, academicAdmin, users, jdbc);
        User student = fixture.student("N290001", SCOPE, "E1", "Section 1");
        jdbc.update("UPDATE users SET password=:password WHERE id=:id",
                Map.of("id", student.getId(), "password", encoder.encode(PASSWORD)));

        String session = token(login(student.getEmail(), PASSWORD));
        mvc.perform(as(session, get("/api/academics/student/labs"))).andExpect(status().isForbidden());
        post("/api/academics/student/email-verification", session, "{}").andExpect(status().is2xxSuccessful());
        String code = mail(student.getEmail(), "\\b(\\d{8})\\b");
        String verified = token(post("/api/academics/student/email-verification/confirm", session,
                "{\"code\":\"" + code + "\"}").andExpect(status().isOk()));
        mvc.perform(as(verified, get("/api/academics/student/labs"))).andExpect(status().isOk());

        // The mailbox owner proved the password, so linking Google later leaves it alone.
        googleSignIn(student.getEmail(), "sub-student", true);
        login(student.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void studentCannotChangeTheirClassAndPictureMustBeSecure() throws Exception {
        roster("N290001", "ECE");
        account("n290001@rguktn.ac.in", Role.STUDENT, PASSWORD);
        String session = token(login("n290001@rguktn.ac.in", PASSWORD));
        mvc.perform(as(session, patch("/api/profile")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Someone\",\"branch\":\"CSE\",\"academicYear\":\"E4\",\"section\":\"Section 6\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.branch").value("ECE"))
                .andExpect(jsonPath("$.academicYear").value("E1"));
        assertThat(users.findByEmail("n290001@rguktn.ac.in").orElseThrow().getBranch()).isNull();
        mvc.perform(as(session, patch("/api/profile")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Someone\",\"profilePicture\":\"javascript:alert(1)\"}")).andExpect(status().isBadRequest());
    }

    // --- Helpers ------------------------------------------------------------------------------------

    private User account(String address, Role role, String password) {
        return users.save(User.builder().name("Synthetic " + role).email(address).role(role)
                .password(password == null ? null : encoder.encode(password))
                .authProvider(password == null ? AuthProvider.GOOGLE : AuthProvider.LOCAL).enabled(true).build());
    }

    private void roster(String studentId, String branch) {
        jdbc.update("""
                INSERT INTO student_roster(student_id, name, email, branch, academic_year, section)
                VALUES (:id, 'Synthetic Student', :email, :branch, 'E1', 'Section 1')
                """, Map.of("id", studentId, "email", studentId.toLowerCase() + "@rguktn.ac.in", "branch", branch));
    }

    private void googleSignIn(String address, String subject, boolean verified) {
        Map<String, Object> claims = new HashMap<>(Map.of("email", address, "email_verified", verified, "name", "Synthetic"));
        if (subject != null) claims.put("sub", subject);
        google.processOAuth2User(new DefaultOAuth2User(AuthorityUtils.NO_AUTHORITIES, claims, "email"));
    }

    private void assertRefused(String address, String subject, boolean verified, String code) {
        assertThatThrownBy(() -> googleSignIn(address, subject, verified))
                .isInstanceOfSatisfying(OAuth2AuthenticationException.class,
                        ex -> assertThat(ex.getError().getErrorCode()).isEqualTo(code));
    }

    private String recoveryToken(String address) throws Exception {
        post("/api/auth/password/forgot", null, "{\"email\":\"" + address + "\"}").andExpect(status().isAccepted());
        return tokenFromMail(address);
    }

    private String tokenFromMail(String address) {
        return mail(address, "/reset-password#token=([\\w-]+)");
    }

    private String mail(String address, String pattern) {
        var body = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(email, timeout(5000)).sendEmail(eq(address), any(), body.capture());
        var matcher = Pattern.compile(pattern).matcher(body.getValue());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private static String resetBody(String token, String password) {
        return "{\"token\":\"" + token + "\",\"newPassword\":\"" + password + "\"}";
    }

    private ResultActions login(String address, String password) throws Exception {
        return loginFrom("198.51.100.7", address, password);
    }

    private ResultActions loginFrom(String remote, String address, String password) throws Exception {
        return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/login")
                .with(request -> {
                    request.setRemoteAddr(remote);
                    return request;
                }).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + address + "\",\"password\":\"" + password + "\"}"));
    }

    private ResultActions post(String path, String token, String body) throws Exception {
        var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        return mvc.perform(token == null ? request : as(token, request));
    }

    private static MockHttpServletRequestBuilder as(String token, MockHttpServletRequestBuilder request) {
        return request.header("Authorization", "Bearer " + token);
    }

    private static String token(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.token");
    }
}
