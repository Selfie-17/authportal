package com.selva.authportal.dto;

import com.selva.authportal.model.TeacherFeedback;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TeacherFeedbackResponse {
    private Long id;
    private String studentId;
    private String week;
    private Integer semester;
    private Integer sessionYear;
    private Long courseId;
    private boolean reviewed;
    private String feedbackText;
    private String teacherEmail;
    private Instant createdAt;
    private Instant updatedAt;
    private String version;

    public static TeacherFeedbackResponse fromEntity(TeacherFeedback entity) {
        if (entity == null) {
            return null;
        }
        return TeacherFeedbackResponse.builder()
                .id(entity.getId())
                .studentId(entity.getStudentId())
                .week(entity.getWeek())
                .semester(entity.getSemester())
                .sessionYear(entity.effectiveSessionYear())
                .courseId(entity.getCourseId())
                .reviewed(entity.isReviewed())
                .feedbackText(entity.getFeedbackText())
                .teacherEmail(entity.getTeacherEmail())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }
}
