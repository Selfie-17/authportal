package com.selva.authportal;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.oauth2.CustomOAuth2UserService;
import com.selva.authportal.security.oauth2.OAuth2UserPrincipal;
import com.selva.authportal.service.EmailRoleResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CustomOAuth2UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private EmailRoleResolver emailRoleResolver;

    @Mock
    private OAuth2User mockOAuth2User;

    private CustomOAuth2UserService customOAuth2UserService;

    @BeforeEach
    void setUp() {
        customOAuth2UserService = new CustomOAuth2UserService(userRepository, emailRoleResolver);
        lenient().when(mockOAuth2User.getAttribute("email_verified")).thenReturn(true);
    }

    @Test
    @DisplayName("Should provision new student user when valid Google student account authenticates")
    void testProcessNewStudentGoogleUser() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("n210921@rguktn.ac.in");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("google-id-12345");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Selva");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn("https://google.com/pic.jpg");

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("n210921@rguktn.ac.in")).thenReturn(true);
        lenient().when(userRepository.findByEmail("n210921@rguktn.ac.in")).thenReturn(Optional.empty());
        lenient().when(emailRoleResolver.resolveOAuthRole("n210921@rguktn.ac.in")).thenReturn(Role.STUDENT);

        User savedUser = User.builder()
                .id(10L)
                .email("n210921@rguktn.ac.in")
                .name("Selva")
                .googleId("google-id-12345")
                .profilePicture("https://google.com/pic.jpg")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.GOOGLE)
                .enabled(true)
                .build();

        lenient().when(userRepository.save(any(User.class))).thenReturn(savedUser);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        assertTrue(result instanceof OAuth2UserPrincipal);
        OAuth2UserPrincipal principal = (OAuth2UserPrincipal) result;
        assertEquals(Role.STUDENT, principal.getUser().getRole());
        assertEquals("google-id-12345", principal.getUser().getGoogleId());
        assertEquals(AuthProvider.GOOGLE, principal.getUser().getAuthProvider());
    }

    @Test
    @DisplayName("Should provision new Google Admin even with non-institutional email (e.g. @gmail.com)")
    void testProcessNewAdminNonInstitutionalDomain() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("admin.one@example.edu");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("google-admin-sub-1");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Admin One");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn(null);

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("admin.one@example.edu")).thenReturn(true);
        lenient().when(userRepository.findByEmail("admin.one@example.edu")).thenReturn(Optional.empty());
        lenient().when(emailRoleResolver.resolveOAuthRole("admin.one@example.edu")).thenReturn(Role.ADMIN);

        User savedUser = User.builder()
                .id(11L)
                .email("admin.one@example.edu")
                .name("Admin One")
                .googleId("google-admin-sub-1")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.GOOGLE)
                .enabled(true)
                .build();

        lenient().when(userRepository.save(any(User.class))).thenReturn(savedUser);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        OAuth2UserPrincipal principal = (OAuth2UserPrincipal) result;
        assertEquals(Role.ADMIN, principal.getUser().getRole());
    }

    @Test
    @DisplayName("Should provision new teacher for non-student @rguktn.ac.in account")
    void testProcessNewTeacherGoogleUser() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("faculty@rguktn.ac.in");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("google-teacher-sub");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Prof. Smith");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn(null);

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("faculty@rguktn.ac.in")).thenReturn(true);
        lenient().when(userRepository.findByEmail("faculty@rguktn.ac.in")).thenReturn(Optional.empty());
        lenient().when(emailRoleResolver.resolveOAuthRole("faculty@rguktn.ac.in")).thenReturn(Role.TEACHER);

        User savedUser = User.builder()
                .id(12L)
                .email("faculty@rguktn.ac.in")
                .name("Prof. Smith")
                .googleId("google-teacher-sub")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.GOOGLE)
                .enabled(true)
                .build();

        lenient().when(userRepository.save(any(User.class))).thenReturn(savedUser);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        OAuth2UserPrincipal principal = (OAuth2UserPrincipal) result;
        assertEquals(Role.TEACHER, principal.getUser().getRole());
    }

    @Test
    void shouldSkipSavingAnUnchangedGoogleUser() {
        String email = "faculty@rguktn.ac.in";
        User existingUser = User.builder().id(12L).email(email).name("Faculty")
                .googleId("google-teacher-sub").profilePicture("https://example.com/avatar.jpg")
                .role(Role.TEACHER).authProvider(AuthProvider.GOOGLE).enabled(true).build();
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn(email);
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn(existingUser.getGoogleId());
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn(existingUser.getName());
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn(existingUser.getProfilePicture());
        lenient().when(emailRoleResolver.isAllowedOAuthEmail(email)).thenReturn(true);
        lenient().when(emailRoleResolver.resolveOAuthRole(email)).thenReturn(Role.TEACHER);
        lenient().when(userRepository.findByEmail(email)).thenReturn(Optional.of(existingUser));

        assertEquals(email, customOAuth2UserService.processOAuth2User(mockOAuth2User).getName());
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should strictly reject unauthorized non-institutional Google account")
    void testRejectUnauthorizedGoogleAccount() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("stranger@gmail.com");
        lenient().when(emailRoleResolver.isAllowedOAuthEmail("stranger@gmail.com")).thenReturn(false);

        assertThrows(
                OAuth2AuthenticationException.class,
                () -> customOAuth2UserService.processOAuth2User(mockOAuth2User)
        );
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("CRITICAL: Existing ADMIN user must NEVER be downgraded during Google OAuth login")
    void testPreserveExistingAdminRole() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("admin@rguktn.ac.in");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("google-admin-sub");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Admin Boss");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn(null);

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("admin@rguktn.ac.in")).thenReturn(true);

        User existingAdmin = User.builder()
                .id(1L)
                .email("admin@rguktn.ac.in")
                .name("Admin Boss")
                .role(Role.ADMIN) // EXISTING ADMIN ROLE
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        lenient().when(userRepository.findByEmail("admin@rguktn.ac.in")).thenReturn(Optional.of(existingAdmin));
        lenient().when(userRepository.save(existingAdmin)).thenReturn(existingAdmin);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        OAuth2UserPrincipal principal = (OAuth2UserPrincipal) result;
        assertEquals(Role.ADMIN, principal.getUser().getRole(), "ADMIN role must be preserved!");
        assertEquals("google-admin-sub", principal.getUser().getGoogleId());
        // Verify role resolver was NEVER invoked for existing admin (no downgrade)
        verify(emailRoleResolver, never()).resolveOAuthRole(any());
    }

    @Test
    @DisplayName("Promote existing student or teacher to ADMIN if their email is in configured Google admin list")
    void testPromoteExistingUserToAdmin() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("admin.two@rguktn.ac.in");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("google-uday-sub");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Admin Two");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn(null);

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("admin.two@rguktn.ac.in")).thenReturn(true);
        lenient().when(emailRoleResolver.isGoogleAdmin("admin.two@rguktn.ac.in")).thenReturn(true);

        User existingUser = User.builder()
                .id(2L)
                .email("admin.two@rguktn.ac.in")
                .name("Admin Two")
                .role(Role.TEACHER) // previously teacher
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        lenient().when(userRepository.findByEmail("admin.two@rguktn.ac.in")).thenReturn(Optional.of(existingUser));
        lenient().when(userRepository.save(existingUser)).thenReturn(existingUser);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        assertEquals(Role.ADMIN, existingUser.getRole(), "User must be promoted to ADMIN!");
    }

    @Test
    @DisplayName("Should reject an address Google has not verified and a different Google identity")
    void testRejectUnverifiedOrMismatchedIdentity() {
        String email = "teacher9@rguktn.ac.in";
        User linked = User.builder().id(9L).email(email).googleId("original-sub").role(Role.TEACHER).enabled(true).build();
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn(email);
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("another-sub");
        lenient().when(userRepository.findByEmail(email)).thenReturn(Optional.of(linked));

        assertThrows(OAuth2AuthenticationException.class, () -> customOAuth2UserService.processOAuth2User(mockOAuth2User));
        assertEquals("original-sub", linked.getGoogleId());

        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("original-sub");
        lenient().when(mockOAuth2User.getAttribute("email_verified")).thenReturn(null);
        assertThrows(OAuth2AuthenticationException.class, () -> customOAuth2UserService.processOAuth2User(mockOAuth2User));
        verify(userRepository, never()).save(any());
    }

    @Test
    @DisplayName("Should safely link Google ID to existing LOCAL account")
    void testSafeAccountLinking() {
        lenient().when(mockOAuth2User.getAttribute("email")).thenReturn("n210921@rguktn.ac.in");
        lenient().when(mockOAuth2User.getAttribute("sub")).thenReturn("new-google-sub-999");
        lenient().when(mockOAuth2User.getAttribute("name")).thenReturn("Selva");
        lenient().when(mockOAuth2User.getAttribute("picture")).thenReturn("https://avatar.png");

        lenient().when(emailRoleResolver.isAllowedOAuthEmail("n210921@rguktn.ac.in")).thenReturn(true);
        lenient().when(emailRoleResolver.isGoogleAdmin("n210921@rguktn.ac.in")).thenReturn(false);
        lenient().when(emailRoleResolver.resolveOAuthRole("n210921@rguktn.ac.in")).thenReturn(Role.STUDENT);

        User existingLocalUser = User.builder()
                .id(5L)
                .email("n210921@rguktn.ac.in")
                .password("$2a$10$existingHash")
                .name("Selva")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL)
                .googleId(null)
                .enabled(true)
                .build();

        lenient().when(userRepository.findByEmail("n210921@rguktn.ac.in")).thenReturn(Optional.of(existingLocalUser));
        lenient().when(userRepository.save(existingLocalUser)).thenReturn(existingLocalUser);

        OAuth2User result = customOAuth2UserService.processOAuth2User(mockOAuth2User);

        assertNotNull(result);
        assertEquals("new-google-sub-999", existingLocalUser.getGoogleId());
        assertEquals("https://avatar.png", existingLocalUser.getProfilePicture());
        assertEquals(Role.STUDENT, existingLocalUser.getRole());
        assertTrue(existingLocalUser.isPasswordHeld(), "An unproven password must wait for its owner");
        verify(userRepository).endSessions(5L);
    }
}
