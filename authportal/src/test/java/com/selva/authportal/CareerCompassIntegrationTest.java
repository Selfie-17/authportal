package com.selva.authportal;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.CareerCompassClickRepository;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class CareerCompassIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CareerCompassClickRepository clickRepository;

    private MockMvc mockMvc;
    private CustomUserDetails studentPrincipal;
    private CustomUserDetails adminPrincipal;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();

        User student = userRepository.save(User.builder()
                .name("Integration Student")
                .email("n219999@rguktn.ac.in")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        User admin = userRepository.save(User.builder()
                .name("Integration Admin")
                .email("career-admin-test@rguktn.ac.in")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        studentPrincipal = new CustomUserDetails(student);
        adminPrincipal = new CustomUserDetails(admin);
    }

    @Test
    @DisplayName("End-to-end click recording, Hibernate JPQL queries, and role security")
    void shouldRecordClickAndServeAdminAnalyticsWithProperAuthorization() throws Exception {
        long baselineTotal = clickRepository.count();

        // Student cannot read admin analytics
        mockMvc.perform(get("/api/career-compass/admin/stats").with(user(studentPrincipal)))
                .andExpect(status().isForbidden());

        // Student records two clicks
        mockMvc.perform(post("/api/career-compass/clicks").with(user(studentPrincipal)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.userEmail").value("n219999@rguktn.ac.in"));

        mockMvc.perform(post("/api/career-compass/clicks").with(user(studentPrincipal)))
                .andExpect(status().isCreated());

        // Admin fetches overview and paginated stats against real MySQL schema
        mockMvc.perform(get("/api/career-compass/admin/overview").with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(baselineTotal + 2));

        mockMvc.perform(get("/api/career-compass/admin/stats")
                        .param("page", "0")
                        .param("size", "15")
                        .with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(baselineTotal + 2))
                .andExpect(jsonPath("$.clicks[0].userEmail").value("n219999@rguktn.ac.in"))
                .andExpect(jsonPath("$.clicks[0].clickedAt").isNotEmpty());
    }
}
