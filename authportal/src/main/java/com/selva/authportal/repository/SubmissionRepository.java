package com.selva.authportal.repository;

import com.selva.authportal.model.Submission;
import com.selva.authportal.model.YearLevel;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Collection;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Spring Data JPA repository for Submission entity.
 * Supports student history queries, duplicate checks, and dynamic teacher filtering.
 */
@Repository
public interface SubmissionRepository extends JpaRepository<Submission, Long>, JpaSpecificationExecutor<Submission> {

    @EntityGraph(attributePaths = {"user", "files"})
    List<Submission> findDistinctByIdIn(Collection<Long> ids);

    default Page<Submission> findPageWithDetails(Specification<Submission> filters, Pageable pageable) {
        // Page the root records first. Fetch-joining a collection in the paged query would page in memory.
        Page<Submission> page = findAll(filters, pageable);
        if (page.isEmpty()) return page;

        var details = findDistinctByIdIn(page.map(Submission::getId).getContent()).stream()
                .collect(Collectors.toMap(Submission::getId, Function.identity()));
        return page.map(submission -> details.getOrDefault(submission.getId(), submission));
    }

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByUserIdOrderByWeekAscCreatedAtDesc(Long userId);

    @EntityGraph(attributePaths = {"files"})
    Optional<Submission> findByIdAndUserId(Long id, Long userId);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findAllByUserIdAndWeekAndYearAndSection(Long userId, Integer week, YearLevel year, Integer section);

    /** First statement of an upload: a student's simultaneous uploads run one after the other. */
    @org.springframework.data.jpa.repository.Query(value = "SELECT id FROM users WHERE id = :id FOR UPDATE", nativeQuery = true)
    Long lockOwner(@org.springframework.data.repository.query.Param("id") Long id);

    @org.springframework.data.jpa.repository.Query(value = "SELECT id FROM submissions WHERE id = :id FOR UPDATE", nativeQuery = true)
    Long lockById(@org.springframework.data.repository.query.Param("id") Long id);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByWeek(Integer week);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByWeekAndSectionOrderByStudentIdAsc(Integer week, Integer section);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByWeekAndYearAndSectionOrderByStudentIdAsc(Integer week, YearLevel year, Integer section);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByStudentIdIgnoreCaseAndWeekOrderByVersionDescUpdatedAtDesc(String studentId, Integer week);

    @EntityGraph(attributePaths = {"files"})
    List<Submission> findByStudentIdIgnoreCaseAndWeekAndSectionOrderByVersionDescUpdatedAtDesc(String studentId, Integer week, Integer section);

    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT s.year FROM Submission s WHERE s.year IS NOT NULL ORDER BY s.year")
    List<YearLevel> findDistinctYears();

    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT s.section FROM Submission s WHERE s.section IS NOT NULL ORDER BY s.section")
    List<Integer> findDistinctSections();
}
