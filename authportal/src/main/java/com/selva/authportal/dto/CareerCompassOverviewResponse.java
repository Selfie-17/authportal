package com.selva.authportal.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * Summary overview metrics for CSE Career Compass click activity.
 */
@Getter
@Setter
@NoArgsConstructor
@Builder
public class CareerCompassOverviewResponse {

    private long uniqueUserClicks;
    private long totalClicks;
    private Instant lastClickedAt;

    public CareerCompassOverviewResponse(long uniqueUserClicks, long totalClicks, Instant lastClickedAt) {
        this.uniqueUserClicks = uniqueUserClicks;
        this.totalClicks = totalClicks;
        this.lastClickedAt = lastClickedAt;
    }

    public CareerCompassOverviewResponse(Long uniqueUserClicks, Long totalClicks, Instant lastClickedAt) {
        this.uniqueUserClicks = uniqueUserClicks != null ? uniqueUserClicks : 0L;
        this.totalClicks = totalClicks != null ? totalClicks : 0L;
        this.lastClickedAt = lastClickedAt;
    }
}
