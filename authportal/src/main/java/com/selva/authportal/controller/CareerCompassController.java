package com.selva.authportal.controller;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.dto.CareerCompassStatsPageResponse;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.CareerCompassService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.*;

/**
 * Controller tracking student/admin clicks on CSE Career Compass and exposing
 * overview & timestamped click statistics exclusively for administrators.
 */
@RestController
@RequestMapping("/api/career-compass")
@RequiredArgsConstructor
public class CareerCompassController {

    private final CareerCompassService careerCompassService;
    private final UserRepository userRepository;

    /**
     * Records a click event when an authorized user clicks Explore Career Compass.
     */
    @PostMapping("/clicks")
    @PreAuthorize("hasAnyRole('STUDENT', 'ADMIN')")
    public ResponseEntity<CareerCompassClickDetailDTO> recordClick(
            @AuthenticationPrincipal UserDetails userDetails
    ) {
        User currentUser = resolveCurrentUser(userDetails);
        CareerCompassClickDetailDTO recorded = careerCompassService.recordClick(currentUser);
        return ResponseEntity.status(HttpStatus.CREATED).body(recorded);
    }

    /**
     * Returns overview metrics (unique user clicks, total clicks, last click time) for ADMIN.
     */
    @GetMapping("/admin/overview")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<CareerCompassOverviewResponse> getOverview() {
        return ResponseEntity.ok(careerCompassService.getOverview());
    }

    /**
     * Returns paginated timestamped click logs ("ALL") or per-user aggregates ("UNIQUE") for ADMIN.
     */
    @GetMapping("/admin/stats")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<CareerCompassStatsPageResponse> getDetailedStats(
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "15") int size,
            @RequestParam(value = "mode", defaultValue = "ALL") String mode
    ) {
        return ResponseEntity.ok(careerCompassService.getDetailedStats(page, size, mode));
    }

    private User resolveCurrentUser(UserDetails userDetails) {
        if (userDetails instanceof CustomUserDetails customUserDetails) {
            return customUserDetails.getUser();
        }
        return userRepository.findByEmail(userDetails.getUsername())
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + userDetails.getUsername()));
    }
}
