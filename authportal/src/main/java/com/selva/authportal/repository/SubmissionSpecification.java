package com.selva.authportal.repository;

import com.selva.authportal.model.Submission;
import com.selva.authportal.model.YearLevel;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Dynamic JPA Specification for teacher/admin queries filtering submissions by
 * Week (1–12), Year (E1–E4), Section (1–6), optional Student ID search,
 * Semester (1 or 2), and Academic Session Year (e.g. 2026 for 2026–2027).
 */
public class SubmissionSpecification {

    private static final ZoneId ACADEMIC_ZONE = ZoneId.of("Asia/Kolkata");

    public static Specification<Submission> withFilters(Integer week, YearLevel year, Integer section, String studentId) {
        return withFilters(week, year, section, studentId, null, null);
    }

    public static Specification<Submission> withFilters(
            Integer week,
            YearLevel year,
            Integer section,
            String studentId,
            Integer semester,
            Integer sessionYear
    ) {
        return withFilters(week, year, section, studentId, semester, sessionYear, null);
    }

    public static Specification<Submission> withFilters(
            Integer week,
            YearLevel year,
            Integer section,
            String studentId,
            Integer semester,
            Integer sessionYear,
            Long courseId
    ) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (week != null) {
                predicates.add(cb.equal(root.get("week"), week));
            }
            if (year != null) {
                predicates.add(cb.equal(root.get("year"), year));
            }
            if (section != null) {
                predicates.add(cb.equal(root.get("section"), section));
            }
            if (courseId != null) {
                predicates.add(cb.equal(root.get("courseId"), courseId));
            }
            if (studentId != null && !studentId.trim().isEmpty()) {
                predicates.add(cb.like(cb.upper(root.get("studentId")), "%" + studentId.trim().toUpperCase() + "%"));
            }

            if (sessionYear != null && semester != null) {
                Instant start;
                Instant end;
                if (semester == 1) {
                    // Semester 1: June 1 – Nov 30 (IST)
                    start = LocalDate.of(sessionYear, 6, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                    end = LocalDate.of(sessionYear, 12, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                } else if (semester == 2) {
                    // Semester 2: Dec 1 – May 31 (IST)
                    start = LocalDate.of(sessionYear, 12, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                    end = LocalDate.of(sessionYear + 1, 6, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                } else {
                    start = null;
                    end = null;
                }
                if (start != null) {
                    predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), start));
                    predicates.add(cb.lessThan(root.get("createdAt"), end));
                }
            } else if (sessionYear != null) {
                // Full academic year: June 1 (sessionYear) – May 31 (sessionYear + 1) (IST)
                Instant start = LocalDate.of(sessionYear, 6, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                Instant end = LocalDate.of(sessionYear + 1, 6, 1).atStartOfDay(ACADEMIC_ZONE).toInstant();
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), start));
                predicates.add(cb.lessThan(root.get("createdAt"), end));
            } else if (semester != null) {
                var monthExpr = cb.function("MONTH", Integer.class, root.get("createdAt"));
                if (semester == 1) {
                    predicates.add(monthExpr.in(6, 7, 8, 9, 10, 11));
                } else if (semester == 2) {
                    predicates.add(monthExpr.in(12, 1, 2, 3, 4, 5));
                }
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    public static Specification<Submission> withWeekAndSearch(Integer week, String search) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            if (week != null) {
                predicates.add(cb.equal(root.get("week"), week));
            }
            if (search != null && !search.trim().isEmpty()) {
                String term = "%" + search.trim().toUpperCase() + "%";
                Predicate studentIdPredicate = cb.like(cb.upper(root.get("studentId")), term);
                Predicate userNamePredicate = cb.like(cb.upper(root.get("user").get("name")), term);
                predicates.add(cb.or(studentIdPredicate, userNamePredicate));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }
}
