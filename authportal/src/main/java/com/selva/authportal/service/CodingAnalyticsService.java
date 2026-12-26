package com.selva.authportal.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.selva.authportal.dto.CodingAnalyticsDto.*;
import com.selva.authportal.model.User;
import com.selva.authportal.exception.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Private filesystem-backed storage and analytics engine for Coding Behaviour Tracking.
 * Stored strictly outside public web roots and student workspace directories.
 */
@Slf4j
@Service
public class CodingAnalyticsService {

    private static final Pattern SAFE_SESSION_ID = Pattern.compile("^[a-zA-Z0-9-]+$");
    private static final long INACTIVITY_GAP_THRESHOLD_MS = 60_000L; // > 60s gap counts as inactivity
    /** A session without any activity for this long is over, even when the browser never said so. */
    private static final long ABANDONED_AFTER_MS = 30 * 60_000L;
    private static final int MAX_EVENTS = 50_000;
    private static final int MAX_SNAPSHOTS = 2_000;
    private static final int MAX_SNAPSHOT_CHARS = 1_000_000;
    private static final int MAX_METADATA_CHARS = 2_000;
    /** What a browser may report. Compile and run results are recorded by the server only. */
    private static final Set<String> BROWSER_EVENTS = Set.of("SESSION_STARTED", "SESSION_ENDED", "ACTIVE_CHECKPOINT",
            "FILE_OPENED", "FILE_CREATED", "FILE_DELETED", "FILE_RENAMED", "LANGUAGE_CHANGED",
            "CODE_INSERTED", "CODE_DELETED", "CODE_REPLACED", "PASTE_METADATA");

