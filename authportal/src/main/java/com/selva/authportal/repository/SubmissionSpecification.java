package com.selva.authportal.repository;

import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.CriteriaBuilder;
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

            // The stored term counts. Older records without one are placed by the date they were created (IST).
            if (sessionYear != null) {
                predicates.add(cb.or(cb.equal(root.get("sessionYear"), sessionYear), cb.and(cb.isNull(root.get("sessionYear")),
                        between(cb, root.get("createdAt"), LocalDate.of(sessionYear, 6, 1), LocalDate.of(sessionYear + 1, 6, 1)))));
            }
            if (semester != null) {
                List<Predicate> terms = new ArrayList<>();
                for (int y = 2020; y <= LocalDate.now(ACADEMIC_ZONE).getYear(); y++) {
                    terms.add(semester == 1
                            ? between(cb, root.get("createdAt"), LocalDate.of(y, 6, 1), LocalDate.of(y, 12, 1))
                            : between(cb, root.get("createdAt"), LocalDate.of(y - 1, 12, 1), LocalDate.of(y, 6, 1)));
                    if (semester == 2) terms.add(between(cb, root.get("createdAt"), LocalDate.of(y, 12, 1), LocalDate.of(y + 1, 6, 1)));
                }
                predicates.add(cb.or(cb.equal(root.get("semester"), semester),
                        cb.and(cb.isNull(root.get("semester")), cb.or(terms.toArray(new Predicate[0])))));
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private static Predicate between(CriteriaBuilder cb, Expression<Instant> created, LocalDate from, LocalDate to) {
        return cb.and(cb.greaterThanOrEqualTo(created, from.atStartOfDay(ACADEMIC_ZONE).toInstant()),
                cb.lessThan(created, to.atStartOfDay(ACADEMIC_ZONE).toInstant()));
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
