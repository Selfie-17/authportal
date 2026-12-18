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
}
