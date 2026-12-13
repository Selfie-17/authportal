package com.selva.authportal.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Audit entity recording each click on the CSE Career Compass launch button.
 */
@Entity
@Table(
        name = "career_compass_clicks",
        indexes = {
                @Index(name = "idx_ccc_user_id", columnList = "user_id"),
                @Index(name = "idx_ccc_clicked_at", columnList = "clicked_at")
        }
)
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CareerCompassClick {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "clicked_at", nullable = false, updatable = false)
    private Instant clickedAt;

    @PrePersist
    protected void onCreate() {
        if (this.clickedAt == null) {
            this.clickedAt = Instant.now();
        }
    }
}
