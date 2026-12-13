package com.selva.authportal.dto;

import com.selva.authportal.model.Role;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Detailed click audit event showing which user clicked CSE Career Compass and when.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CareerCompassClickDetailDTO {

    private Long id;
    private Long userId;
    private String userName;
    private String userEmail;
    private Role userRole;
    private Instant clickedAt;
}
