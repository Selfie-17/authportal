package com.selva.authportal.service;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class AcademicLabAssignmentTest {
    private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
    private final AcademicAdminService service = new AcademicAdminService(jdbc, mock(EmailRoleResolver.class));
    private final AcademicScope scope = new AcademicScope(2026, 2, "CSE");

    @Test
    void assignsSeveralFacultyAndSectionsWithTwoSetBasedWrites() {
        when(jdbc.queryForList(contains("FROM academic_lab_courses WHERE id"), anyMap(), eq(Long.class))).thenReturn(List.of(1L));
        when(jdbc.queryForList(contains("SELECT s.id FROM academic_sections"), anyMap(), eq(Long.class))).thenReturn(List.of(2L, 3L));
        when(jdbc.queryForList(contains("SELECT id FROM users WHERE id IN"), anyMap(), eq(Long.class))).thenReturn(List.of(8L, 9L));

        service.assignCourse(scope, new AcademicAdminService.LabAssignment(1L, List.of(3L, 2L, 3L), List.of(9L, 8L)));

        var selection = Map.of("session", 2026, "semester", 2, "branch", "CSE", "course", 1L,
                "sections", List.of(2L, 3L), "faculty", List.of(8L, 9L));
        verify(jdbc).queryForList(contains("FROM academic_lab_courses WHERE id"), eq(selection), eq(Long.class));
        verify(jdbc).queryForList(contains("SELECT s.id FROM academic_sections"), eq(selection), eq(Long.class));
        verify(jdbc).queryForList(contains("SELECT id FROM users WHERE id IN"), eq(Map.of("ids", List.of(8L, 9L))), eq(Long.class));
        verify(jdbc).update(contains("INSERT INTO academic_labs"), eq(selection));
        verify(jdbc).update(contains("INSERT INTO academic_lab_faculty"), eq(selection));
        verify(jdbc).update(contains("INSERT IGNORE INTO academic_work"), eq(selection));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void rejectsASectionWithoutStudentsInScope() {
        when(jdbc.queryForList(contains("FROM academic_lab_courses WHERE id"), anyMap(), eq(Long.class))).thenReturn(List.of(1L));
        when(jdbc.queryForList(contains("SELECT s.id FROM academic_sections"), anyMap(), eq(Long.class))).thenReturn(List.of(2L));

        assertThatThrownBy(() -> service.assignCourse(scope,
                new AcademicAdminService.LabAssignment(1L, List.of(2L, 3L), List.of(8L))))
                .hasMessageContaining("Choose sections with students");
        verify(jdbc).queryForList(contains("FROM academic_lab_courses WHERE id"), anyMap(), eq(Long.class));
        verify(jdbc).queryForList(contains("SELECT s.id FROM academic_sections"), anyMap(), eq(Long.class));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void loadsAllFacultyInOneQueryAndOmitsWeekAggregationFromTheAssignmentView() {
        List<Map<String, Object>> labs = new ArrayList<>();
        labs.add(new LinkedHashMap<>(Map.of("id", 5L)));
        labs.add(new LinkedHashMap<>(Map.of("id", 6L)));
        when(jdbc.queryForList(contains("COUNT(e.student_id)"), eq(scope.params()))).thenReturn(List.of());
        when(jdbc.queryForList(contains("SELECT l.id,l.course_id"), eq(scope.params()))).thenReturn(labs);
        when(jdbc.queryForList(contains("SELECT f.lab_id AS labId"), eq(Map.of("labIds", List.of(5L, 6L)))))
                .thenReturn(List.of(Map.of("labId", 5L, "name", "Teacher A"), Map.of("labId", 5L, "name", "Teacher B")));
        when(jdbc.queryForList(contains("SELECT id,lab_name AS name"), eq(scope.params()))).thenReturn(List.of());

        var overview = service.overview(scope, false);

        assertThat(overview).containsEntry("weeks", List.of());
        assertThat(labs.getFirst()).containsEntry("faculty", List.of(
                Map.of("labId", 5L, "name", "Teacher A"), Map.of("labId", 5L, "name", "Teacher B")));
        assertThat(labs.getLast()).containsEntry("faculty", List.of());
        verify(jdbc).queryForList(contains("COUNT(e.student_id)"), eq(scope.params()));
        verify(jdbc).queryForList(contains("SELECT l.id,l.course_id"), eq(scope.params()));
        verify(jdbc).queryForList(contains("SELECT f.lab_id AS labId"), eq(Map.of("labIds", List.of(5L, 6L))));
        verify(jdbc).queryForList(contains("SELECT id,lab_name AS name"), eq(scope.params()));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void activeBranchesMergesAndNormalizesCountsExcludingZeroBranches() {
        when(jdbc.queryForList(contains("active_students"), eq(Map.of()))).thenReturn(List.of(
                Map.of("branch", "cse", "students", 40L),
                Map.of("branch", "CSE", "students", 5L),
                Map.of("branch", "ECE", "students", 0L),
                Map.of("branch", "MTECH", "students", 12L)
        ));

        var result = service.activeBranches();

        assertThat(result).containsExactly(
                Map.of("branch", "CSE", "students", 45L),
                Map.of("branch", "MTECH", "students", 12L)
        );
    }
}
