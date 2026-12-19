package com.selva.authportal.repository;

import com.selva.authportal.model.TeacherFeedback;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TeacherFeedbackRepository extends JpaRepository<TeacherFeedback, Long> {

    Optional<TeacherFeedback> findByStudentIdAndWeek(String studentId, String week);

    Optional<TeacherFeedback> findByStudentIdAndWeekAndSemester(String studentId, String week, Integer semester);

    Optional<TeacherFeedback> findByStudentIdAndWeekAndSemesterAndCourseId(String studentId, String week, Integer semester, Long courseId);

    Optional<TeacherFeedback> findByStudentIdAndWeekAndSemesterAndCourseIdIsNull(String studentId, String week, Integer semester);

    List<TeacherFeedback> findBySemester(Integer semester);

    List<TeacherFeedback> findBySemesterAndCourseId(Integer semester, Long courseId);

    List<TeacherFeedback> findByStudentId(String studentId);

    List<TeacherFeedback> findByStudentIdIn(java.util.Collection<String> studentIds);
}
