package com.selva.authportal;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.CareerCompassClickRepository;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.CustomUserDetails;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@Transactional
class CareerCompassIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CareerCompassClickRepository clickRepository;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private MockMvc mockMvc;
    private CustomUserDetails studentPrincipal1;
    private CustomUserDetails studentPrincipal2;
    private CustomUserDetails adminPrincipal;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .build();

        User student1 = userRepository.save(User.builder()
                .name("Integration Student 1")
                .email("n219999@rguktn.ac.in")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.LOCAL)
                .enabled(true)
                .build());

        User student2 = userRepository.save(User.builder()
                .name("Integration Student 2")
                .email("n219998@rguktn.ac.in")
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

        studentPrincipal1 = new CustomUserDetails(student1);
        studentPrincipal2 = new CustomUserDetails(student2);
        adminPrincipal = new CustomUserDetails(admin);
    }

    @Test
    @DisplayName("End-to-end click recording, ALL/UNIQUE filters, role security, and zero N+1 query count")
    void shouldServeAllAndUniqueStatsWithoutNPlusOneQueries() throws Exception {
        long baselineTotal = clickRepository.count();

        // Student cannot read admin analytics
        mockMvc.perform(get("/api/career-compass/admin/stats").with(user(studentPrincipal1)))
                .andExpect(status().isForbidden());

        // Record multiple clicks across 2 students
        mockMvc.perform(post("/api/career-compass/clicks").with(user(studentPrincipal1)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/career-compass/clicks").with(user(studentPrincipal1)))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/career-compass/clicks").with(user(studentPrincipal2)))
                .andExpect(status().isCreated());

        Statistics stats = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        // Verify ALL mode executes strictly 2 SQL queries (overview + scalar DTO page), zero N+1
        stats.clear();
        mockMvc.perform(get("/api/career-compass/admin/stats")
                        .param("page", "0")
                        .param("size", "15")
                        .param("mode", "ALL")
                        .with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterMode").value("ALL"))
                .andExpect(jsonPath("$.totalClicks").value(baselineTotal + 3))
                .andExpect(jsonPath("$.clicks").isArray());
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(2L);

        // Verify UNIQUE mode executes strictly 2 SQL queries (overview + grouped DTO page), zero N+1
        stats.clear();
        mockMvc.perform(get("/api/career-compass/admin/stats")
                        .param("page", "0")
                        .param("size", "15")
                        .param("mode", "UNIQUE")
                        .with(user(adminPrincipal)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filterMode").value("UNIQUE"))
                .andExpect(jsonPath("$.totalClicks").value(baselineTotal + 3))
                .andExpect(jsonPath("$.uniqueUsers[?(@.userEmail=='n219999@rguktn.ac.in')].clickCount").value(2))
                .andExpect(jsonPath("$.uniqueUsers[?(@.userEmail=='n219998@rguktn.ac.in')].clickCount").value(1));
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(2L);
    }
}
