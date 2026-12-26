package com.selva.authportal.model;

import org.hibernate.annotations.DynamicUpdate;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Core User entity representing authenticated accounts in the system.
 */
@Entity
@DynamicUpdate
@Table(
        name = "users",
        indexes = {
                @Index(name = "idx_users_email", columnList = "email"),
                @Index(name = "idx_users_google_id", columnList = "google_id"),
                @Index(name = "idx_users_role", columnList = "role")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 255)
    private String email;

    @Column(nullable = true, length = 255)
    private String password;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "google_id", unique = true, nullable = true, length = 255)
    private String googleId;

    @Column(name = "profile_picture", nullable = true, length = 512)
    private String profilePicture;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 50)
    private Role role;

    @Column(name = "branch", length = 50)
    private String branch;

    @Column(name = "academic_year", length = 50)
    private String academicYear;

    @Column(name = "section", length = 50)
    private String section;

    @Enumerated(EnumType.STRING)
    @Column(name = "auth_provider", nullable = false, length = 50)
    private AuthProvider authProvider;

    @Builder.Default
    @Column(nullable = false)
    private boolean enabled = true;

    /** Raised only through UserRepository.endSessions, so saving a user can never lower it. */
    @Builder.Default
    @Column(name = "token_version", nullable = false, updatable = false)
    private int tokenVersion = 0;

    /** Whether an administrator or the proven owner of the address set the password. */
    @Builder.Default
    @Column(name = "password_confirmed", nullable = false)
    private boolean passwordConfirmed = false;

    /** Whether password sign-in waits for the owner to confirm the password by email. */
    @Builder.Default
    @Column(name = "password_held", nullable = false)
    private boolean passwordHeld = false;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
        this.updatedAt = Instant.now();
        if (this.email != null) {
            this.email = this.email.trim().toLowerCase();
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
        if (this.email != null) {
            this.email = this.email.trim().toLowerCase();
        }
    }
}
