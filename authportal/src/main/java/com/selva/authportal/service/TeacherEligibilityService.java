package com.selva.authportal.service;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Service responsible for verifying teacher eligibility.
 * Non-student institutional accounts are NOT automatically treated as teachers.
 * A teacher must be on the configured list or be an active entry in the academic_faculty table.
 */
@Service
public class TeacherEligibilityService {

    private final Set<String> allowedTeacherEmails;

    /** Null only in unit tests. */
    private final NamedParameterJdbcTemplate jdbc;

    public TeacherEligibilityService(String allowedEmailsConfig) {
        this(allowedEmailsConfig, null);
    }

    @Autowired
    public TeacherEligibilityService(
            @Value("${app.auth.teacher-allowed-emails:}") String allowedEmailsConfig,
            NamedParameterJdbcTemplate jdbc
    ) {
        this.jdbc = jdbc;
        if (allowedEmailsConfig == null || allowedEmailsConfig.trim().isEmpty()) {
            this.allowedTeacherEmails = Collections.emptySet();
        } else {
            this.allowedTeacherEmails = Arrays.stream(allowedEmailsConfig.split(","))
                    .map(String::trim)
                    .map(String::toLowerCase)
                    .filter(s -> !s.isEmpty())
                    .collect(Collectors.toUnmodifiableSet());
        }
    }

    /**
     * Checks whether an institutional email address is verified as eligible for the TEACHER role.
     *
     * @param email The normalized institutional email address
     * @return true if the email is on the teacher eligibility allowlist, false otherwise
     */
    public boolean isEligibleTeacher(String email) {
        if (email == null) {
            return false;
        }
        String address = email.trim().toLowerCase();
        return allowedTeacherEmails.contains(address) || isActiveFaculty(address);
    }

    private boolean isActiveFaculty(String address) {
        return jdbc != null && !jdbc.queryForList(
                "SELECT id FROM academic_faculty WHERE LOWER(email)=:email AND active=TRUE",
                Map.of("email", address), Long.class).isEmpty();
    }
}