    private final Path baseDir;
    private final Path sessionsDir;
    private final Path eventsDir;
    private final Path snapshotsDir;
    private final Path analyticsDir;
    private final Path auditLogFile;
    private final Path settingsFile;
    private final ObjectMapper mapper;
    private final Object[] sessionLocks = java.util.stream.Stream.generate(Object::new).limit(64).toArray();
    /** Every session's summary, read from disk once. The stored objects are never changed, only replaced. */
    private volatile Map<String, SessionRecord> index;
    /** IDs of the events already stored, for the sessions that are being written to. */
    private final Map<String, Set<String>> knownEvents = java.util.Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Set<String>> eldest) {
            return size() > 200;
        }
    });
    private final Object settingsLock = new Object();
    private final AtomicBoolean trackingEnabled = new AtomicBoolean(false);

    public CodingAnalyticsService(String basePath, ObjectMapper objectMapper) throws IOException {
        this(basePath, objectMapper, false);
    }

    @Autowired
    public CodingAnalyticsService(
            @Value("${app.coding-analytics.base-path:coding-analytics}") String basePath,
            ObjectMapper objectMapper,
            @Value("${app.coding-analytics.enabled:false}") boolean defaultEnabled
    ) throws IOException {
        this.baseDir = Path.of(basePath).toAbsolutePath().normalize();
        this.sessionsDir = baseDir.resolve("sessions");
        this.eventsDir = baseDir.resolve("events");
        this.snapshotsDir = baseDir.resolve("snapshots");
        this.analyticsDir = baseDir.resolve("analytics");
        this.auditLogFile = baseDir.resolve("audit.jsonl");
        this.settingsFile = baseDir.resolve("settings.json");
        this.mapper = objectMapper.copy().enable(SerializationFeature.INDENT_OUTPUT)
                .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

        Files.createDirectories(sessionsDir);
        Files.createDirectories(eventsDir);
        Files.createDirectories(snapshotsDir);
        Files.createDirectories(analyticsDir);
        restrictDirectoryPermissions(baseDir);
        restrictDirectoryPermissions(sessionsDir);
        restrictDirectoryPermissions(eventsDir);
        restrictDirectoryPermissions(snapshotsDir);
        restrictDirectoryPermissions(analyticsDir);
        this.trackingEnabled.set(loadInitialTrackingEnabled(defaultEnabled));
        log.info("Initialized CodingAnalyticsService private store at: {} (trackingEnabled={})", baseDir, this.trackingEnabled.get());
    }

    private boolean loadInitialTrackingEnabled(boolean defaultEnabled) {
        synchronized (settingsLock) {
            if (Files.exists(settingsFile)) {
                try {
                    TrackingStatusResponse saved = mapper.readValue(settingsFile.toFile(), TrackingStatusResponse.class);
                    return saved.isEnabled();
                } catch (IOException ex) {
                    log.warn("Unable to read {}, falling back to default={}", settingsFile, defaultEnabled);
                }
            }
            return defaultEnabled;
        }
    }

    public boolean isTrackingEnabled() {
        return trackingEnabled.get();
    }

    public TrackingStatusResponse getTrackingStatus() {
        synchronized (settingsLock) {
            if (Files.exists(settingsFile)) {
                try {
                    TrackingStatusResponse saved = mapper.readValue(settingsFile.toFile(), TrackingStatusResponse.class);
                    saved.setEnabled(trackingEnabled.get());
                    return saved;
                } catch (IOException ignored) {
                }
            }
            return TrackingStatusResponse.builder()
                    .enabled(trackingEnabled.get())
                    .build();
        }
    }

    public TrackingStatusResponse setTrackingEnabled(User admin, boolean enabled) {
        synchronized (settingsLock) {
            long now = System.currentTimeMillis();
            TrackingStatusResponse updated = TrackingStatusResponse.builder()
                    .enabled(enabled)
                    .updatedAt(now)
                    .updatedBy(admin != null ? admin.getEmail() : null)
                    .build();
            writeJson(settingsFile, updated);
            trackingEnabled.set(enabled);
            if (admin != null) {
                logAdminAudit(admin, enabled ? "ENABLE_TRACKING" : "DISABLE_TRACKING", "settings", null);
            }
            return updated;
        }
    }

    public SessionStartResponse startSession(User actor, SessionStartRequest request) {
        if (!trackingEnabled.get()) {
            return SessionStartResponse.builder()
                    .sessionId(null)
                    .startedAt(0L)
                    .enabled(false)
                    .build();
        }
        String sessionId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        String studentId = extractStudentId(actor.getEmail());

        SessionRecord record = SessionRecord.builder()
                .sessionId(sessionId)
                .userId(actor.getId())
                .userName(actor.getName())
                .userEmail(actor.getEmail())
                .userRole(actor.getRole().name())
                .studentId(studentId)
                .language(request.getLanguage())
                .projectName(request.getProjectName() == null ? "workspace" : request.getProjectName())
                .problemTitle(request.getProblemTitle())
                .subject(request.getSubject())
                .labName(request.getLabName())
                .status("ACTIVE")
                .startedAt(now)
                .lastActivityAt(now)
                .activeDurationMs(0)
                .totalEvents(0)
                .snapshotCount(0)
                .compileAttempts(0)
                .compileSuccesses(0)
                .compileFailures(0)
                .runAttempts(0)
                .runtimeErrors(0)
                .timeouts(0)
                .filesModified(new ArrayList<>())
                .countsVerified(true)
                .build();

        Object lock = lockFor(sessionId);
        synchronized (lock) {
            saveSession(record);
        }
        return SessionStartResponse.builder()
                .sessionId(sessionId)
                .startedAt(now)
                .enabled(true)
                .build();
    }

    public void appendEvents(User actor, String sessionId, EventBatchRequest request) {
        if (!trackingEnabled.get()) {
            return;
        }
        validateSessionId(sessionId);
        Object lock = lockFor(sessionId);
        synchronized (lock) {
            SessionRecord session = loadAndVerifyOwnership(actor, sessionId);
            Path eventFile = eventsDir.resolve(sessionId + ".jsonl");
            Set<String> existingIds = knownEvents.computeIfAbsent(sessionId, key -> loadExistingEventIds(eventFile));
            Set<String> fresh = new HashSet<>();
            long now = System.currentTimeMillis();
            Set<String> modified = new LinkedHashSet<>(
                    session.getFilesModified() == null ? List.of() : session.getFilesModified()
            );

            StringBuilder lines = new StringBuilder();
            int added = 0;
            for (CodingEvent ev : request.getEvents()) {
                if (session.getTotalEvents() + added >= MAX_EVENTS) break;
                if (!BROWSER_EVENTS.contains(ev.getType()) || existingIds.contains(ev.getEventId()) || !fresh.add(ev.getEventId())) {
                    continue; // Not a browser event, or already stored
                }
                added++;
                ev.setTimestamp(plausibleTime(ev.getTimestamp(), session, now));
                if (ev.getMetadata() != null && toJsonLine(ev.getMetadata()).length() > MAX_METADATA_CHARS) ev.setMetadata(null);
                if (ev.getTimestamp() > session.getLastActivityAt()) {
                    session.setLastActivityAt(ev.getTimestamp());
                }
                if (ev.getFilePath() != null && !ev.getFilePath().isBlank()) {
                    modified.add(ev.getFilePath());
                }
                updateCountersFromEvent(session, ev);
                lines.append(toJsonLine(ev)).append('\n');
            }

            if (added > 0) {
                appendLines(eventFile, lines.toString());
                existingIds.addAll(fresh);
                session.setTotalEvents(session.getTotalEvents() + added);
                session.setFilesModified(new ArrayList<>(modified));
                saveSession(session);
            }
        }
    }

    /** Counts a run the server really carried out. Never disturbs the run itself. */
    public void recordRun(User actor, String sessionId, String language, String entryFile,
                          com.selva.authportal.dto.CompilerRunResponse result) {
        if (sessionId == null || sessionId.isBlank() || !trackingEnabled.get()
                || Set.of("SERVER_BUSY", "VALIDATION_ERROR").contains(String.valueOf(result.getStatus()))) {
            return;
        }
        try {
            validateSessionId(sessionId);
            synchronized (lockFor(sessionId)) {
                SessionRecord session = loadAndVerifyOwnership(actor, sessionId);
                boolean compiled = !"COMPILATION_ERROR".equals(result.getStatus());
                List<String> types = new ArrayList<>(List.of("COMPILE_ATTEMPT", compiled ? "COMPILE_SUCCESS" : "COMPILE_FAILURE"));
                if (compiled) types.add("EXECUTION_ATTEMPT");
                if (result.isTimedOut() || "TIME_LIMIT_EXCEEDED".equals(result.getStatus())) types.add("TIMEOUT");
                else if (compiled && !"SUCCESS".equals(result.getStatus())) types.add("RUNTIME_ERROR");

                Map<String, Object> details = new LinkedHashMap<>();
                details.put("recordedBy", "server");
                details.put("executionTimeMs", result.getExecutionTimeMs());
                details.put("errorCategory", result.isTimedOut() ? "TIMEOUT"
                        : result.getErrorCategory() != null ? result.getErrorCategory() : result.getStatus());
                long now = System.currentTimeMillis();
                StringBuilder lines = new StringBuilder();
                for (String type : types) {
                    CodingEvent event = CodingEvent.builder().eventId(result.getExecutionId() + "-" + type).timestamp(now)
                            .type(type).filePath(entryFile).language(language).metadata(details).build();
                    updateCountersFromEvent(session, event);
                    lines.append(toJsonLine(event)).append('\n');
                }
                appendLines(eventsDir.resolve(sessionId + ".jsonl"), lines.toString());
                session.setTotalEvents(session.getTotalEvents() + types.size());
                session.setLastActivityAt(Math.max(session.getLastActivityAt(), now));
                saveSession(session);
            }
        } catch (RuntimeException ex) {
            log.warn("coding_run result=not_recorded error_type={}", ex.getClass().getSimpleName());
        }
    }

    /** Browser clocks can be wrong or altered, so a time outside the session is replaced by the server's. */
    private static long plausibleTime(long reported, SessionRecord session, long now) {
        return reported < session.getStartedAt() || reported > now ? now : reported;
    }

    public void saveSnapshot(User actor, String sessionId, SnapshotRequest request) {
        if (!trackingEnabled.get()) {
            return;
        }
        validateSessionId(sessionId);
        Object lock = lockFor(sessionId);
        synchronized (lock) {
            SessionRecord session = loadAndVerifyOwnership(actor, sessionId);
            Path snapDir = snapshotsDir.resolve(sessionId);
            createRestrictedDir(snapDir);

            String filename = String.format("snapshot_%04d.json", Math.max(1L, request.getSnapshotSeq()));
            Path snapFile = snapDir.resolve(filename);
            if (Files.exists(snapFile)) {
                return; // Idempotent retry
            }

            int size = request.getFiles().stream().mapToInt(f -> f.getContent() == null ? 0 : f.getContent().length()).sum();
            if (size > MAX_SNAPSHOT_CHARS || session.getSnapshotCount() >= MAX_SNAPSHOTS) {
                log.info("coding_snapshot result=skipped chars={} count={}", size, session.getSnapshotCount());
                return;
            }

            SnapshotRecord record = SnapshotRecord.builder()
                    .sessionId(sessionId)
                    .snapshotSeq(request.getSnapshotSeq())
                    .timestamp(plausibleTime(request.getTimestamp(), session, System.currentTimeMillis()))
                    .snapshotType(request.getSnapshotType())
                    .activeFile(request.getActiveFile())
                    .lastEventSeq(request.getLastEventSeq())
                    .files(request.getFiles())
                    .build();
            writeJson(snapFile, record);

            session.setSnapshotCount(session.getSnapshotCount() + 1);
            if (record.getTimestamp() > session.getLastActivityAt()) {
                session.setLastActivityAt(record.getTimestamp());
            }
            saveSession(session);
        }
    }

    public void endSession(User actor, String sessionId, SessionEndRequest request) {
        if (!trackingEnabled.get()) {
            return;
        }
        validateSessionId(sessionId);
        Object lock = lockFor(sessionId);
        synchronized (lock) {
            SessionRecord session = loadAndVerifyOwnership(actor, sessionId);
            long endedAt = System.currentTimeMillis();
            session.setStatus("ENDED");
            session.setEndedAt(endedAt);
            if (request != null && request.getActiveDurationMs() > session.getActiveDurationMs()) {
                session.setActiveDurationMs(Math.min(request.getActiveDurationMs(), endedAt - session.getStartedAt()));
            }
            saveSession(session);
            DerivedAnalytics derived = computeDerivedAnalytics(session, readEvents(sessionId));
            writeJson(analyticsDir.resolve(sessionId + ".json"), derived);
        }
    }

    // ==================== ADMIN-ONLY READ & EXPORT METHODS ====================

    public OverviewResponse getOverview(User admin, String studentId, String studentName,
                                        String language, String status, Long fromMs, Long toMs) {
        return getOverview(admin, studentId, studentName, language, status, fromMs, toMs, null, 0);
    }

    /** Totals cover every matching session; the list holds one page of them, or all when no page is given. */
    public OverviewResponse getOverview(User admin, String studentId, String studentName, String language, String status,
                                        Long fromMs, Long toMs, Integer page, int size) {
        logAdminAudit(admin, "VIEW_OVERVIEW", "all", null);
        List<SessionRecord> all = sessions().values().stream().map(CodingAnalyticsService::closeIfAbandoned).toList();

        List<SessionRecord> filtered = all.stream()
                .filter(s -> studentId == null || studentId.isBlank()
                        || (s.getStudentId() != null && s.getStudentId().toLowerCase(Locale.ROOT).contains(studentId.trim().toLowerCase(Locale.ROOT)))
                        || (s.getUserEmail() != null && s.getUserEmail().toLowerCase(Locale.ROOT).contains(studentId.trim().toLowerCase(Locale.ROOT))))
                .filter(s -> studentName == null || studentName.isBlank()
                        || (s.getUserName() != null && s.getUserName().toLowerCase(Locale.ROOT).contains(studentName.trim().toLowerCase(Locale.ROOT))))
                .filter(s -> language == null || language.isBlank() || language.equalsIgnoreCase("ALL")
                        || language.equalsIgnoreCase(s.getLanguage()))
                .filter(s -> status == null || status.isBlank() || status.equalsIgnoreCase("ALL")
                        || status.equalsIgnoreCase(s.getStatus()))
                .filter(s -> fromMs == null || s.getStartedAt() >= fromMs)
                .filter(s -> toMs == null || s.getStartedAt() <= toMs)
                .sorted(Comparator.comparingLong(SessionRecord::getStartedAt).reversed())
                .toList();

        Set<Long> uniqueStudents = new HashSet<>();
        long activeCount = 0;
        long trackedMs = 0;
        long compileAttempts = 0;
        long compileSuccesses = 0;
        long compileFailures = 0;
        long runtimeErrors = 0;

        for (SessionRecord s : filtered) {
            if (s.getUserId() != null) uniqueStudents.add(s.getUserId());
            if ("ACTIVE".equals(s.getStatus())) activeCount++;
            trackedMs += Math.max(s.getActiveDurationMs(), Math.max(0L, s.getLastActivityAt() - s.getStartedAt()));
            compileAttempts += s.getCompileAttempts();
            compileSuccesses += s.getCompileSuccesses();
            compileFailures += s.getCompileFailures();
            runtimeErrors += s.getRuntimeErrors();
        }

        return OverviewResponse.builder()
                .trackingEnabled(trackingEnabled.get())
                .totalSessions(filtered.size())
                .activeSessions(activeCount)
                .totalStudents(uniqueStudents.size())
                .totalTrackedMs(trackedMs)
                .totalCompileAttempts(compileAttempts)
                .totalCompileSuccesses(compileSuccesses)
                .totalCompileFailures(compileFailures)
                .totalRuntimeErrors(runtimeErrors)
                .sessions(page == null ? filtered : filtered.stream().skip((long) page * size).limit(size).toList())
                .build();
    }

    public SessionDetailResponse getSessionDetail(User admin, String sessionId) {
        validateSessionId(sessionId);
        SessionRecord session = closeIfAbandoned(loadSession(sessionId));
        logAdminAudit(admin, "VIEW_SESSION_DETAIL", sessionId, null);

        List<CodingEvent> events = readEvents(sessionId);
        DerivedAnalytics derived = computeDerivedAnalytics(session, events);
        writeJson(analyticsDir.resolve(sessionId + ".json"), derived);

        List<SnapshotSummary> snapshots = listSnapshots(sessionId);
        return SessionDetailResponse.builder()
                .session(session)
                .analytics(derived)
                .events(events)
                .snapshots(snapshots)
                .build();
    }

    public SnapshotRecord getSnapshot(User admin, String sessionId, long snapshotSeq) {
        validateSessionId(sessionId);
        loadSession(sessionId);
        logAdminAudit(admin, "VIEW_SNAPSHOT", sessionId, "seq=" + snapshotSeq);
        String filename = String.format("snapshot_%04d.json", snapshotSeq);
        Path snapFile = snapshotsDir.resolve(sessionId).resolve(filename);
        if (!Files.exists(snapFile)) {
            throw new ResourceNotFoundException("Snapshot not found.");
        }
        return readJson(snapFile, SnapshotRecord.class);
    }

    public byte[] exportSessionData(User admin, String sessionId, String type) {
        validateSessionId(sessionId);
        SessionRecord session = closeIfAbandoned(loadSession(sessionId));
        String normalizedType = type == null ? "session" : type.trim().toLowerCase(Locale.ROOT);
        logAdminAudit(admin, "EXPORT_" + normalizedType.toUpperCase(Locale.ROOT), sessionId, null);

        try {
            return switch (normalizedType) {
                case "session" -> mapper.writeValueAsBytes(session);
                case "events" -> {
                    Path eventFile = eventsDir.resolve(sessionId + ".jsonl");
                    yield Files.exists(eventFile) ? Files.readAllBytes(eventFile) : new byte[0];
                }
                case "snapshots" -> {
                    List<SnapshotRecord> allSnaps = loadAllSnapshotRecords(sessionId);
                    yield mapper.writeValueAsBytes(allSnaps);
                }
                case "analytics" -> {
                    DerivedAnalytics derived = computeDerivedAnalytics(session, readEvents(sessionId));
                    yield mapper.writeValueAsBytes(derived);
                }
                case "evolution" -> {
                    Map<String, Object> report = new LinkedHashMap<>();
                    report.put("session", session);
                    report.put("analytics", computeDerivedAnalytics(session, readEvents(sessionId)));
                    report.put("events", readEvents(sessionId));
                    report.put("snapshots", loadAllSnapshotRecords(sessionId));
                    yield mapper.writeValueAsBytes(report);
                }
                default -> throw new IllegalArgumentException("Invalid export type: " + type);
            };
        } catch (IOException ex) {
            throw new RuntimeException("Failed to export coding analytics data.", ex);
        }
    }

    // ==================== INTERNAL HELPERS ====================

    private void updateCountersFromEvent(SessionRecord session, CodingEvent ev) {
        String t = ev.getType();
        if (t == null) return;
        switch (t) {
            case "COMPILE_ATTEMPT" -> session.setCompileAttempts(session.getCompileAttempts() + 1);
            case "COMPILE_SUCCESS" -> session.setCompileSuccesses(session.getCompileSuccesses() + 1);
            case "COMPILE_FAILURE" -> session.setCompileFailures(session.getCompileFailures() + 1);
            case "EXECUTION_ATTEMPT" -> session.setRunAttempts(session.getRunAttempts() + 1);
            case "RUNTIME_ERROR" -> session.setRuntimeErrors(session.getRuntimeErrors() + 1);
            case "TIMEOUT" -> {
                session.setTimeouts(session.getTimeouts() + 1);
                session.setRuntimeErrors(session.getRuntimeErrors() + 1);
            }
            case "ACTIVE_CHECKPOINT" -> {
                if (ev.getMetadata() != null && ev.getMetadata().get("activeDurationMs") instanceof Number n) {
                    long possible = Math.max(0, System.currentTimeMillis() - session.getStartedAt());
                    session.setActiveDurationMs(Math.max(session.getActiveDurationMs(), Math.min(n.longValue(), possible)));
                }
            }
            case "LANGUAGE_CHANGED" -> {
                if (ev.getLanguage() != null && !ev.getLanguage().isBlank()) {
                    session.setLanguage(ev.getLanguage());
                }
            }
            default -> {}
        }
    }

    private DerivedAnalytics computeDerivedAnalytics(SessionRecord session, List<CodingEvent> events) {
        long end = session.getEndedAt() != null ? session.getEndedAt() : session.getLastActivityAt();
        long totalMs = Math.max(0L, end - session.getStartedAt());

        long inactivityMs = 0L;
        long prevTs = session.getStartedAt();
        int majorRevisions = 0;
        Map<String, Integer> errorCounts = new LinkedHashMap<>();
        Long lastFailureTs = null;
        List<Long> fixDurations = new ArrayList<>();
        int successfulCorrections = 0;

        for (CodingEvent ev : events) {
            long ts = ev.getTimestamp();
            if (ts > prevTs) {
                long gap = ts - prevTs;
                if (gap > INACTIVITY_GAP_THRESHOLD_MS) {
                    inactivityMs += gap;
                }
                prevTs = ts;
            }
            String type = ev.getType();
            if ("CODE_REPLACED".equals(type) || "FILE_CREATED".equals(type) || "FILE_DELETED".equals(type)) {
                majorRevisions++;
            }
            if ("COMPILE_FAILURE".equals(type) || "RUNTIME_ERROR".equals(type) || "TIMEOUT".equals(type)) {
                if (lastFailureTs == null) {
                    lastFailureTs = ts;
                }
                String cat = extractErrorCategory(ev);
                errorCounts.merge(cat, 1, Integer::sum);
            } else if ("COMPILE_SUCCESS".equals(type) && lastFailureTs != null) {
                successfulCorrections++;
                fixDurations.add(Math.max(0L, ts - lastFailureTs));
                lastFailureTs = null;
            }
        }

        long activeEditingMs = session.getActiveDurationMs() > 0
                ? session.getActiveDurationMs()
                : Math.max(0L, totalMs - inactivityMs);

        List<String> repeatedErrors = errorCounts.entrySet().stream()
                .filter(e -> e.getValue() > 1)
                .map(Map.Entry::getKey)
                .toList();

        Long avgFixMs = fixDurations.isEmpty() ? null
                : Math.round(fixDurations.stream().mapToLong(Long::longValue).average().orElse(0));

        return DerivedAnalytics.builder()
                .sessionId(session.getSessionId())
                .sessionDurationMs(totalMs)
                .activeEditingMs(activeEditingMs)
                .inactivityMs(inactivityMs)
                .compileAttempts(session.getCompileAttempts())
                .compileSuccesses(session.getCompileSuccesses())
                .compileFailures(session.getCompileFailures())
                .runAttempts(session.getRunAttempts())
                .runtimeErrors(session.getRuntimeErrors())
                .timeouts(session.getTimeouts())
                .majorRevisions(majorRevisions)
                .errorCategories(errorCounts)
                .repeatedErrors(repeatedErrors)
                .avgErrorToFixMs(avgFixMs)
                .successfulCorrections(successfulCorrections)
                .build();
    }

    private String extractErrorCategory(CodingEvent ev) {
        if (ev.getMetadata() != null && ev.getMetadata().get("errorCategory") != null) {
            return String.valueOf(ev.getMetadata().get("errorCategory"));
        }
        return ev.getType();
    }

    private SessionRecord loadAndVerifyOwnership(User actor, String sessionId) {
        SessionRecord session = loadSession(sessionId);
        if (!session.getUserId().equals(actor.getId())) {
            throw new AccessDeniedException("You do not own this coding session.");
        }
        return session;
    }

    private SessionRecord loadSession(String sessionId) {
        Path file = sessionsDir.resolve(sessionId + ".json");
        if (!Files.exists(file)) {
            throw new ResourceNotFoundException("Coding session not found.");
        }
        return readJson(file, SessionRecord.class);
    }

    private Map<String, SessionRecord> sessions() {
        Map<String, SessionRecord> loaded = index;
        if (loaded != null) return loaded;
        synchronized (this) {
            if (index != null) return index;
            loaded = new ConcurrentHashMap<>();
            try (var stream = Files.list(sessionsDir)) {
                for (Path file : (Iterable<Path>) stream.filter(p -> p.getFileName().toString().endsWith(".json"))::iterator) {
                    try {
                        SessionRecord session = readJson(file, SessionRecord.class);
                        loaded.put(session.getSessionId(), session);
                    } catch (RuntimeException ex) {
                        log.warn("coding_session result=unreadable file={}", file.getFileName());
                    }
                }
            } catch (IOException | java.io.UncheckedIOException ex) {
                throw new com.selva.authportal.exception.StorageUnavailableException("The coding activity files cannot be read right now.", ex);
            }
            index = loaded;
            return loaded;
        }
    }

    private void saveSession(SessionRecord session) {
        writeJson(sessionsDir.resolve(session.getSessionId() + ".json"), session);
        sessions().put(session.getSessionId(), session);
    }

    /** Shows a session nobody returned to as ended. The stored record is left as it is, so the student can still continue it. */
    private static SessionRecord closeIfAbandoned(SessionRecord s) {
        if (!"ACTIVE".equals(s.getStatus()) || System.currentTimeMillis() - s.getLastActivityAt() < ABANDONED_AFTER_MS) return s;
        return s.toBuilder().status("ENDED").endedAt(s.getLastActivityAt()).build();
    }

    /** One entry per line. A line cut off by a crash is skipped instead of hiding the rest. */
    private List<CodingEvent> readEvents(String sessionId) {
        Path eventFile = eventsDir.resolve(sessionId + ".jsonl");
        List<CodingEvent> list = new ArrayList<>();
        eachEvent(eventFile, list::add);
        return list;
    }

    private void eachEvent(Path eventFile, java.util.function.Consumer<CodingEvent> action) {
        if (!Files.exists(eventFile)) return;
        try (var lines = Files.lines(eventFile, StandardCharsets.UTF_8)) {
            int[] damaged = {0};
            lines.filter(line -> !line.isBlank()).forEach(line -> {
                try {
                    action.accept(mapper.readValue(line, CodingEvent.class));
                } catch (IOException ex) {
                    damaged[0]++;
                }
            });
            if (damaged[0] > 0) log.warn("coding_events result=damaged_lines count={}", damaged[0]);
        } catch (IOException | java.io.UncheckedIOException ex) {
            throw new com.selva.authportal.exception.StorageUnavailableException("The coding activity files cannot be read right now.", ex);
        }
    }

    private Set<String> loadExistingEventIds(Path eventFile) {
        Set<String> ids = ConcurrentHashMap.newKeySet();
        eachEvent(eventFile, event -> {
            if (event.getEventId() != null) ids.add(event.getEventId());
        });
        return ids;
    }

    private List<SnapshotSummary> listSnapshots(String sessionId) {
        return loadAllSnapshotRecords(sessionId).stream()
                .map(s -> SnapshotSummary.builder()
                        .snapshotSeq(s.getSnapshotSeq())
                        .timestamp(s.getTimestamp())
                        .snapshotType(s.getSnapshotType())
                        .activeFile(s.getActiveFile())
                        .lastEventSeq(s.getLastEventSeq())
                        .fileCount(s.getFiles() == null ? 0 : s.getFiles().size())
                        .build())
                .toList();
    }

    private List<SnapshotRecord> loadAllSnapshotRecords(String sessionId) {
        Path dir = snapshotsDir.resolve(sessionId);
        List<SnapshotRecord> list = new ArrayList<>();
        if (!Files.exists(dir)) {
            return list;
        }
        try (var stream = Files.list(dir)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .forEach(p -> list.add(readJson(p, SnapshotRecord.class)));
        } catch (IOException ex) {
            log.error("Failed to list snapshots for session {}", sessionId, ex);
        }
        return list;
    }

    private void logAdminAudit(User admin, String action, String sessionId, String detail) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("timestamp", Instant.now().toString());
        entry.put("adminId", admin.getId());
        entry.put("action", action);
        entry.put("sessionId", sessionId);
        if (detail != null) {
            entry.put("detail", detail);
        }
        synchronized (auditLogFile) {
            appendLines(auditLogFile, toJsonLine(entry) + "\n");
        }
    }

    private String extractStudentId(String email) {
        if (email == null) return null;
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at).toUpperCase(Locale.ROOT) : email;
    }

    private void validateSessionId(String sessionId) {
        if (sessionId == null || !SAFE_SESSION_ID.matcher(sessionId).matches()) {
            throw new IllegalArgumentException("Invalid session ID.");
        }
    }

    private Object lockFor(String sessionId) {
        return sessionLocks[Math.floorMod(sessionId.hashCode(), sessionLocks.length)];
    }

    private void writeJson(Path file, Object value) {
        try {
            // Written beside the old file and then swapped, so a crash never leaves half a file.
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            mapper.writeValue(temporary.toFile(), value);
            restrictFilePermissions(temporary);
            Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to write analytics file.", ex);
        }
    }

    private <T> T readJson(Path file, Class<T> type) {
        try {
            return mapper.readValue(file.toFile(), type);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to read analytics file.", ex);
        }
    }

    private String toJsonLine(Object value) {
        try {
            return mapper.writer().without(SerializationFeature.INDENT_OUTPUT).writeValueAsString(value);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to serialize JSONL line.", ex);
        }
    }

    private void appendLines(Path file, String content) {
        try {
            Files.writeString(file, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            restrictFilePermissions(file);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to append analytics log.", ex);
        }
    }

    private void createRestrictedDir(Path dir) {
        try {
            Files.createDirectories(dir);
            restrictDirectoryPermissions(dir);
        } catch (IOException ex) {
            throw new RuntimeException("Failed to create snapshot directory.", ex);
        }
    }

    private void restrictDirectoryPermissions(Path dir) {
        try {
            Files.setPosixFilePermissions(dir, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE
            ));
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }

    private void restrictFilePermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE
            ));
        } catch (UnsupportedOperationException | IOException ignored) {
        }
    }
}
