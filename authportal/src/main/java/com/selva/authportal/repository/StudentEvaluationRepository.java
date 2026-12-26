package com.selva.authportal.repository;

import com.selva.authportal.model.StudentEvaluation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface StudentEvaluationRepository extends JpaRepository<StudentEvaluation, Long> {

    List<StudentEvaluation> findAllByStudentIdAndWeekAndSemester(String studentId, String week, Integer semester);

    /** Changes of the same report wait for each other. Call it before anything else is read. */
    @Query(value = "SELECT id FROM student_evaluations WHERE student_id = :studentId AND week = :week ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Long> lockReport(@org.springframework.data.repository.query.Param("studentId") String studentId,
                          @org.springframework.data.repository.query.Param("week") String week);

    /** The same for an import of many reports. */
    @Query(value = "SELECT id FROM student_evaluations WHERE student_id IN (:students) AND week IN (:weeks) ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Long> lockReports(@org.springframework.data.repository.query.Param("students") java.util.Collection<String> students,
                           @org.springframework.data.repository.query.Param("weeks") java.util.Collection<String> weeks);

    @Query("SELECT DISTINCT e.semester FROM StudentEvaluation e ORDER BY e.semester")
    List<Integer> findDistinctSemesters();

    List<StudentEvaluation> findByStudentIdInAndWeekInAndSemester(java.util.Collection<String> studentIds,
                                                                  java.util.Collection<String> weeks, Integer semester);

    List<StudentEvaluation> findAllByStudentIdAndWeek(String studentId, String week);

    List<StudentEvaluation> findByStudentId(String studentId);

    List<StudentEvaluation> findByWeek(String week);

    List<StudentEvaluation> findByWeekIgnoreCase(String week);

    List<StudentEvaluation> findAllByOrderByIdAsc();

    @Query("SELECT DISTINCT e.studentId FROM StudentEvaluation e ORDER BY e.studentId ASC")
    List<String> findDistinctStudentIds();

    @Query("SELECT DISTINCT e.week FROM StudentEvaluation e ORDER BY e.weekNumber ASC, e.week ASC")
    List<String> findDistinctWeeks();

    @Query("SELECT DISTINCT e.provider FROM StudentEvaluation e WHERE e.studentId = :studentId AND e.week = :week")
    List<String> findDistinctProvidersByStudentIdAndWeek(@Param("studentId") String studentId, @Param("week") String week);

    /**
     * Lightweight projection representing grid evaluation items.
     * Excludes raw_json (LONGTEXT) and assessment (TEXT) to drastically reduce
     * database transfer size and eliminate network latency in cloud deployment.
     */
    @Query("""
            SELECT new com.selva.authportal.repository.StudentEvaluationRepository$EvaluationSummary(
                   e.id, e.studentId, e.week, e.weekNumber,
                   e.semester, e.courseId,
                   e.sessionYear, e.createdAt,
                   e.sectionId, e.objectiveScore,
                   e.problemUnderstandingScore, e.logicScore,
                   e.variablesScore, e.observationScore,
                   e.totalScore, e.finalScore, e.provider,
                   e.modelName, e.grade, e.status)
            FROM StudentEvaluation e
            WHERE e.semester = :semester
            ORDER BY e.id ASC
            """)
    List<EvaluationSummary> findAllGridSummariesBySemester(@Param("semester") Integer semester);

    /** The same for the classes of one teacher or subject, so the marks of all others are not read. */
    @Query("""
            SELECT new com.selva.authportal.repository.StudentEvaluationRepository$EvaluationSummary(
                   e.id, e.studentId, e.week, e.weekNumber,
                   e.semester, e.courseId,
                   e.sessionYear, e.createdAt,
                   e.sectionId, e.objectiveScore,
                   e.problemUnderstandingScore, e.logicScore,
                   e.variablesScore, e.observationScore,
                   e.totalScore, e.finalScore, e.provider,
                   e.modelName, e.grade, e.status)
            FROM StudentEvaluation e
            WHERE e.semester = :semester AND e.studentId IN :students
            ORDER BY e.id ASC
            """)
    List<EvaluationSummary> findGridSummariesOfStudents(@Param("semester") Integer semester, @Param("students") java.util.Collection<String> students);

    /** A plain object: the table reads many thousands of them, and interface projections are read by reflection. */
    @lombok.Value
    class EvaluationSummary {
        Long id;
        String studentId;
        String week;
        Integer weekNumber;
        Integer semester;
        Long courseId;
        Integer sessionYear;
        java.time.Instant createdAt;
        String sectionId;
        String objectiveScore;
        String problemUnderstandingScore;
        String logicScore;
        String variablesScore;
        String observationScore;
        String totalScore;
        String finalScore;
        String provider;
        String modelName;
        String grade;
        String status;
    }
}
