package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.dto.CodingAnalyticsDto.*;
import com.selva.authportal.model.AuthProvider;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CodingAnalyticsServiceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper mapper = new ObjectMapper();

    private User student() {
        return User.builder()
                .id(101L)
                .name("Student")
                .email("n210001@rguktn.ac.in")
                .role(Role.STUDENT)
                .authProvider(AuthProvider.GOOGLE)
                .build();
    }

    private User admin() {
        return User.builder()
                .id(1L)
                .name("Admin")
                .email("admin@rguktn.ac.in")
                .role(Role.ADMIN)
                .authProvider(AuthProvider.LOCAL)
                .build();
    }

    @Test
    void defaultsToDisabledAndPausesTrackingAndSnapshotsUntilAdminEnablesIt() throws Exception {
        CodingAnalyticsService service = new CodingAnalyticsService(tempDir.toString(), mapper);
        User s = student();
        User a = admin();

        // Default disabled
        assertThat(service.isTrackingEnabled()).isFalse();
        assertThat(service.getTrackingStatus().isEnabled()).isFalse();

        // Ingestion is paused while disabled
        SessionStartResponse disabledStart = service.startSession(s, new SessionStartRequest("c", "workspace", null, null, null));
        assertThat(disabledStart.isEnabled()).isFalse();
        assertThat(disabledStart.getSessionId()).isNull();

        service.appendEvents(s, "ignored-session", new EventBatchRequest(List.of(
                CodingEvent.builder().eventId("ev-1").sequence(1).timestamp(1000L).type("CODE_EDIT").build()
        )));
        service.saveSnapshot(s, "ignored-session", new SnapshotRequest(
                1L, 1000L, "PERIODIC_30S", "main.c", List.of(new SnapshotFile("main.c", "int main(){}")), 1L
        ));
        assertThat(Files.list(tempDir.resolve("sessions"))).isEmpty();
        assertThat(Files.list(tempDir.resolve("snapshots"))).isEmpty();

        // Enable via admin
        TrackingStatusResponse enabledStatus = service.setTrackingEnabled(a, true);
        assertThat(enabledStatus.isEnabled()).isTrue();
        assertThat(service.isTrackingEnabled()).isTrue();

        // State persists across restart
        CodingAnalyticsService reloaded = new CodingAnalyticsService(tempDir.toString(), mapper);
        assertThat(reloaded.isTrackingEnabled()).isTrue();

        SessionStartResponse activeStart = reloaded.startSession(s, new SessionStartRequest("c", "workspace", null, null, null));
        assertThat(activeStart.isEnabled()).isTrue();
        assertThat(activeStart.getSessionId()).isNotBlank();

        reloaded.saveSnapshot(s, activeStart.getSessionId(), new SnapshotRequest(
                1L, System.currentTimeMillis(), "MANUAL_SAVE", "main.c",
                List.of(new SnapshotFile("main.c", "int main(){return 0;}")), 1L
        ));
        assertThat(reloaded.getSnapshot(a, activeStart.getSessionId(), 1L).getFiles()).hasSize(1);

        // Disable again pauses snapshots & new sessions
        reloaded.setTrackingEnabled(a, false);
        assertThat(reloaded.isTrackingEnabled()).isFalse();
        SessionStartResponse pausedAgain = reloaded.startSession(s, new SessionStartRequest("c", "workspace", null, null, null));
        assertThat(pausedAgain.isEnabled()).isFalse();
        assertThat(pausedAgain.getSessionId()).isNull();
        reloaded.saveSnapshot(s, activeStart.getSessionId(), new SnapshotRequest(
                2L, System.currentTimeMillis(), "PERIODIC_30S", "main.c",
                List.of(new SnapshotFile("main.c", "changed")), 2L
        ));
        assertThat(Files.exists(tempDir.resolve("snapshots").resolve(activeStart.getSessionId()).resolve("snapshot_0002.json"))).isFalse();
    }

    private CodingEvent event(String id, String type, long time) {
        return CodingEvent.builder().eventId(id).type(type).timestamp(time).filePath("main.c").build();
    }

    private com.selva.authportal.dto.CompilerRunResponse run(String id, String status) {
        return com.selva.authportal.dto.CompilerRunResponse.builder().executionId(id).status(status).build();
    }

    @Test
    void onlyTheServerCountsRunsAndImpossibleTimesAreReplaced() throws Exception {
        var service = new CodingAnalyticsService(tempDir.toString(), mapper, true);
        User s = student();
        String id = service.startSession(s, new SessionStartRequest("c", "w", null, null, null)).getSessionId();
        long before = System.currentTimeMillis();
        var batch = new EventBatchRequest(List.of(event("1", "COMPILE_SUCCESS", before), event("2", "CODE_INSERTED", before + 90_000_000),
                event("3", "CODE_INSERTED", 5), event("4", "MADE_UP", before),
                CodingEvent.builder().eventId("5").type("ACTIVE_CHECKPOINT").timestamp(before).metadata(java.util.Map.of("activeDurationMs", 99_999_999)).build()));
        service.appendEvents(s, id, batch);
        service.appendEvents(s, id, batch); // a retry
        service.recordRun(s, id, "c", "main.c", run("r1", "COMPILATION_ERROR"));
        service.recordRun(s, id, "c", "main.c", run("r2", "SUCCESS"));
        service.recordRun(s, id, "c", "main.c", run("r3", "SERVER_BUSY"));
        User other = student();
        other.setId(102L);
        service.recordRun(other, id, "c", "main.c", run("r4", "SUCCESS")); // ignored, not their session

        var detail = service.getSessionDetail(admin(), id);
        assertThat(detail.getSession().getCompileAttempts()).isEqualTo(2);
        assertThat(detail.getSession().getCompileSuccesses()).isEqualTo(1);
        assertThat(detail.getSession().getCompileFailures()).isEqualTo(1);
        assertThat(detail.getSession().getRunAttempts()).isEqualTo(1);
        assertThat(detail.getSession().isCountsVerified()).isTrue();
        assertThat(detail.getSession().getActiveDurationMs()).isLessThan(60_000);
        assertThat(detail.getEvents()).extracting(CodingEvent::getType).containsExactly("CODE_INSERTED", "CODE_INSERTED",
                "ACTIVE_CHECKPOINT", "COMPILE_ATTEMPT", "COMPILE_FAILURE", "COMPILE_ATTEMPT", "COMPILE_SUCCESS", "EXECUTION_ATTEMPT");
        assertThat(detail.getEvents()).allSatisfy(e -> assertThat(e.getTimestamp())
                .isBetween(detail.getSession().getStartedAt(), System.currentTimeMillis()));
        assertThat(detail.getAnalytics().getSuccessfulCorrections()).isEqualTo(1);
    }

    @Test
    void existingRecordsArePagedAndDamagedLinesOrFilesDoNotHideTheRest() throws Exception {
        var service = new CodingAnalyticsService(tempDir.toString(), mapper, true);
        User s = student();
        String id = null;
        for (int i = 0; i < 5; i++) id = service.startSession(s, new SessionStartRequest("c", "w", null, null, null)).getSessionId();
        service.appendEvents(s, id, new EventBatchRequest(List.of(event("1", "CODE_INSERTED", 1))));
        Files.writeString(tempDir.resolve("events").resolve(id + ".jsonl"), "{\"eventId\":\"cut", java.nio.file.StandardOpenOption.APPEND);
        Files.writeString(tempDir.resolve("sessions/broken.json"), "{");
        Files.writeString(tempDir.resolve("sessions/old.json"),
                "{\"sessionId\":\"old\",\"userId\":101,\"status\":\"ACTIVE\",\"startedAt\":1000,\"lastActivityAt\":61000,\"compileAttempts\":3}");

        var reopened = new CodingAnalyticsService(tempDir.toString(), mapper, true);
        assertThat(reopened.getSessionDetail(admin(), id).getEvents()).hasSize(1);
        var page = reopened.getOverview(admin(), null, null, null, null, null, null, 1, 4);
        assertThat(page.getTotalSessions()).isEqualTo(6);
        assertThat(page.getActiveSessions()).isEqualTo(5);
        assertThat(page.getSessions()).hasSize(2);
        var old = page.getSessions().getLast();
        assertThat(old.getStatus()).isEqualTo("ENDED");
        assertThat(old.getEndedAt()).isEqualTo(61000);
        assertThat(old.isCountsVerified()).isFalse();
        assertThat(Files.readString(tempDir.resolve("sessions/old.json"))).contains("ACTIVE");
        assertThat(Files.readString(tempDir.resolve("audit.jsonl"))).doesNotContain("@");
    }
}
