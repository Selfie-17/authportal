package com.selva.authportal.controller;

import com.selva.authportal.dto.CareerCompassClickDetailDTO;
import com.selva.authportal.dto.CareerCompassOverviewResponse;
import com.selva.authportal.dto.CareerCompassStatsPageResponse;
import com.selva.authportal.dto.CareerCompassUniqueUserDTO;
import com.selva.authportal.exception.GlobalExceptionHandler;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import com.selva.authportal.service.CareerCompassService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.MethodParameter;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class CareerCompassControllerTest {

    private MockMvc mockMvc;

    @Mock
    private CareerCompassService careerCompassService;

    @Mock
    private UserRepository userRepository;

    private CustomUserDetails adminUserDetails;

    @BeforeEach
    void setUp() {
        User adminUser = User.builder()
                .id(1L)
                .name("Portal Admin")
                .email("admin@rguktn.ac.in")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build();

        adminUserDetails = new CustomUserDetails(adminUser);
        CareerCompassController controller = new CareerCompassController(careerCompassService, userRepository);

        HandlerMethodArgumentResolver principalResolver = new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter parameter) {
                return parameter.hasParameterAnnotation(AuthenticationPrincipal.class);
            }

            @Override
            public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                          NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
                return adminUserDetails;
            }
        };

        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(principalResolver)
                .build();
    }

    @Test
    @DisplayName("Should record click event and return 201 Created")
    void shouldRecordClick() throws Exception {
        Instant now = Instant.parse("2026-12-13T08:15:00Z");
        CareerCompassClickDetailDTO dto = CareerCompassClickDetailDTO.builder()
                .id(5L)
                .userId(1L)
                .userName("Portal Admin")
                .userEmail("admin@rguktn.ac.in")
                .userRole(Role.ADMIN)
                .clickedAt(now)
                .build();

        when(careerCompassService.recordClick(any())).thenReturn(dto);

        mockMvc.perform(post("/api/career-compass/clicks"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(5))
                .andExpect(jsonPath("$.userEmail").value("admin@rguktn.ac.in"));
    }

    @Test
    @DisplayName("Should return unique user clicks and total clicks overview")
    void shouldReturnOverview() throws Exception {
        CareerCompassOverviewResponse overview = CareerCompassOverviewResponse.builder()
                .uniqueUserClicks(12L)
                .totalClicks(27L)
                .lastClickedAt(Instant.parse("2026-12-13T08:15:00Z"))
                .build();

        when(careerCompassService.getOverview()).thenReturn(overview);

        mockMvc.perform(get("/api/career-compass/admin/overview"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uniqueUserClicks").value(12))
                .andExpect(jsonPath("$.totalClicks").value(27));
    }

    @Test
    @DisplayName("Should return detailed timestamped click logs")
    void shouldReturnDetailedStats() throws Exception {
        Instant clickTime = Instant.parse("2026-12-13T08:15:00Z");
        CareerCompassStatsPageResponse pageResponse = CareerCompassStatsPageResponse.builder()
                .uniqueUserClicks(1L)
                .totalClicks(2L)
                .lastClickedAt(clickTime)
                .clicks(List.of(
                        CareerCompassClickDetailDTO.builder()
                                .id(10L)
                                .userId(2L)
                                .userName("Student Demo")
                                .userEmail("n210001@rguktn.ac.in")
                                .userRole(Role.STUDENT)
                                .clickedAt(clickTime)
                                .build()
                ))
                .currentPage(0)
                .totalPages(1)
                .totalElements(1L)
                .build();

        when(careerCompassService.getDetailedStats(0, 15, "ALL")).thenReturn(pageResponse);

        mockMvc.perform(get("/api/career-compass/admin/stats")
                        .param("page", "0")
                        .param("size", "15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.uniqueUserClicks").value(1))
                .andExpect(jsonPath("$.totalClicks").value(2))
                .andExpect(jsonPath("$.clicks[0].userEmail").value("n210001@rguktn.ac.in"));
    }

    @Test
    @DisplayName("Should return unique user aggregated stats when mode=UNIQUE")
    void shouldReturnUniqueUserStats() throws Exception {
        Instant clickTime = Instant.parse("2026-12-13T08:15:00Z");
        CareerCompassStatsPageResponse uniqueResponse = CareerCompassStatsPageResponse.builder()
                .filterMode("UNIQUE")
                .uniqueUserClicks(1L)
                .totalClicks(4L)
                .lastClickedAt(clickTime)
                .clicks(List.of())
                .uniqueUsers(List.of(
                        CareerCompassUniqueUserDTO.builder()
                                .userId(2L)
                                .userName("Student Demo")
                                .userEmail("n210001@rguktn.ac.in")
                                .userRole(Role.STUDENT)
                                .clickCount(4L)
                                .firstClickedAt(clickTime)
                                .lastClickedAt(clickTime)
                                .build()
                ))
                .currentPage(0)
                .totalPages(1)
                .totalElements(1L)
                .build();

        when(careerCompassService.getDetailedStats(0, 15, "UNIQUE")).thenReturn(uniqueResponse);

        mockMvc.perform(get("/api/career-compass/admin/stats")
                        .param("page", "0")
                        .param("size", "15")
                        .param("mode", "UNIQUE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterMode").value("UNIQUE"))
                .andExpect(jsonPath("$.uniqueUsers[0].clickCount").value(4))
                .andExpect(jsonPath("$.uniqueUsers[0].userEmail").value("n210001@rguktn.ac.in"));
    }
}
