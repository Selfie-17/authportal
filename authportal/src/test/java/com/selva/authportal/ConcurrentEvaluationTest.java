package com.selva.authportal;

import com.selva.authportal.dto.ScoreUpdateRequest;
import com.selva.authportal.dto.TeacherFeedbackRequest;
import com.selva.authportal.exception.ConflictException;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.EvaluationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Two people, or two open pages, can never overwrite each other's marks or feedback without noticing. */
@SpringBootTest
class ConcurrentEvaluationTest {

    private static final String ID = "N340001";

    @Autowired private EvaluationService evaluations;
    @Autowired private UserRepository users;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    private User admin;

    @BeforeEach
    void setUp() throws Exception {
        clean();
        admin = users.save(User.builder().name("Marks Admin").email("versions.a@example.test").role(Role.ADMIN)
                .authProvider(AuthProvider.LOCAL).enabled(true).build());
        for (String provider : List.of("gemini", "ollama")) {
            evaluations.processJsonString("{\"students\":{\"" + ID + "\":{\"week\":\"Week 1\",\"final_score\":\"5 / 10\"}}}", provider, 1, 2092, null);
        }
    }

    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM teacher_feedbacks WHERE student_id=?", ID);
        jdbc.update("DELETE FROM student_evaluations WHERE student_id=?", ID);
        jdbc.update("DELETE FROM users WHERE email LIKE 'versions.%'");
    }

    private String marksVersion() {
        return evaluations.getStudentReport(ID, "Week 1", null, 1, 2092, null, admin).getMarksVersion();
    }

    private String saveMark(String mark, String version) {
        return evaluations.updateScore(ScoreUpdateRequest.builder().studentId(ID).week("Week 1").semester(1).sessionYear(2092)
                .finalScore(mark).version(version).build(), admin.getEmail(), admin).getMarksVersion();
    }

    private String saveFeedback(String text, String version) {
        return evaluations.saveFeedback(TeacherFeedbackRequest.builder().studentId(ID).week("Week 1").semester(1).sessionYear(2092)
                .reviewed(false).feedbackText(text).version(version).build(), admin.getEmail(), admin).getVersion();
    }

    private List<String> stored() {
        return jdbc.queryForList("SELECT DISTINCT final_score FROM student_evaluations WHERE student_id=?", String.class, ID);
    }

    @Test
    void anOldPageCannotOverwriteNewerMarks() {
        String opened = marksVersion();
        String next = saveMark("7 / 10", opened);
        assertThatThrownBy(() -> saveMark("3 / 10", opened)).isInstanceOf(ConflictException.class);
        assertThat(stored()).containsExactly("7 / 10");
        // The same page can go on, a lost answer can be repeated, and zero is a mark.
        assertThat(saveMark("7 / 10", opened)).isEqualTo(next);
        saveMark("0 / 10", next);
        assertThat(stored()).containsExactly("0 / 10");
    }

    @Test
    void anOldPageCannotOverwriteNewerFeedback() {
        String opened = evaluations.getStudentReport(ID, "Week 1", null, 1, 2092, null, admin).getFeedbackVersion();
        String next = saveFeedback("First", opened);
        assertThatThrownBy(() -> saveFeedback("Second", opened)).isInstanceOf(ConflictException.class);
        assertThat(saveFeedback("First", opened)).isEqualTo(next);
        assertThat(evaluations.getStudentReport(ID, "Week 1", null, 1, 2092, null, admin).getFeedbackVersion()).isEqualTo(next);
        saveFeedback("Third", next);
        assertThat(jdbc.queryForObject("SELECT feedback_text FROM teacher_feedbacks WHERE student_id=?", String.class, ID)).isEqualTo("Third");
        // A change of marks does not make open feedback old.
        String marks = marksVersion();
        saveMark("8 / 10", marks);
        saveFeedback("Fourth", evaluations.getStudentReport(ID, "Week 1", null, 1, 2092, null, admin).getFeedbackVersion());
    }

    @Test
    void ofSimultaneousChangesExactlyOneIsSaved() throws Exception {
        for (int round = 0; round < 5; round++) {
            String marks = marksVersion();
            String feedback = evaluations.getStudentReport(ID, "Week 1", null, 1, 2092, null, admin).getFeedbackVersion();
            List<Callable<Boolean>> calls = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                String mark = round + "." + (i + 1) + " / 10", text = "Round " + round + " text " + i;
                calls.add(() -> saved(() -> saveMark(mark, marks)));
                calls.add(() -> saved(() -> saveFeedback(text, feedback)));
            }
            try (var pool = Executors.newFixedThreadPool(8)) {
                var results = pool.invokeAll(calls);
                int savedMarks = 0, savedFeedback = 0;
                for (int i = 0; i < results.size(); i++) {
                    if (results.get(i).get()) { if (i % 2 == 0) savedMarks++; else savedFeedback++; }
                }
                assertThat(savedMarks).isEqualTo(1);
                assertThat(savedFeedback).isEqualTo(1);
            }
            assertThat(stored()).hasSize(1);
        }
    }

    @Test
    void anImportNeverReplacesMarksThatATeacherSavesAtTheSameTime() throws Exception {
        String opened = marksVersion();
        try (var pool = Executors.newSingleThreadExecutor()) {
            var running = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.Future<?>>();
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                saveMark("9 / 10", opened);
                running.set(pool.submit(() -> evaluations.processJsonString("{\"students\":{\"" + ID
                        + "\":{\"week\":\"Week 1\",\"final_score\":\"2 / 10\"}}}", "gemini", 1, 2092, null)));
                try {
                    Thread.sleep(1500); // the import has started and must wait
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                assertThat(running.get().isDone()).isFalse();
            });
            running.get().get(20, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertThat(stored()).containsExactly("9 / 10");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM student_evaluations WHERE student_id=? AND score_edited_at IS NULL", Integer.class, ID)).isZero();
    }

    private static boolean saved(Runnable save) {
        try {
            save.run();
            return true;
        } catch (ConflictException e) {
            return false;
        }
    }
}
