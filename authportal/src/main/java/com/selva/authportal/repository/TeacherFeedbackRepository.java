package com.selva.authportal.repository;

import com.selva.authportal.model.TeacherFeedback;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TeacherFeedbackRepository extends JpaRepository<TeacherFeedback, Long>,
        org.springframework.data.jpa.repository.JpaSpecificationExecutor<TeacherFeedback> {

    List<TeacherFeedback> findByStudentIdAndWeekAndSemester(String studentId, String week, Integer semester);

    List<TeacherFeedback> findBySemester(Integer semester);

    List<TeacherFeedback> findBySemesterAndStudentIdIn(Integer semester, java.util.Collection<String> students);

    List<TeacherFeedback> findByStudentId(String studentId);

    List<TeacherFeedback> findByStudentIdIn(java.util.Collection<String> studentIds);
}
