package com.selva.authportal.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

/**
 * DTOs for Coding Behaviour Tracking ingestion and ADMIN-only Analytics.
 */
public final class CodingAnalyticsDto {

    private CodingAnalyticsDto() {}

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionStartRequest {
        @NotBlank
        @Size(max = 32)
        private String language;
        @Size(max = 120)
        private String projectName;
        @Size(max = 120)
        private String problemTitle;
        @Size(max = 120)
        private String subject;
        @Size(max = 120)
        private String labName;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionStartResponse {
        private String sessionId;
        private long startedAt;
        @Builder.Default
        private boolean enabled = true;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TrackingStatusResponse {
        private boolean enabled;
        private Long updatedAt;
        private String updatedBy;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class TrackingStatusRequest {
        private boolean enabled;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class EventBatchRequest {
        @NotEmpty
        @Size(max = 200)
        @Valid
        private List<CodingEvent> events;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class CodingEvent {
        @NotBlank
        @Size(max = 80)
        private String eventId;
        private long sequence;
        private long timestamp;
        @NotBlank
        @Size(max = 60)
        private String type;
        @Size(max = 180)
        private String filePath;
        @Size(max = 32)
        private String language;
        private Map<String, Object> metadata;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SnapshotRequest {
        private long snapshotSeq;
        private long timestamp;
        @NotBlank
        @Size(max = 40)
        private String snapshotType; // PERIODIC_30S | POST_COMPILE | SESSION_END | MANUAL_SAVE
        @NotBlank
        @Size(max = 180)
        private String activeFile;
        @NotEmpty
        @Size(max = 32)
        @Valid
        private List<SnapshotFile> files;
        private long lastEventSeq;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SnapshotFile {
        @NotBlank
        @Size(max = 180)
        private String path;
        private String content;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SnapshotRecord {
        private String sessionId;
        private long snapshotSeq;
        private long timestamp;
        private String snapshotType;
        private String activeFile;
        private long lastEventSeq;
        private List<SnapshotFile> files;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionEndRequest {
        private long endedAt;
        private long activeDurationMs;
    }

    @Data
    @Builder(toBuilder = true)
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionRecord {
        private String sessionId;
        private Long userId;
        private String userName;
        private String userEmail;
        private String userRole;
        private String studentId;
        private String language;
        private String projectName;
        private String problemTitle;
        private String subject;
        private String labName;
        private String status; // ACTIVE | ENDED
        private long startedAt;
        private long lastActivityAt;
        private Long endedAt;
        private long activeDurationMs;
        private long totalEvents;
        private long snapshotCount;
        private int compileAttempts;
        private int compileSuccesses;
        private int compileFailures;
        private int runAttempts;
        private int runtimeErrors;
        private int timeouts;
        private List<String> filesModified;
        /** True when compile and run counts were recorded by the server; older sessions relied on the browser. */
        private boolean countsVerified;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DerivedAnalytics {
        private String sessionId;
        private long sessionDurationMs;
        private long activeEditingMs;
        private long inactivityMs;
        private int compileAttempts;
        private int compileSuccesses;
        private int compileFailures;
        private int runAttempts;
        private int runtimeErrors;
        private int timeouts;
        private int majorRevisions;
        private Map<String, Integer> errorCategories;
        private List<String> repeatedErrors;
        private Long avgErrorToFixMs;
        private int successfulCorrections;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OverviewResponse {
        private boolean trackingEnabled;
        private long totalSessions;
        private long activeSessions;
        private long totalStudents;
        private long totalTrackedMs;
        private long totalCompileAttempts;
        private long totalCompileSuccesses;
        private long totalCompileFailures;
        private long totalRuntimeErrors;
        private List<SessionRecord> sessions;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SessionDetailResponse {
        private SessionRecord session;
        private DerivedAnalytics analytics;
        private List<CodingEvent> events;
        private List<SnapshotSummary> snapshots;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SnapshotSummary {
        private long snapshotSeq;
        private long timestamp;
        private String snapshotType;
        private String activeFile;
        private long lastEventSeq;
        private int fileCount;
    }
}
