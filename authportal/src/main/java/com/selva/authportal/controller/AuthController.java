package com.selva.authportal.controller;

import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Email;
import jakarta.servlet.http.HttpServletRequest;
import com.selva.authportal.service.PasswordRecoveryService;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.dto.ErrorResponse;
import com.selva.authportal.dto.*;
import com.selva.authportal.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

/**
 * Controller handling public authentication endpoints and authenticated user self-queries.
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final PasswordRecoveryService passwordRecovery;

    /** Public sign-up was removed. Older pages that still call this get a clear answer. */
    @PostMapping("/register")
    public ResponseEntity<ErrorResponse> register() {
        return ResponseEntity.status(HttpStatus.GONE).body(ErrorResponse.builder()
                .status(HttpStatus.GONE.value()).code("REGISTRATION_DISABLED")
                .message("Sign-up is closed. Sign in with your institutional Google account, or ask an administrator for an account.")
                .build());
    }

    /** Always gives the same answer, so it cannot be used to find out who has an account. */
    @PostMapping("/password/forgot")
    public ResponseEntity<ApiResponse> forgotPassword(@Valid @RequestBody ForgotPassword request) {
        passwordRecovery.request(request.email());
        return ResponseEntity.accepted().body(ApiResponse.builder().success(true)
                .message("If this account uses a password, a reset link is on its way. It works for 30 minutes.").build());
    }

    @PostMapping("/password/reset")
    public ResponseEntity<ApiResponse> resetPassword(@Valid @RequestBody ResetPassword request) {
        passwordRecovery.reset(request.token(), request.newPassword());
        return ResponseEntity.ok(ApiResponse.builder().success(true)
                .message("Your password was changed. Sign in with the new password.").build());
    }

    public record ForgotPassword(@NotBlank @Email @Size(max = 255) String email) {}

    public record ResetPassword(@NotBlank @Size(max = 200) String token, @NotBlank String newPassword) {}

    /**
     * Public login endpoint for email/password authentication.
     */
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        AuthResponse response = authService.login(request, http.getRemoteAddr());
        return ResponseEntity.ok(response);
    }

    /**
     * Secure one-time code exchange endpoint for OAuth2 flow.
     * Exchanging the temporary authorization code issues an application JWT in the response body.
     */
    @PostMapping("/oauth2/exchange")
    public ResponseEntity<AuthResponse> exchangeOAuthCode(@Valid @RequestBody OAuth2ExchangeRequest request) {
        AuthResponse response = authService.exchangeOAuthCode(request.getCode());
        return ResponseEntity.ok(response);
    }

    /**
     * Returns the currently authenticated user's profile.
     */
    @GetMapping("/me")
    public ResponseEntity<UserResponse> getCurrentUser(@AuthenticationPrincipal UserDetails userDetails) {
        UserResponse response = authService.getCurrentUser(userDetails.getUsername());
        return ResponseEntity.ok(response);
    }

    /**
     * Ends every session of the signed-in user, on all devices.
     */
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse> logout(@AuthenticationPrincipal CustomUserDetails principal) {
        if (principal != null) authService.logout(principal.getUser());
        return ResponseEntity.ok(ApiResponse.builder()
                .success(true)
                .message("Logged out successfully.")
                .build());
    }
}
