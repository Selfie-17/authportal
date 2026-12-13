package com.selva.authportal.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.List;

/**
 * Paginated detailed statistics response combining aggregate overview metrics
 * with chronological click log entries.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CareerCompassStatsPageResponse {

    private long uniqueUserClicks;
    private long totalClicks;
    private Instant lastClickedAt;
    private List<CareerCompassClickDetailDTO> clicks;
    private int currentPage;
    private int totalPages;
    private long totalElements;
}
