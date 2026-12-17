package com.selva.authportal.controller;

import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.security.CustomUserDetails;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
class CompilerAndAnalyticsAuthTest {

    @Autowired
    private WebApplicationContext wac;

    private MockMvc mockMvc;

    @BeforeEach
    void setup() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(wac).apply(springSecurity()).build();
    }

    private Authentication authFor(long id, String email, Role role) {
        User u = User.builder()
                .id(id)
                .name(role.name() + " User")
                .email(email)
                .role(role)
                .enabled(true)
                .authProvider(AuthProvider.LOCAL)
                .build();
        CustomUserDetails details = new CustomUserDetails(u);
        return new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities());
    }

    @Test
    void studentAndTeacherCanCompileButAreForbiddenFromAdminAnalytics() throws Exception {
        Authentication student = authFor(9001L, "n210001@rguktn.ac.in", Role.STUDENT);
        Authentication teacher = authFor(9002L, "teacher@rguktn.ac.in", Role.TEACHER);
        Authentication admin = authFor(9003L, "admin@rguktn.ac.in", Role.ADMIN);

        String runBody = """
                {
                  "language": "c",
                  "entryFile": "main.c",
                  "files": [{"path":"main.c","content":"#include <stdio.h>\\nint main(){printf(\\"OK\\");return 0;}"}],
                  "stdin": ""
                }
                """;

        // Student can run compiler
        mockMvc.perform(post("/api/compiler/run").with(authentication(student))
                        .contentType(MediaType.APPLICATION_JSON).content(runBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.stdout").value("OK"));

        // Teacher can run compiler
        mockMvc.perform(post("/api/compiler/run").with(authentication(teacher))
                        .contentType(MediaType.APPLICATION_JSON).content(runBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        // Student starts a coding session
        MvcResult startRes = mockMvc.perform(post("/api/coding-analytics/sessions/start").with(authentication(student))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"language\":\"c\",\"projectName\":\"workspace\"}"))
                .andExpect(status().isOk())
                .andReturn();
        String json = startRes.getResponse().getContentAsString();
        String sessionId = json.replaceAll(".*\"sessionId\":\"([^\"]+)\".*", "$1");

        // Student & Teacher must get 403 on all ADMIN coding analytics endpoints
        mockMvc.perform(get("/api/admin/coding-analytics/overview").with(authentication(student)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/coding-analytics/overview").with(authentication(teacher)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/coding-analytics/sessions/" + sessionId).with(authentication(student)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/coding-analytics/sessions/" + sessionId + "/export?type=session").with(authentication(teacher)))
                .andExpect(status().isForbidden());

        // Teacher cannot append events to Student's session (session ownership enforced)
        mockMvc.perform(post("/api/coding-analytics/sessions/" + sessionId + "/events").with(authentication(teacher))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"events\":[{\"eventId\":\"e1\",\"sequence\":1,\"timestamp\":1000,\"type\":\"CODE_INSERTED\"}]}"))
                .andExpect(status().isForbidden());

        // Admin CAN view overview, session detail, and export
        mockMvc.perform(get("/api/admin/coding-analytics/overview").with(authentication(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalSessions").isNumber());
        mockMvc.perform(get("/api/admin/coding-analytics/sessions/" + sessionId).with(authentication(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.session.sessionId").value(sessionId));
        mockMvc.perform(get("/api/admin/coding-analytics/sessions/" + sessionId + "/export?type=session").with(authentication(admin)))
                .andExpect(status().isOk());
    }
}
