package com.selva.authportal.dto;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * Public user representation.
 * Excludes sensitive data (password hashes, raw tokens, internal secrets).
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserResponse {

    private Long id;
    private String name;
    private String email;
    private Role role;
    private String branch;
    private String academicYear;
    private String section;
    private AuthProvider authProvider;
    private String profilePicture;
    private boolean enabled;
    /** Whether Google has confirmed that this person owns the address. */
    private boolean emailVerified;
    private Instant createdAt;

    public static UserResponse fromEntity(User user) {
        if (user == null) {
            return null;
        }
        return UserResponse.builder()
                .id(user.getId())
                .name(user.getName())
                .email(user.getEmail())
                .role(user.getRole())
                .branch(user.getBranch())
                .academicYear(user.getAcademicYear())
                .section(user.getSection())
                .authProvider(user.getAuthProvider())
                .profilePicture(user.getProfilePicture())
                .enabled(user.isEnabled())
                .emailVerified(user.getGoogleId() != null)
                .createdAt(user.getCreatedAt())
                .build();
    }
}
