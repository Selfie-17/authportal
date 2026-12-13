package com.selva.authportal.service;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.dto.CareerCompassStatsPageResponse;
import com.selva.authportal.dto.CareerCompassUniqueUserDTO;
import com.selva.authportal.model.CareerCompassClick;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.CareerCompassClickRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Service handling CSE Career Compass click recording and administrator analytics.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CareerCompassService {

    public static final String MODE_ALL = "ALL";
    public static final String MODE_UNIQUE = "UNIQUE";

    private final CareerCompassClickRepository clickRepository;

    /**
     * Records a click event on the CSE Career Compass launch button for an authenticated user.
     */
    @Transactional
    public CareerCompassClickDetailDTO recordClick(User user) {
        if (user == null || !user.isEnabled()) {
            throw new AccessDeniedException("User account is invalid or disabled.");
        }
        if (user.getRole() != Role.STUDENT && user.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Only students or admins can access CSE Career Compass.");
        }

        CareerCompassClick saved = clickRepository.save(CareerCompassClick.builder()
                .user(user)
                .build());

        log.debug("Recorded Career Compass click id={} for user={}", saved.getId(), user.getEmail());

        return CareerCompassClickDetailDTO.builder()
                .id(saved.getId())
                .userId(user.getId())
                .userName(user.getName())
                .userEmail(user.getEmail())
                .userRole(user.getRole())
                .clickedAt(saved.getClickedAt())
                .build();
    }

    /**
     * Retrieves aggregate unique user clicks, total clicks, and latest timestamp.
     */
    @Transactional(readOnly = true)
    public CareerCompassOverviewResponse getOverview() {
        CareerCompassOverviewResponse summary = clickRepository.fetchOverviewSummary();
        if (summary == null) {
            return CareerCompassOverviewResponse.builder()
                    .uniqueUserClicks(0L)
                    .totalClicks(0L)
                    .lastClickedAt(null)
                    .build();
        }
        return summary;
    }

    /**
     * Retrieves paginated detailed click audit records (default ALL mode).
     */
    @Transactional(readOnly = true)
    public CareerCompassStatsPageResponse getDetailedStats(int page, int size) {
        return getDetailedStats(page, size, MODE_ALL);
    }

    /**
     * Retrieves paginated analytics filtered by mode ("ALL" click events or "UNIQUE" per-user aggregates)
     * using two single-roundtrip queries (overview summary + scalar DTO page query), eliminating N+1 queries.
     */
    @Transactional(readOnly = true)
    public CareerCompassStatsPageResponse getDetailedStats(int page, int size, String mode) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Invalid stats page or page size. Page size must be between 1 and 100.");
        }

        String filterMode = MODE_UNIQUE.equalsIgnoreCase(mode) ? MODE_UNIQUE : MODE_ALL;
        CareerCompassOverviewResponse overview = getOverview();
        PageRequest pageable = PageRequest.of(page, size);

        if (MODE_UNIQUE.equals(filterMode)) {
            List<CareerCompassUniqueUserDTO> uniqueUsers = clickRepository.findUniqueUserClickStats(pageable);
            long totalElements = overview.getUniqueUserClicks();
            int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / size);

            return CareerCompassStatsPageResponse.builder()
                    .filterMode(MODE_UNIQUE)
                    .uniqueUserClicks(overview.getUniqueUserClicks())
                    .totalClicks(overview.getTotalClicks())
                    .lastClickedAt(overview.getLastClickedAt())
                    .clicks(List.of())
                    .uniqueUsers(uniqueUsers)
                    .currentPage(page)
                    .totalPages(totalPages)
                    .totalElements(totalElements)
                    .build();
        }

        List<CareerCompassClickDetailDTO> clicks = clickRepository.findAllClickDetails(pageable);
        long totalElements = overview.getTotalClicks();
        int totalPages = totalElements == 0 ? 0 : (int) Math.ceil((double) totalElements / size);

        return CareerCompassStatsPageResponse.builder()
                .filterMode(MODE_ALL)
                .uniqueUserClicks(overview.getUniqueUserClicks())
                .totalClicks(overview.getTotalClicks())
                .lastClickedAt(overview.getLastClickedAt())
                .clicks(clicks)
                .uniqueUsers(List.of())
                .currentPage(page)
                .totalPages(totalPages)
                .totalElements(totalElements)
                .build();
    }
}
