package com.selva.authportal.service;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.dto.CareerCompassStatsPageResponse;
import com.selva.authportal.dto.CareerCompassUniqueUserDTO;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.CareerCompassClick;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.CareerCompassClickRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CareerCompassServiceTest {

    @Mock
    private CareerCompassClickRepository clickRepository;

    private CareerCompassService careerCompassService;
    private User studentUser;
    private User teacherUser;

    @BeforeEach
    void setUp() {
        careerCompassService = new CareerCompassService(clickRepository);
        studentUser = User.builder()
                .id(10L)
                .name("Student One")
                .email("n210001@rguktn.ac.in")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        teacherUser = User.builder()
                .id(20L)
                .name("Teacher One")
                .email("teacher@rguktn.ac.in")
                .role(Role.TEACHER)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();
    }

    @Test
    @DisplayName("Should record click for enabled student user")
    void shouldRecordClickForStudent() {
        Instant now = Instant.now();
        when(clickRepository.save(any(CareerCompassClick.class))).thenAnswer(inv -> {
            CareerCompassClick click = inv.getArgument(0);
            click.setId(101L);
            click.setClickedAt(now);
            return click;
        });

        CareerCompassClickDetailDTO dto = careerCompassService.recordClick(studentUser);

        assertThat(dto.getId()).isEqualTo(101L);
        assertThat(dto.getUserId()).isEqualTo(10L);
        assertThat(dto.getUserEmail()).isEqualTo("n210001@rguktn.ac.in");
        assertThat(dto.getUserRole()).isEqualTo(Role.STUDENT);
        assertThat(dto.getClickedAt()).isEqualTo(now);
    }

    @Test
    @DisplayName("Should reject teacher or disabled user from recording Career Compass click")
    void shouldRejectDisallowedUsers() {
        assertThatThrownBy(() -> careerCompassService.recordClick(teacherUser))
                .isInstanceOf(AccessDeniedException.class);

        studentUser.setEnabled(false);
        assertThatThrownBy(() -> careerCompassService.recordClick(studentUser))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("Should return unique user clicks and total clicks overview")
    void shouldReturnOverview() {
        Instant lastClick = Instant.parse("2026-12-13T08:15:00Z");
        CareerCompassOverviewResponse summary = CareerCompassOverviewResponse.builder()
                .uniqueUserClicks(18L)
                .totalClicks(42L)
                .lastClickedAt(lastClick)
                .build();
        when(clickRepository.fetchOverviewSummary()).thenReturn(summary);

        CareerCompassOverviewResponse overview = careerCompassService.getOverview();

        assertThat(overview.getTotalClicks()).isEqualTo(42L);
        assertThat(overview.getUniqueUserClicks()).isEqualTo(18L);
        assertThat(overview.getLastClickedAt()).isEqualTo(lastClick);
    }

    @Test
    @DisplayName("Should return paginated detailed click logs with overview totals")
    void shouldReturnDetailedStatsPage() {
        Instant clickTime = Instant.parse("2026-12-13T08:15:00Z");
        CareerCompassOverviewResponse summary = CareerCompassOverviewResponse.builder()
                .uniqueUserClicks(1L)
                .totalClicks(1L)
                .lastClickedAt(clickTime)
                .build();

        CareerCompassClickDetailDTO detail = CareerCompassClickDetailDTO.builder()
                .id(1L)
                .userId(10L)
                .userName("Student One")
                .userEmail("n210001@rguktn.ac.in")
                .userRole(Role.STUDENT)
                .clickedAt(clickTime)
                .build();

        when(clickRepository.fetchOverviewSummary()).thenReturn(summary);
        when(clickRepository.findAllClickDetails(PageRequest.of(0, 15)))
                .thenReturn(List.of(detail));

        CareerCompassStatsPageResponse stats = careerCompassService.getDetailedStats(0, 15);

        assertThat(stats.getFilterMode()).isEqualTo("ALL");
        assertThat(stats.getTotalClicks()).isEqualTo(1L);
        assertThat(stats.getUniqueUserClicks()).isEqualTo(1L);
        assertThat(stats.getClicks()).hasSize(1);
        assertThat(stats.getUniqueUsers()).isEmpty();
        assertThat(stats.getClicks().get(0).getUserEmail()).isEqualTo("n210001@rguktn.ac.in");
        assertThat(stats.getClicks().get(0).getClickedAt()).isEqualTo(clickTime);
    }

    @Test
    @DisplayName("Should return unique user aggregates with click count and timestamps in UNIQUE mode")
    void shouldReturnUniqueUserStatsPage() {
        Instant firstTime = Instant.parse("2026-12-13T08:00:00Z");
        Instant lastTime = Instant.parse("2026-12-13T08:30:00Z");
        CareerCompassOverviewResponse summary = CareerCompassOverviewResponse.builder()
                .uniqueUserClicks(1L)
                .totalClicks(3L)
                .lastClickedAt(lastTime)
                .build();

        CareerCompassUniqueUserDTO uniqueDto = CareerCompassUniqueUserDTO.builder()
                .userId(10L)
                .userName("Student One")
                .userEmail("n210001@rguktn.ac.in")
                .userRole(Role.STUDENT)
                .clickCount(3L)
                .firstClickedAt(firstTime)
                .lastClickedAt(lastTime)
                .build();

        when(clickRepository.fetchOverviewSummary()).thenReturn(summary);
        when(clickRepository.findUniqueUserClickStats(PageRequest.of(0, 15)))
                .thenReturn(List.of(uniqueDto));

        CareerCompassStatsPageResponse stats = careerCompassService.getDetailedStats(0, 15, "UNIQUE");

        assertThat(stats.getFilterMode()).isEqualTo("UNIQUE");
        assertThat(stats.getUniqueUserClicks()).isEqualTo(1L);
        assertThat(stats.getTotalClicks()).isEqualTo(3L);
        assertThat(stats.getClicks()).isEmpty();
        assertThat(stats.getUniqueUsers()).hasSize(1);
        assertThat(stats.getUniqueUsers().get(0).getClickCount()).isEqualTo(3L);
        assertThat(stats.getUniqueUsers().get(0).getLastClickedAt()).isEqualTo(lastTime);
    }
}
