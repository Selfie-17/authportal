package com.selva.authportal.dto;

import com.selva.authportal.model.Role;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Aggregated click statistics per unique user (total times clicked and timestamp bounds).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CareerCompassUniqueUserDTO {

    private Long userId;
    private String userName;
    private String userEmail;
    private Role userRole;
    private long clickCount;
    private Instant firstClickedAt;
    private Instant lastClickedAt;
}
