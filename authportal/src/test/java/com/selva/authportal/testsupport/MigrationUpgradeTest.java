package com.selva.authportal.testsupport;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Upgrades populated older schemas to the current one and checks that existing records survive. */
class MigrationUpgradeTest {

    private static final String BASE_URL = new StandardEnvironment().getProperty("AUTHPORTAL_TEST_DB_URL",
            "jdbc:mysql://127.0.0.1:33306/authportal_test?createDatabaseIfNotExist=true&useSSL=false&serverTimezone=UTC&allowPublicKeyRetrieval=true");

    private JdbcTemplate schema(String name) {
        String url = BASE_URL.replaceFirst("/authportal_test[a-z0-9_]*", "/authportal_test_" + name);
        TestIsolationGuard.requireLocalTestDatabase("url", url);
        var jdbc = new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
        jdbc.execute("DROP DATABASE IF EXISTS authportal_test_" + name);
        return new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
    }

    private void migrate(JdbcTemplate jdbc, String target) {
        Flyway.configure().dataSource(jdbc.getDataSource()).locations("classpath:db/migration")
                .target(target).load().migrate();
    }

    @Test
    void emptyDatabaseReachesTheLatestVersionAndValidates() {
        var jdbc = schema("upgrade_empty");
        var flyway = Flyway.configure().dataSource(jdbc.getDataSource()).locations("classpath:db/migration").load();
        flyway.migrate();
        flyway.validate();
        assertThat(flyway.info().pending()).isEmpty();
    }

    @Test
    void recordsFromVersion12SurviveTheUpgrade() {
        var jdbc = schema("upgrade_v12");
        migrate(jdbc, "12");
        addLegacyRecords(jdbc);
        migrate(jdbc, "latest");

        assertThat(jdbc.queryForMap("SELECT student_id, week, storage_path FROM submissions"))
                .isEqualTo(Map.of("student_id", "N990001", "week", 1, "storage_path", "old/path"));
        assertThat(jdbc.queryForObject("SELECT final_score FROM student_evaluations", String.class)).isEqualTo("8/10");
        assertThat(jdbc.queryForObject("SELECT feedback_text FROM teacher_feedbacks", String.class)).isEqualTo("Good");
        assertThat(jdbc.queryForObject("SELECT original_filename FROM submission_files", String.class)).isEqualTo("a.c");
    }

    @Test
    void recordsFromVersion24SurviveTheUpgrade() {
        var jdbc = schema("upgrade_v24");
        migrate(jdbc, "24");
        addLegacyRecords(jdbc);
        jdbc.execute("INSERT INTO student_roster(student_id,name,email,branch,academic_year,section) VALUES ('N990001','One','n990001@rguktn.ac.in','CSE','E1','1')");
        jdbc.execute("INSERT INTO academic_sections(id,session_year,semester,branch,year_level,section_name) VALUES (900,2090,2,'CSE','E1','1')");
        jdbc.execute("INSERT INTO academic_enrollments VALUES (2090,2,'N990001',900)");
        jdbc.execute("INSERT INTO academic_lab_courses(id,session_year,semester,branch,lab_name) VALUES (900,2090,2,'CSE','Lab')");
        jdbc.execute("INSERT INTO academic_labs(id,section_id,course_id) VALUES (900,900,900)");
        jdbc.execute("UPDATE student_evaluations SET course_id=900, updated_at='2024-03-01 10:00:00'");
        jdbc.execute("UPDATE teacher_feedbacks SET course_id=900, updated_at='2024-03-02 10:00:00'");
        jdbc.execute("""
                INSERT INTO academic_work(id,lab_id,week_number,title,instructions,require_code,require_pdf,allow_late,published_ms)
                VALUES (900,900,1,'W','',TRUE,TRUE,TRUE,1)""");
        jdbc.execute("INSERT INTO academic_work_audience VALUES (900,'N990001')");
        jdbc.execute("INSERT INTO academic_handins(id,work_id,student_id,revision,submitted_ms,late,marks) VALUES (900,900,'N990001',1,5,FALSE,77.5)");
        jdbc.execute("INSERT INTO academic_handin_files(handin_id,storage_key,filename) VALUES (900,'k','a.c')");
        String request = "{\"handins\":[{\"workId\":900,\"studentId\":\"N990001\",\"revision\":1,\"submitted\":true}]}";
        String result = "{\"results\":[{\"workId\":900,\"studentId\":\"N990001\",\"revision\":1,\"status\":\"DRAFT\",\"message\":null,"
                + "\"evaluation\":{\"faculty_view\":{\"experiments\":[{\"marks\":{\"total\":70}},{\"marks\":{\"total\":0}}]}}}]}";
        String job = "INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json,result_json) VALUES (?,900,?,?,'[900]',?,?)";
        jdbc.update(job, "done", 1, "COMPLETED", request, result);
        jdbc.update(job, "waiting", 2, "QUEUED", request, null);
        jdbc.update(job, "waiting-twice", 3, "QUEUED", request, null);
        migrate(jdbc, "latest");

        assertThat(jdbc.queryForObject("SELECT marks FROM academic_handins WHERE id=900", Double.class)).isEqualTo(77.5);
        assertThat(jdbc.queryForObject("SELECT storage_key FROM academic_handin_files", String.class)).isEqualTo("k");
        assertThat(jdbc.queryForObject("SELECT CAST(marks AS CHAR) FROM lab_evaluation_students WHERE job_id='done'", String.class)).isEqualTo("[70, 0]");
        assertThat(jdbc.queryForList("SELECT job_id FROM lab_evaluation_students WHERE state='QUEUED'", String.class)).containsExactly("waiting");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM lab_evaluation_jobs WHERE students=1", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submissions", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM student_evaluations", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM teacher_feedbacks", Integer.class)).isEqualTo(1);
        // The session comes from the subject, and the date of the last real change stays as it was.
        for (String table : List.of("student_evaluations", "teacher_feedbacks")) {
            assertThat(jdbc.queryForObject("SELECT session_year FROM " + table, Integer.class)).isEqualTo(2090);
        }
        assertThat(jdbc.queryForObject("SELECT CAST(updated_at AS CHAR) FROM student_evaluations", String.class)).startsWith("2024-03-01 10:00:00");
        assertThat(jdbc.queryForObject("SELECT CAST(updated_at AS CHAR) FROM teacher_feedbacks", String.class)).startsWith("2024-03-02 10:00:00");
        assertThat(jdbc.queryForMap("SELECT allowed_extensions, max_files, max_file_mb FROM academic_work WHERE id=900").values()).containsOnlyNulls();
    }

    private void addLegacyRecords(JdbcTemplate jdbc) {
        jdbc.execute("INSERT INTO users(id,name,email,role,auth_provider,enabled) VALUES (900,'One','n990001@rguktn.ac.in','STUDENT','LOCAL',TRUE)");
        jdbc.execute("INSERT INTO submissions(id,user_id,student_id,week,year,section,storage_path) VALUES (900,900,'N990001',1,'E1',1,'old/path')");
        jdbc.execute("""
                INSERT INTO submission_files(submission_id,original_filename,stored_filename,file_extension,file_type,file_size_bytes)
                VALUES (900,'a.c','a.c','.c','SOURCE',5)""");
        jdbc.execute("INSERT INTO student_evaluations(student_id,week,week_number,final_score,provider) VALUES ('N990001','Week 1',1,'8/10','OLLAMA')");
        jdbc.execute("INSERT INTO teacher_feedbacks(student_id,week,reviewed,feedback_text) VALUES ('N990001','Week 1',TRUE,'Good')");
    }
}
