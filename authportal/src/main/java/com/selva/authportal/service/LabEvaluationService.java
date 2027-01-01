package com.selva.authportal.service;

import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DuplicateKeyException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.email.EmailService;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.Role;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.security.AnalysisWorkerAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Durable drafts. They become official marks only through AiDraftReviewService, by a teacher's explicit approval. */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class LabEvaluationService {
    private static final long LEASE_MS = 600_000L;
    private static final String CANCELLED = "Cancelled by the administrator.";
    /** Results that were finished when the pause came are not thrown away. */
    private static final String DELIVERING = "('RUNNING','PAUSED')";
    /** Not over yet: these students are still held. */
    private static final Set<String> OPEN = Set.of("QUEUED","RUNNING","PAUSED");
    private static final Set<String> PROFILES = Set.of("data_structures_lab","oop_java_lab",
            "data_science_python_lab","web_technologies_lab","ann_lab","ads_python_lab");
    private static final String SUMMARY =
            "id,created_ms,started_ms,finished_ms,state,work_ids,reports,message,notification,students,rerun_of,run_no,silent,evaluator,evaluator_version,config_json,"
            + "(SELECT COUNT(*) FROM lab_evaluation_students s WHERE s.job_id=j.id AND s.state='FAILED') AS failed";
    /** Longer OCR text or report pages are left out instead of failing a finished evaluation. */
    private static final int MAX_ARTIFACT=8_000_000;
    public static final String V1="V1",V2="V2",V3="V3";
    private static final String V0=EvaluationVersions.V0;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final AiExportService exports;
    private final UserRepository users;
    private final EmailService email;
    private final AnalysisWorkerAccess worker;
    private final TransactionTemplate tx;
    private final GeminiReader gemini;
    private final V3Tasks v3;
    private final EvaluationVersions versions;
    private final EvaluationContexts contexts;
    /** What v0 is set to now. It is kept with every job, so that a later change does not change the history. */
    @org.springframework.beans.factory.annotation.Value("${app.knowledge.embedding-model:}")
    private String embeddingModel="";

    public record Assignment(long workId,String profile,String manual,List<String> experimentIds) {}
    public record StudentSelection(long workId,String studentId) {}
    public record Request(AiExportService.FilterRequest filters,List<Long> selectedWorkIds,
                          String expectedSnapshotHash,List<Assignment> assignments,
                          List<StudentSelection> selectedStudents,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String evaluator) {
        public Request(AiExportService.FilterRequest filters,List<Long> selectedWorkIds,String expectedSnapshotHash,
                       List<Assignment> assignments,List<StudentSelection> selectedStudents) {
            this(filters,selectedWorkIds,expectedSnapshotHash,assignments,selectedStudents,null);
        }
    }
    public record Result(long workId,String studentId,Long handinId,Integer revision,
                         String status,String message,Map<String,Object> evaluation,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> transcript,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String reportHtml,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String studentHtml,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> context) {
        public Result(long workId,String studentId,Long handinId,Integer revision,String status,String message,
                      Map<String,Object> evaluation,Map<String,Object> transcript,String reportHtml,String studentHtml) {
            this(workId,studentId,handinId,revision,status,message,evaluation,transcript,reportHtml,studentHtml,null);
        }
        public Result(long workId,String studentId,Long handinId,Integer revision,String status,String message,
                      Map<String,Object> evaluation,Map<String,Object> transcript,String reportHtml) {
            this(workId,studentId,handinId,revision,status,message,evaluation,transcript,reportHtml,null);
        }
        public Result(long workId,String studentId,Long handinId,Integer revision,
                      String status,String message,Map<String,Object> evaluation) {
            this(workId,studentId,handinId,revision,status,message,evaluation,null,null,null);
        }
        Result withoutArtifacts() { return new Result(workId,studentId,handinId,revision,status,message,evaluation); }
    }
    /**
     * evaluator: the one that really made these results, as named by the workstation. evaluatorVersion: its exact version, such as 2.1.
     * timing: when each part happened, stored apart from the results.
     */
    public record ResultBatch(List<Result> results,@JsonInclude(JsonInclude.Include.NON_NULL) String evaluator,
                              @JsonInclude(JsonInclude.Include.NON_NULL) String evaluatorVersion,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> timing) {
        public ResultBatch(List<Result> results,String evaluator,String evaluatorVersion) { this(results,evaluator,evaluatorVersion,null); }
        public ResultBatch(List<Result> results,String evaluator) { this(results,evaluator,null,null); }
        public ResultBatch(List<Result> results) { this(results,null,null,null); }
    }
    /** fresh: the workstation must not reuse earlier model answers. */
    public record Claim(String id,String lease,List<Assignment> assignments,boolean fresh,String evaluator,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Map<String,Object> extraction) {
        public Claim(String id,String lease,List<Assignment> assignments,boolean fresh,String evaluator) { this(id,lease,assignments,fresh,evaluator,null); }
    }
    record Handin(long workId,String studentId,Long handinId,Integer revision,boolean submitted) {}
    /** v2Profiles: the V2 profile key of each week, also for V3, fixed when the job is queued. Null for V1. */
    record JobPayload(Request request,List<Handin> handins,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Map<Long,String> v2Profiles) {
        /** The settings for the workstation. V2 has its own profiles, V1 keeps the one chosen on the page. */
        List<Assignment> settings() {
            if (v2Profiles==null) return request.assignments();
            return request.assignments().stream()
                    .map(a -> new Assignment(a.workId(),v2Profiles.get(a.workId()),a.manual(),a.experimentIds())).toList();
        }

        /** The same job for one student of one week. */
        JobPayload only(long workId,String studentId) {
            return new JobPayload(new Request(request.filters(),List.of(workId),null,request.assignments().stream().filter(a -> a.workId()==workId).toList(),
                    List.of(new StudentSelection(workId,studentId)),request.evaluator()),
                    handins.stream().filter(h -> h.workId()==workId && h.studentId().equals(studentId)).toList(),v2Profiles);
        }
    }
    private record Running(long owner,JobPayload payload,boolean silent,String evaluator) {}
    private record Source(String state,JobPayload payload,String result,String rerunOf,boolean silent,String evaluator) {}
    /** Where a new job comes from. An ordinary job has no origin. */
    private record Origin(String rerunOf,int runNo,boolean silent) {
        static final Origin NEW=new Origin(null,1,false);
    }
    public static class LeaseExpired extends RuntimeException {}
    public static class DuplicateEvaluationException extends RuntimeException {
        public DuplicateEvaluationException(String message) { super(message); }
    }

    private static void require(boolean ok,String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot encode job",ex); }
    }

    private <T> T decode(String text,Class<T> type) {
        try { return mapper.readValue(text,type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot read job",ex); }
    }

    static void admin(User user) {
        if (user==null || user.getRole()!=Role.ADMIN || !user.isEnabled())
            throw new AccessDeniedException("Active administrator required");
    }

    AiExportService.ExportSnapshot snapshot(User actor,Request req) {
        return exports.prepareDownload(actor,new AiExportService.DownloadRequest(
                req.filters(),req.selectedWorkIds(),req.expectedSnapshotHash())).snapshot();
    }

    static AiExportService.ExportSnapshot filterSnapshotStudents(
            AiExportService.ExportSnapshot snapshot, List<StudentSelection> selectedStudents) {
        if (selectedStudents == null) return snapshot;
        Set<String> allowed = selectedStudents.stream()
                .map(s -> s.workId() + "/" + s.studentId())
                .collect(Collectors.toSet());
        Map<Long, List<AiExportService.StudentExportItem>> filtered = new LinkedHashMap<>();
        for (var work : snapshot.works()) {
            List<AiExportService.StudentExportItem> kept = snapshot.studentsByWork()
                    .getOrDefault(work.workId(), List.of())
                    .stream()
                    .filter(item -> allowed.contains(work.workId() + "/" + item.studentId()))
                    .toList();
            filtered.put(work.workId(), kept);
        }
        return new AiExportService.ExportSnapshot(
                snapshot.exportId(),
                snapshot.exportedAt(),
                snapshot.snapshotHash(),
                snapshot.filters(),
                snapshot.works(),
                snapshot.materialsByWork(),
                filtered
        );
    }

    static List<Handin> handins(AiExportService.ExportSnapshot snapshot) {
        List<Handin> result=new ArrayList<>();
        for (var work:snapshot.works()) {
            for (var row:snapshot.studentsByWork().getOrDefault(work.workId(),List.of())) {
                result.add(new Handin(work.workId(),row.studentId(),row.handinId(),row.revision(),
                        "submitted".equals(row.submissionStatus())));
            }
        }
        return result;
    }

    public Map<String,Object> enqueue(User actor, Request req) {
        return enqueue(actor,req,Origin.NEW);
    }

    /** What people read: v0.1 to v0.4, V1, V2, V2.1, V2.2 or V3. */
    static String evaluatorName(Object evaluator,Object version) {
        if (V0.equals(evaluator)) return "v"+(version==null ? EvaluationVersions.V0_NOW : version);
        return version==null ? (String) evaluator : "V"+version;
    }

    /** Refuses v0, V2 and V3 where they cannot work, with the reason. They never fall back to V1. */
    private static Map<Long,String> v2Profiles(Request req,AiExportService.ExportSnapshot snapshot,String evaluator) {
        var works=snapshot.works().stream().collect(Collectors.toMap(AiExportService.WorkRow::workId,Function.identity()));
        Map<Long,String> profiles=new LinkedHashMap<>();
        for (var a:req.assignments()) {
            var work=works.get(a.workId());
            require(work!=null,"Refresh the page and choose the lab week again.");
            var profile=EvaluatorV2Profiles.of(work.evaluatorProfile(),work.courseName());
            require(profile!=null,"Evaluator "+evaluatorName(evaluator,null)+" has no profile for "+work.courseName()+" yet. Choose V1.");
            require(a.manual()==null || a.manual().isBlank(),
                    "Evaluator "+evaluatorName(evaluator,null)+" reads the lab manual PDF of the week. Remove the pasted manual text or choose V1.");
            long manuals=snapshot.materialsByWork().getOrDefault(a.workId(),List.of()).stream()
                    .filter(m -> "LAB_MANUAL".equalsIgnoreCase(m.role()) && m.originalFilename()!=null
                            && m.originalFilename().toLowerCase(Locale.ROOT).endsWith(".pdf")).count();
            require(manuals==1,"Evaluator "+evaluatorName(evaluator,null)+" needs exactly one lab manual PDF for "+work.courseName()+" week "+work.weekNumber()+". Found "+manuals+".");
            profiles.put(a.workId(),profile.key());
        }
        return profiles;
    }

    private Map<String,Object> enqueue(User actor, Request req, Origin origin) {
        admin(actor);
        require(worker.configured(),"Configure RGUKT_WORKER_TOKEN on the portal and workstation first.");
        require(req!=null && req.selectedWorkIds()!=null && !req.selectedWorkIds().isEmpty()
                && req.assignments()!=null,"Select at least one lab week to evaluate.");
        String evaluator=versions.choose(req.evaluator());
        boolean third=V3.equals(evaluator);
        if (third) require(gemini.unavailable()==null,gemini.unavailable());
        if (req.selectedStudents()==null) {
            require(req.expectedSnapshotHash()!=null && !req.expectedSnapshotHash().isBlank(),
                    "Preview the selected lab weeks first.");
        } else {
            require(!req.selectedStudents().isEmpty(),
                    "Select at least one student submission to evaluate.");
        }
        Set<Long> selected=new HashSet<>(req.selectedWorkIds());
        require(selected.size()==req.selectedWorkIds().size() && selected.size()==req.assignments().size(),
                "Provide settings for each selected week.");
        for (var a:req.assignments()) {
            require(a!=null && a.workId()>0 && selected.remove(a.workId())
                            && (a.profile()==null ? !V1.equals(evaluator) : PROFILES.contains(a.profile())),
                    "Choose a valid subject profile for every assignment.");
            require(a.manual()==null || a.manual().length()<=30000,"Shorten the manual text.");
            require(a.experimentIds()!=null && !a.experimentIds().isEmpty() &&
                    a.experimentIds().stream().allMatch(s -> s!=null && !s.isBlank() && s.length()<=100)
                    && new HashSet<>(a.experimentIds()).size()==a.experimentIds().size(),"Provide unique experiment IDs.");
        }

        // Validate explicit student selections strictly belong to chosen weeks and have no duplicates
        if (req.selectedStudents() != null) {
            Set<Long> workSet = new HashSet<>(req.selectedWorkIds());
            Set<String> seenStudents = new HashSet<>();
            for (StudentSelection sel : req.selectedStudents()) {
                require(sel != null && sel.workId() > 0 && workSet.contains(sel.workId())
                        && sel.studentId() != null && !sel.studentId().isBlank() && sel.studentId().length() <= 32,
                        "Invalid student selection for the chosen lab week.");
                require(seenStudents.add(sel.workId() + "/" + sel.studentId().trim()),
                        "Duplicate student in selection.");
            }
        }

        var rawSnap = snapshot(actor,req);
        if (req.selectedStudents() != null) {
            var allKeys = handins(rawSnap).stream()
                    .collect(Collectors.toMap(h -> h.workId() + "/" + h.studentId(), Function.identity()));
            for (StudentSelection sel : req.selectedStudents()) {
                Handin matched = allKeys.get(sel.workId() + "/" + sel.studentId().trim());
                require(matched != null, "Selected student " + sel.studentId() + " does not belong to week #" + sel.workId() + ".");
                require(matched.submitted(), "Selected student " + sel.studentId() + " does not have a complete submission.");
            }
        }

        var normalizedStudents = req.selectedStudents() == null ? null :
                req.selectedStudents().stream().map(s -> new StudentSelection(s.workId(), s.studentId().trim())).toList();
        var effectiveReq = new Request(req.filters(), req.selectedWorkIds(), req.expectedSnapshotHash(),
                req.assignments(), normalizedStudents, evaluator);
        var filteredSnap = filterSnapshotStudents(rawSnap, normalizedStudents);
        var expected = handins(filteredSnap);
        require(!expected.isEmpty() && expected.stream().anyMatch(Handin::submitted),
                "No complete submissions in this selection.");
        var profiles=V1.equals(evaluator) ? null : v2Profiles(req,rawSnap,evaluator);
        // v0, V2 and V3 never send an email. Their reports are looked at on the page.
        boolean silent=origin.silent() || profiles!=null;

        String id=UUID.randomUUID().toString();
        long now=System.currentTimeMillis();
        try {
            tx.executeWithoutResult(status -> {
                db.update("""
                        INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json,students,
                            rerun_of,run_no,silent,notification,evaluator,evaluator_version,message,config_json)
                        VALUES(?,?,?,'QUEUED',?,?,?,?,?,?,?,?,?,?,?)
                        """,id,actor.getId(),now,encode(req.selectedWorkIds()),
                        encode(new JobPayload(effectiveReq,expected,profiles)),expected.size(),
                        origin.rerunOf(),origin.runNo(),silent,silent?"NOT_SENT":"PENDING",evaluator,V0.equals(evaluator) ? EvaluationVersions.V0_NOW : null,
                        third ? "Waiting for Gemini." : "Waiting for the evaluation workstation.",third ? encode(gemini.config()) : V0.equals(evaluator) ? encode(v0Config()) : null);
                // The table allows one waiting or running row per student and week, so simultaneous requests cannot both pass.
                db.batchUpdate("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state) VALUES(?,?,?,?,'QUEUED')",
                        expected.stream().filter(Handin::submitted)
                                .map(h -> new Object[]{id,h.workId(),h.studentId(),h.revision()}).toList());
                if (third) v3.create(id,now,expected.stream().filter(Handin::submitted)
                        .map(h -> new V3Tasks.NewTask(h.workId(),h.studentId(),h.handinId(),h.revision())).toList());
            });
        } catch (DuplicateKeyException ex) {
            throw new DuplicateEvaluationException(duplicateMessage(expected));
        }
        log.info("ai_job action=queued job_id={} actor_id={} students={} run={} evaluator={}",id,actor.getId(),expected.size(),origin.runNo(),evaluator);
        return Map.of("id",id,"status","QUEUED","studentCount",expected.size(),"evaluator",evaluator);
    }

    private Map<String,Object> v0Config() {
        return Map.of("ocr",ContextEvaluations.PROVIDER,"embeddingModel",embeddingModel);
    }

    private String duplicateMessage(List<Handin> expected) {
        Set<String> busy=new HashSet<>(db.queryForList(
                "SELECT CONCAT(work_id,'/',student_id) FROM lab_evaluation_students WHERE active=1",String.class));
        var names=expected.stream().filter(h -> busy.contains(h.workId()+"/"+h.studentId())).map(Handin::studentId).toList();
        return names.isEmpty() ? "Some of these evaluations are already queued or running. Refresh and try again."
                : "Evaluation already queued or running for: "+String.join(", ",names.subList(0,Math.min(5,names.size())))
                        +(names.size()>5 ? " (+"+(names.size()-5)+" more)" : "");
    }

    public Map<String,Object> studentStatuses(User actor, long workId) {
        admin(actor);
        Map<String, Map<String, Object>> statuses = new LinkedHashMap<>();
        // Reports are private to the administrator who asked for them, but work that is being evaluated is busy for everyone.
        db.query("""
                SELECT s.job_id,s.student_id,s.state,s.revision,s.marks,s.message,j.evaluator,j.evaluator_version,j.owner_id=? AS mine,j.state='PAUSED' AS paused,v.decision,v.note
                FROM lab_evaluation_students s JOIN lab_evaluation_jobs j ON j.id=s.job_id
                LEFT JOIN lab_evaluation_reviews v ON v.job_id=s.job_id AND v.work_id=s.work_id AND v.student_id=s.student_id
                WHERE s.work_id=? AND (j.owner_id=? OR s.active=1)
                  -- After a deletion the numbering starts again; an evaluation never describes a file handed in later.
                  AND (s.active=1 OR NOT EXISTS (SELECT 1 FROM academic_handins h WHERE h.work_id=s.work_id
                       AND h.student_id=s.student_id AND h.revision=s.revision AND h.submitted_ms>j.created_ms))
                ORDER BY j.created_ms, s.student_id
                """, rs -> {
            String student=rs.getString("student_id"),state=rs.getString("state");
            boolean noReport="FAILED".equals(state) || "NEEDS_REVIEW".equals(state);
            if (noReport && statuses.containsKey(student)
                    && "EVALUATED".equals(statuses.get(student).get("status"))) return;
            var entry=new LinkedHashMap<String,Object>();
            entry.put("status",rs.getBoolean("paused") && !noReport && !"EVALUATED".equals(state) ? "PAUSED" : state);
            entry.put("evaluator",evaluatorName(rs.getString("evaluator"),rs.getString("evaluator_version")));
            if (rs.getBoolean("mine")) entry.put("jobId",rs.getString("job_id"));
            if (noReport) entry.put("message",rs.getString("message"));
            if ("EVALUATED".equals(state)) {
                entry.put("revision",rs.getObject("revision"));
                // What the teacher of the lab decided about this draft.
                if (rs.getString("decision")!=null) {
                    entry.put("decision",rs.getString("decision"));
                    entry.put("note",rs.getString("note"));
                }
                // One total out of 100 per experiment; null where an experiment has no mark.
                if (rs.getString("marks")!=null) entry.put("marks",decode(rs.getString("marks"),List.class));
            }
            statuses.put(student,entry);
        }, actor.getId(), workId, actor.getId());

        // Fetch week metadata (manual availability, course name, section, week number/title) in one query
        var metaRows = db.queryForList("""
                SELECT w.id AS workId, w.week_number AS weekNumber, w.title AS weekTitle,
                       w.workbook_key AS workbookKey,
                       c.lab_name AS courseName, c.evaluator_profile AS evaluatorProfile, s.branch, s.year_level AS yearLevel,
                       s.section_name AS sectionName, s.session_year AS sessionYear, s.semester,
                       (SELECT COUNT(*) FROM academic_work_resources r WHERE r.work_id = w.id AND LOWER(r.original_filename) LIKE '%.pdf') AS pdfManualCount
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE w.id = ?
                """, workId);
        Map<String, Object> weekMeta = new LinkedHashMap<>();
        if (!metaRows.isEmpty()) {
            var m = metaRows.getFirst();
            boolean hasManual = m.get("workbookKey") != null
                    || ((Number) m.get("pdfManualCount")).intValue() > 0;
            weekMeta.put("workId", m.get("workId"));
            weekMeta.put("weekNumber", m.get("weekNumber"));
            weekMeta.put("weekTitle", m.get("weekTitle"));
            weekMeta.put("courseName", m.get("courseName"));
            weekMeta.put("branch", m.get("branch"));
            weekMeta.put("yearLevel", m.get("yearLevel"));
            weekMeta.put("sectionName", m.get("sectionName"));
            weekMeta.put("sessionYear", m.get("sessionYear"));
            weekMeta.put("semester", m.get("semester"));
            weekMeta.put("manualAvailable", hasManual);
            // Null: this subject cannot use V2 or V3.
            weekMeta.put("v2Profile", EvaluatorV2Profiles.label(m.get("evaluatorProfile"), m.get("courseName")));
        }
        // Null: V3 can be used. Otherwise the reason, for the page.
        weekMeta.put("v3Unavailable", gemini.unavailable());

        var response = new LinkedHashMap<String, Object>();
        response.put("workId", workId);
        response.put("weekMeta", weekMeta);
        response.put("statuses", statuses);
        return response;
    }

    public enum Control { PAUSE, CONTINUE, CANCEL }

    /**
     * Pauses, continues or cancels evaluations of this administrator. The workstation hears of it with its next sign of life, within 15 seconds.
     * A pause keeps the place in the queue and, on the workstation for one day, the students that are finished. Nobody else can be asked to
     * evaluate them meanwhile. A cancelled job frees its students and delivers nothing. Reports of other jobs stay as they are.
     */
    public Map<String,Object> control(User actor,Control action,List<String> ids) {
        admin(actor);
        require(action!=null && ids!=null && !ids.isEmpty() && ids.size()<=500 && ids.stream().noneMatch(Objects::isNull),"Choose at least one evaluation.");
        var chosen=new LinkedHashSet<>(ids);
        int changed=0;
        for (String id:chosen) if (Boolean.TRUE.equals(tx.execute(status -> control(actor,action,id)))) changed++;
        log.info("ai_job action={} jobs={} unchanged={}",action.name().toLowerCase(Locale.ROOT),changed,chosen.size()-changed);
        return Map.of("changed",changed,"unchanged",chosen.size()-changed);
    }

    private boolean control(User actor,Control action,String id) {
        String mine=" WHERE id=? AND owner_id=? AND evaluator<>'V3' AND state IN ";
        boolean done=switch (action) {
            // The lease stays: results that are on their way at this moment are still saved.
            case PAUSE -> db.update("UPDATE lab_evaluation_jobs SET state='PAUSED',message='Paused by the administrator.'"+mine+"('QUEUED','RUNNING')",id,actor.getId())==1;
            // A pause is no failed start, so it does not count towards the three starts of a job.
            case CONTINUE -> db.update("UPDATE lab_evaluation_jobs SET state='QUEUED',lease_id=NULL,attempts=0,message='Waiting for the evaluation workstation.'"
                    +mine+"('PAUSED')",id,actor.getId())==1;
            case CANCEL -> db.update("UPDATE lab_evaluation_jobs SET state='CANCELLED',lease_id=NULL,notification='NOT_SENT',finished_ms=?,message=?"
                    +mine+"('QUEUED','RUNNING','PAUSED')",System.currentTimeMillis(),CANCELLED,id,actor.getId())==1;
        };
        if (done && action==Control.CANCEL) db.update("UPDATE lab_evaluation_students SET state='FAILED',message=? WHERE job_id=?",CANCELLED,id);
        else if (done) db.update("UPDATE lab_evaluation_students SET state='QUEUED' WHERE job_id=?",id);
        return done;
    }

    private Source finished(User actor, String jobId) {
        admin(actor);
        var source = db.query("SELECT state,request_json,result_json,rerun_of,silent,evaluator FROM lab_evaluation_jobs WHERE id=? AND owner_id=?",
                (rs, n) -> new Source(rs.getString(1), decode(rs.getString(2), JobPayload.class), rs.getString(3), rs.getString(4), rs.getBoolean(5), rs.getString(6)),
                jobId, actor.getId()).stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Job not found."));
        require(!OPEN.contains(source.state()), "Wait for this job to finish before running it again.");
        return source;
    }

    private static Request again(JobPayload payload, List<StudentSelection> students, String evaluator) {
        Set<Long> workIds = students.stream().map(StudentSelection::workId).collect(Collectors.toCollection(LinkedHashSet::new));
        var assignments = payload.request().assignments().stream().filter(a -> workIds.contains(a.workId())).toList();
        return new Request(payload.request().filters(), new ArrayList<>(workIds), null, assignments, students, evaluator);
    }

    private static List<StudentSelection> submitted(List<Handin> handins) {
        return handins.stream().filter(Handin::submitted).map(h -> new StudentSelection(h.workId(), h.studentId())).toList();
    }

    public Map<String,Object> retryFailed(User actor, String jobId) {
        Source source = finished(actor, jobId);
        List<StudentSelection> retryTargets = source.result() == null ? submitted(source.payload().handins())
                : decode(source.result(), ResultBatch.class).results().stream()
                        .filter(r -> "FAILED".equals(r.status()) && r.handinId() != null)
                        .map(r -> new StudentSelection(r.workId(), r.studentId()))
                        .toList();
        require(!retryTargets.isEmpty(), "No failed student evaluations to retry in this job.");
        // Retrying part of a silent run must stay silent. The version is always that of the job.
        return enqueue(actor, again(source.payload(), retryTargets, source.evaluator()), new Origin(null, 1, source.silent()));
    }

    /**
     * Evaluates every student of a finished job again, or only the chosen ones, whatever the earlier result was.
     * The result is a new job, so earlier reports stay. No email is sent, and earlier model answers are not reused.
     * The evaluator is chosen anew each time. Without a choice it is the default one.
     */
    public Map<String,Object> forceRerun(User actor, String jobId, List<StudentSelection> only, String evaluator) {
        Source source = finished(actor, jobId);
        List<StudentSelection> targets = submitted(source.payload().handins());
        if (only != null) {
            require(!only.isEmpty() && targets.containsAll(only), "Choose students of this job.");
            targets = targets.stream().filter(new HashSet<>(only)::contains).toList();
        }
        require(!targets.isEmpty(), "This job has no submissions to evaluate.");
        // Work can be deleted after a job. That must not block everyone else.
        Set<StudentSelection> current = new HashSet<>(submitted(handins(snapshot(actor, again(source.payload(), targets, null)))));
        List<StudentSelection> kept = targets.stream().filter(current::contains).toList();
        require(!kept.isEmpty(), "These submissions no longer exist.");
        String first = source.rerunOf() == null ? jobId : source.rerunOf();
        Integer last = db.queryForObject("SELECT MAX(run_no) FROM lab_evaluation_jobs WHERE id=? OR rerun_of=?", Integer.class, first, first);
        var queued = new LinkedHashMap<>(enqueue(actor, again(source.payload(), kept, versions.choose(evaluator)), new Origin(first, (last == null ? 1 : last) + 1, true)));
        queued.put("leftOut", targets.size() - kept.size());
        return queued;
    }

    private Map<String,Object> summary(Map<String,Object> r,Map<Long,Map<String,Object>> workLookup) {
        Long[] workIds=decode((String) r.get("work_ids"),Long[].class);
        String state=(String) r.get("state");
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("id",r.get("id"));
        data.put("createdAt",instant(r.get("created_ms")));
        data.put("startedAt",instant(r.get("started_ms")));
        data.put("finishedAt",instant(r.get("finished_ms")));
        data.put("status",state);
        data.put("workIds",workIds);
        data.put("workMeta",Arrays.stream(workIds).filter(workLookup::containsKey).map(workLookup::get).toList());
        data.put("totalStudents",r.get("students"));
        boolean finished=!OPEN.contains(state);
        int reports=((Number) r.get("reports")).intValue(),failed=((Number) r.get("failed")).intValue();
        data.put("reportCount",reports);
        // Counted here and not read from the skipped column, which included failed students in older jobs.
        data.put("failed",finished ? failed : 0);
        data.put("skipped",finished ? Math.max(0,((Number) r.get("students")).intValue()-reports-failed) : 0);
        data.put("canRetry",finished && failed>0);
        data.put("canRerun",finished);
        data.put("canControl",!finished && !V3.equals(r.get("evaluator")));
        data.put("rerunOf",r.get("rerun_of"));
        data.put("runNo",r.get("run_no"));
        data.put("silent",r.get("silent"));
        data.put("evaluator",r.get("evaluator"));
        data.put("evaluatorName",evaluatorName(r.get("evaluator"),r.get("evaluator_version")));
        if (r.get("config_json")!=null) data.put("config",decode((String) r.get("config_json"),Map.class));
        data.put("message",r.get("message"));
        data.put("notification",r.get("notification"));
        return data;
    }

    private static String instant(Object ms) {
        return ms==null ? null : Instant.ofEpochMilli(((Number) ms).longValue()).toString();
    }

    private Map<Long,Map<String,Object>> loadWorkLookup(Set<Long> workIds) {
        if (workIds.isEmpty()) return Map.of();
        String placeholders = workIds.stream().map(id -> "?").collect(Collectors.joining(","));
        var rows = db.queryForList("""
                SELECT w.id AS workId, w.week_number AS weekNumber, w.title AS weekTitle,
                       c.lab_name AS courseName, c.evaluator_profile AS evaluatorProfile, s.section_name AS sectionName,
                       s.branch, s.year_level AS yearLevel
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE w.id IN (""" + placeholders + ")", workIds.toArray());
        Map<Long,Map<String,Object>> map = new HashMap<>();
        for (var r : rows) {
            r.put("v2Profile", EvaluatorV2Profiles.label(r.remove("evaluatorProfile"), r.get("courseName")));
            r.put("v3Unavailable", gemini.unavailable());
            map.put(((Number) r.get("workId")).longValue(), r);
        }
        return map;
    }

    public List<Map<String,Object>> list(User actor) {
        admin(actor);
        var rows = db.queryForList("SELECT "+SUMMARY+" FROM lab_evaluation_jobs j WHERE owner_id=? ORDER BY created_ms DESC LIMIT 100",
                actor.getId());
        Set<Long> allWorkIds = new HashSet<>();
        for (var r : rows) Collections.addAll(allWorkIds,decode((String) r.get("work_ids"),Long[].class));
        var workLookup = loadWorkLookup(allWorkIds);
        return rows.stream().map(r -> summary(r,workLookup)).toList();
    }

    public Map<String,Object> detail(User actor,String id) {
        admin(actor);
        var row=db.queryForList("SELECT "+SUMMARY+",result_json FROM lab_evaluation_jobs j WHERE id=? AND owner_id=?",id,actor.getId())
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Job not found."));
        var data=summary(row,loadWorkLookup(new HashSet<>(List.of(decode((String) row.get("work_ids"),Long[].class)))));
        String result=(String) row.get("result_json");
        // The reports of V3 are saved student by student, so they can be read before the job ends.
        data.put("results",V3.equals(row.get("evaluator")) ? withoutWork(id,row) : result==null ? List.of() : decode(result,ResultBatch.class).results());
        // Which report pages exist, as "work/student". The pages themselves are large and are loaded one at a time.
        Map<String,List<String>> pages=new HashMap<>();
        db.query("SELECT work_id,student_id,report_html IS NOT NULL,student_html IS NOT NULL,transcript IS NOT NULL FROM lab_evaluation_artifacts WHERE job_id=?",rs -> {
            var views=new ArrayList<String>();
            if (rs.getBoolean(3)) views.add("faculty");
            if (rs.getBoolean(4)) views.add("student");
            if (rs.getBoolean(5)) views.add("ocr");
            pages.put(rs.getLong(1)+"/"+rs.getString(2),views);
        },id);
        data.put("reportPages",pages);
        return data;
    }

    /** Every result that a V3 job has now, with those who handed in nothing. */
    private List<Result> withoutWork(String id,Map<String,Object> row) {
        var rows=new ArrayList<>(v3.results(id));
        String payload=db.queryForObject("SELECT request_json FROM lab_evaluation_jobs WHERE id=?",String.class,id);
        rows.addAll(skipped(decode(payload,JobPayload.class)));
        return rows;
    }

    static List<Result> skipped(JobPayload payload) {
        return payload.handins().stream().filter(h -> !h.submitted())
                .map(h -> new Result(h.workId(),h.studentId(),h.handinId(),h.revision(),"SKIPPED","No submission.",null)).toList();
    }

    /**
     * The time report of the administrator's own job: created, started, finished, and what happened for each submission.
     * A job from before the times were kept has no students here.
     */
    @SuppressWarnings("unchecked")
    public Map<String,Object> times(User actor,String id) {
        admin(actor);
        var row=db.queryForList("SELECT "+SUMMARY+",attempts,timing_json FROM lab_evaluation_jobs j WHERE id=? AND owner_id=?",id,actor.getId())
                .stream().findFirst().orElseThrow(()->new ResourceNotFoundException("Job not found."));
        var data=summary(row,loadWorkLookup(new HashSet<>(List.of(decode((String) row.get("work_ids"),Long[].class)))));
        long now=System.currentTimeMillis();
        Number created=(Number) row.get("created_ms"),started=(Number) row.get("started_ms"),finished=(Number) row.get("finished_ms");
        boolean active=OPEN.contains((String) row.get("state"));
        long end=finished!=null ? finished.longValue() : now;
        data.put("serverTime",now);
        data.put("starts",row.get("attempts"));
        // Unknown for older jobs, never guessed.
        data.put("waitedSeconds",started!=null ? (started.longValue()-created.longValue())/1000 : active ? (now-created.longValue())/1000 : null);
        data.put("workedSeconds",started!=null && (active || finished!=null) ? (end-started.longValue())/1000 : null);
        data.put("elapsedSeconds",active || finished!=null ? (end-created.longValue())/1000 : null);
        Map<String,String> states=new HashMap<>();
        db.query("SELECT work_id,student_id,state FROM lab_evaluation_students WHERE job_id=?",
                rs -> { states.put(rs.getLong(1)+"/"+rs.getString(2),rs.getString(3)); },id);
        List<Map<String,Object>> students=new ArrayList<>();
        String stored=(String) row.get("timing_json");
        var timing=V3.equals(row.get("evaluator")) ? v3.timing(id)
                : stored==null ? mapper.createObjectNode() : decode(stored,com.fasterxml.jackson.databind.JsonNode.class);
        for (var student:timing.path("students")) {
            var entry=new LinkedHashMap<String,Object>();
            entry.put("workId",student.path("workId").asLong());
            entry.put("studentId",student.path("studentId").asText());
            entry.put("status",states.getOrDefault(entry.get("workId")+"/"+entry.get("studentId"),"SKIPPED"));
            entry.putAll(EvaluationTimes.student(student.path("events")));
            students.add(entry);
        }
        data.put("recorded",stored!=null || !students.isEmpty());
        data.put("steps",timing.path("steps"));
        data.put("students",students);
        return decode(encode(data),Map.class); // plain values only
    }

    /** Never lets a fault in the times stop a finished evaluation. */
    String timing(JobPayload payload,Map<String,Object> sent,String id) {
        if (sent==null) return null;
        try {
            var kept=EvaluationTimes.clean(mapper.valueToTree(sent),
                    payload.handins().stream().map(h -> h.workId()+"/"+h.studentId()).collect(Collectors.toSet()));
            return kept==null ? null : within(encode(kept));
        } catch (RuntimeException ex) {
            log.warn("ai_job action=timing result=not_saved job_id={} error_type={}",id,ex.getClass().getSimpleName());
            return null;
        }
    }

    /** One stored page of the administrator's own job. */
    public Map<String,Object> reportPage(User actor,String id,long workId,String studentId,String view) {
        admin(actor);
        if (db.queryForObject("SELECT COUNT(*) FROM lab_evaluation_jobs WHERE id=? AND owner_id=?",Integer.class,id,actor.getId())==0) {
            throw new ResourceNotFoundException("This report page was not found.");
        }
        return storedPage(id,workId,studentId,view);
    }

    private static final Map<String,String> PAGES=Map.of("faculty","report_html","student","student_html","ocr","transcript");

    /**
     * The faculty report, the student report or the OCR text. The caller has checked who may see it.
     * It is sent as text, so a browser never opens it as a page of the portal itself.
     */
    Map<String,Object> storedPage(String id,long workId,String studentId,String view) {
        String column=PAGES.get(view);
        require(column!=null,"Choose the faculty report, the student report or the OCR text.");
        var row=db.queryForList("SELECT j.evaluator,j.evaluator_version,a."+column+" AS page"
                        +" FROM lab_evaluation_artifacts a JOIN lab_evaluation_jobs j ON j.id=a.job_id"
                        +" WHERE a.job_id=? AND a.work_id=? AND a.student_id=?",id,workId,studentId)
                .stream().filter(r -> r.get("page")!=null).findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("This report page was not found."));
        String page=(String) row.get("page"),name=evaluatorName(row.get("evaluator"),row.get("evaluator_version"));
        return "ocr".equals(view) ? Map.of("evaluator",name,"text",EvaluationExportService.ocrText(decode(page,com.fasterxml.jackson.databind.JsonNode.class),"text"))
                : Map.of("evaluator",name,"html",page);
    }

    @Transactional
    public Claim claim() {
        long now=System.currentTimeMillis();
        db.update("""
                UPDATE lab_evaluation_jobs SET state='FAILED',notification='NOT_SENT',message='Worker timed out. Run again.',finished_ms=?
                WHERE state='RUNNING' AND lease_until<? AND attempts>=3 AND evaluator<>'V3'
                """, now, now);
        db.update("""
                UPDATE lab_evaluation_students s JOIN lab_evaluation_jobs j ON j.id=s.job_id
                SET s.state='FAILED',s.message=j.message WHERE s.active=1 AND j.state='FAILED' AND j.evaluator<>'V3'
                """);
        var candidates=db.query("""
                SELECT id, request_json, rerun_of IS NOT NULL, evaluator FROM lab_evaluation_jobs
                WHERE evaluator<>'V3' AND (state='QUEUED' OR (state='RUNNING' AND lease_until<? AND attempts<3))
                ORDER BY created_ms LIMIT 1 FOR UPDATE SKIP LOCKED
                """,(rs,n)->new Claim(rs.getString(1),UUID.randomUUID().toString(),
                        decode(rs.getString(2),JobPayload.class).settings(),rs.getBoolean(3),rs.getString(4)),now);
        if(candidates.isEmpty()) return null;
        Claim item=candidates.getFirst();
        db.update("""
                UPDATE lab_evaluation_jobs SET state='RUNNING',lease_id=?,lease_until=?,attempts=attempts+1,
                started_ms=COALESCE(started_ms,?),message='Processing on the evaluation workstation.' WHERE id=?
                """,item.lease(),now+LEASE_MS,now,item.id());
        db.update("UPDATE lab_evaluation_students SET state='RUNNING' WHERE job_id=?",item.id());
        return item;
    }

    /** When the oldest job that waits for the workstation was asked for, or null. V3 has its own queue (V3Evaluations). */
    Long oldestWaiting() {
        return db.queryForObject("""
                SELECT MIN(created_ms) FROM lab_evaluation_jobs
                WHERE evaluator<>'V3' AND (state='QUEUED' OR (state='RUNNING' AND lease_until<? AND attempts<3))
                """,Long.class,System.currentTimeMillis());
    }

    private Running active(String id,String lease) { return held(id,lease,"('RUNNING')"); }

    private Running held(String id,String lease,String states) {
        return db.query("""
                SELECT owner_id,request_json,silent,evaluator FROM lab_evaluation_jobs
                WHERE id=? AND lease_id=? AND lease_until>? AND state IN
                """+states,(rs,n)->new Running(rs.getLong(1),decode(rs.getString(2),JobPayload.class),rs.getBoolean(3),rs.getString(4)),
                id,lease,System.currentTimeMillis()).stream().findFirst().orElseThrow(LeaseExpired::new);
    }

    /** The job that a workstation holds now, for the questions that only one evaluator may ask. */
    JobPayload running(String id,String lease,String evaluator) {
        var job=active(id,lease);
        require(evaluator.equals(job.evaluator()),"This question belongs to another evaluator.");
        return job.payload();
    }

    public record Progress(String stage, int current, int total) {
        String description() {
            if (stage == null || current < 0 || total < 0 || current > 10000 || total > 10000) return null;
            return switch (stage) {
                case "transcription" -> "Reading page " + current;
                case "question", "verification" -> current > 0 && current <= total
                        ? ("question".equals(stage) ? "Reviewing" : "Verifying") + " question " + current + " of " + total
                        : null;
                case "submission" -> current > 0 && current <= total ? "Evaluating submission " + current + " of " + total : null;
                case "scoring" -> "Checking marks";
                case "code_analysis" -> "Code analysis";
                case "question_checks" -> "Questions and marks";
                case "context" -> current > 0 && current <= total ? "Looking up course knowledge " + current + " of " + total : null;
                case "processing" -> "Processing submission";
                default -> null;
            };
        }
    }

    public void heartbeat(String id,String lease) {
        heartbeat(id,lease,null);
    }

    public void heartbeat(String id,String lease,Progress progress) {
        long now=System.currentTimeMillis();
        int updated=db.update("""
                UPDATE lab_evaluation_jobs SET lease_until=?, message=COALESCE(?,message)
                WHERE id=? AND lease_id=? AND state='RUNNING' AND lease_until>?
                """,now+LEASE_MS,progress == null ? null : progress.description(),id,lease,now);
        if(updated!=1) throw new LeaseExpired();
    }

    public StreamingResponseBody download(String id,String lease) {
        var job=active(id,lease);
        try {
            User owner=users.findById(job.owner()).orElseThrow(LeaseExpired::new);
            admin(owner);
            var rawSnap=snapshot(owner,job.payload().request());
            var snap=filterSnapshotStudents(rawSnap, job.payload().request().selectedStudents());
            if (!handins(snap).equals(job.payload().handins())) throw new LeaseExpired();
            return stream -> exports.streamZip(snap,stream);
        } catch (RuntimeException ex) {
            fail(id,lease,"Export changed or unavailable. Preview the assignments again.");
            throw new LeaseExpired();
        }
    }

    public void fail(String id,String lease,String message) {
        fail(id,lease,message,null);
    }

    /** timing: what happened until the failure, when the workstation could still say it. */
    public void fail(String id,String lease,String message,Map<String,Object> timing) {
        String times=timing==null ? null : timing(active(id,lease).payload(),timing,id);
        tx.executeWithoutResult(status -> failJob(id,lease,message,times));
    }

    private void failJob(String id,String lease,String message,String timing) {
        long now=System.currentTimeMillis();
        int updated=db.update("""
                UPDATE lab_evaluation_jobs SET state='FAILED',message=?,notification='NOT_SENT',lease_id=NULL,finished_ms=?,timing_json=?
                WHERE id=? AND lease_id=? AND state='RUNNING' AND lease_until>?
                """,message,now,timing,id,lease,now);
        if(updated!=1) throw new LeaseExpired();
        db.update("UPDATE lab_evaluation_students SET state='FAILED',message=? WHERE job_id=?",message,id);
        log.warn("ai_job action=failed job_id={}",id);
    }

    int validate(JobPayload payload,ResultBatch batch,String evaluator) {
        require(batch!=null && batch.results()!=null && batch.results().size()==payload.handins().size(),
                "The worker must account for every assignment and student.");
        // A workstation that does not know V2 would answer without a version. Its V1 result must not pass as V2.
        require(evaluator.equals(batch.evaluator()==null ? V1 : batch.evaluator()),"The results come from a different evaluator.");
        boolean v2=!V1.equals(evaluator); // v0 and V3 mark like V2.2
        require(batch.evaluatorVersion()==null || v2 && batch.evaluatorVersion().matches(evaluator.substring(1)+"(\\.\\d{1,3})?"),"The results come from an unknown version.");
        var settings=payload.settings().stream().collect(Collectors.toMap(Assignment::workId, Function.identity()));
        var byStudent=payload.handins().stream().collect(Collectors.toMap(h->h.workId()+"/"+h.studentId(), Function.identity()));
        int drafts=0;
        for (var row:batch.results()) {
            var expected=byStudent.remove(row.workId()+"/"+row.studentId());
            require(expected!=null && Objects.equals(row.handinId(),expected.handinId())
                    && Objects.equals(row.revision(),expected.revision()),"Mismatched submission identity.");
            if (!"DRAFT".equals(row.status())) {
                require(("SKIPPED".equals(row.status()) || "FAILED".equals(row.status())
                        || v2 && "NEEDS_REVIEW".equals(row.status())) && row.evaluation()==null,
                        "Unexpected result status.");
                continue;
            }
            require(!V0.equals(evaluator) || row.context()!=null,"The context of this evaluation is missing.");
            var data=mapper.valueToTree(row.evaluation());
            var config=settings.get(row.workId());
            String profile=v2 ? EvaluatorV2Profiles.byKey(config.profile()).reportProfile() : config.profile();
            require(expected.submitted() && "provisional".equals(data.path("status").asText())
                    && row.studentId().equals(data.path("student").path("id").asText())
                    && profile.equals(data.path("inputs_summary").path("lab_profile").asText())
                    && !data.path("inputs_summary").path("execution_verified").asBoolean(true),"Invalid draft.");
            var ids=new HashSet<>(config.experimentIds());
            for (var exp:data.path("faculty_view").path("experiments")) {
                require(ids.remove(exp.path("experiment_id").asText()),"Invalid experiment.");
                var marks=exp.path("marks");
                var dims=marks.path("dimensions");
                require(dims.isArray() && dims.size()==5,"Expected five dimensions.");
                double total=0;
                for(int i=0;i<5;i++){
                    var dim=dims.get(i);
                    double score=dim.path("score").asDouble(-1);
                    require(("D"+(i+1)).equals(dim.path("id").asText()) && score>=0 && score<=20,"Invalid mark.");
                    total+=score;
                }
                require(Math.abs(total-marks.path("total").asDouble(-1))<0.00001,"Inconsistent total.");
            }
            require(ids.isEmpty(),"Missing experiment.");
            drafts++;
        }
        return drafts;
    }

    /** How a job with these numbers ends. */
    record Ending(String state,String message) {
        static Ending of(int reports,int skipped,int failed) {
            if (reports>0) return new Ending(skipped+failed>0 ? "PARTIAL" : "COMPLETED","Private drafts ready for admin review.");
            // Every submission was cleanly held by moderation/preflight; no technical failure occurred.
            if (failed==0 && skipped>0) return new Ending("NEEDS_REVIEW","Completed — all submissions require manual review.");
            return new Ending("FAILED","No reports generated. Review the job details.");
        }
    }

    public void complete(String id,String lease,ResultBatch batch) {
        var job=held(id,lease,DELIVERING);
        int count=validate(job.payload(),batch,job.evaluator());
        int failed=(int) batch.results().stream().filter(r -> "FAILED".equals(r.status())).count();
        int skipped=batch.results().size()-count-failed;
        boolean mail=count>0 && !job.silent();
        var end=Ending.of(count,skipped,failed);
        String state=end.state(),message=end.message();
        String times=timing(job.payload(),batch.timing(),id);
        long now=System.currentTimeMillis();
        // Only the winning lease may trigger a single notification, after saving the reports.
        tx.executeWithoutResult(status -> {
        int updated=db.update("""
                UPDATE lab_evaluation_jobs SET state=?,reports=?,skipped=?,result_json=?,message=?,lease_id=NULL,notification=?,evaluator_version=?,
                    finished_ms=?,timing_json=?
                WHERE id=? AND lease_id=? AND lease_until>? AND state IN
                """+DELIVERING,state,count,skipped,encode(new ResultBatch(batch.results().stream().map(Result::withoutArtifacts).toList())),
                message,mail?"PENDING":"NOT_SENT",batch.evaluatorVersion(),now,times,id,lease,now);
        if(updated!=1) throw new LeaseExpired();
        db.update("DELETE FROM lab_evaluation_students WHERE job_id=?",id);
        db.batchUpdate("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state,marks,message) VALUES(?,?,?,?,?,?,?)",
                batch.results().stream().filter(row -> !"SKIPPED".equals(row.status())).map(row -> new Object[]{id,row.workId(),row.studentId(),
                        row.revision(),"DRAFT".equals(row.status()) ? "EVALUATED" : row.status(),totals(row),shorten(row.message())}).toList());
        for (var row:batch.results()) saveArtifacts(id,row);
        if (V0.equals(job.evaluator())) for (var row:batch.results()) contexts.finished(id,row.workId(),row.studentId(),row.status(),row.context());
        });
        log.info("ai_job action=finished job_id={} state={} reports={} skipped={} failed={}",id,state,count,skipped,failed);
        if(mail) db.update("UPDATE lab_evaluation_jobs SET notification=? WHERE id=?",notifyOwner(job.owner(),count),id);
    }

    void saveArtifacts(String id,Result row) {
        String transcript=row.transcript()==null ? null : within(encode(row.transcript()));
        String html="DRAFT".equals(row.status()) ? within(row.reportHtml()) : null;
        String student="DRAFT".equals(row.status()) ? within(row.studentHtml()) : null;
        if (transcript==null && html==null && student==null) return;
        db.update("INSERT INTO lab_evaluation_artifacts(job_id,work_id,student_id,transcript,report_html,student_html) VALUES(?,?,?,?,?,?)",
                id,row.workId(),row.studentId(),transcript,html,student);
    }

    private static String within(String text) {
        return text!=null && !text.isBlank() && text.length()<=MAX_ARTIFACT ? text : null;
    }

    String totals(Result row) {
        if (row.evaluation()==null) return null;
        List<Object> totals=new ArrayList<>();
        for (var exp:mapper.valueToTree(row.evaluation()).path("faculty_view").path("experiments")) {
            var total=exp.path("marks").path("total");
            totals.add(total.isNumber() ? total.numberValue() : null);
        }
        return encode(totals);
    }

    static String shorten(String text) {
        return text==null ? "" : text.substring(0,Math.min(400,text.length()));
    }

    String notifyOwner(long owner,int count) {
        try {
            var user=users.findById(owner).orElse(null);
            if(user==null || !user.isEnabled() || user.getRole()!=Role.ADMIN || user.getEmail()==null ||
                    !user.getEmail().matches("[^\\s,;<>@]+@[^\\s,;<>@]+")) return "NOT_SENT";
            if(!email.isConfigured()) return "UNAVAILABLE";
            return email.sendEmail(user.getEmail(),"RGUKT lab reports are ready",
                    count+" private lab report(s) generated. Sign in to the admin portal and open AI evaluations to review them.")
                    .isSuccess() ? "SENT" : "FAILED";
        } catch(RuntimeException ex) {
            log.warn("ai_job action=notify result=failed error_type={}",ex.getClass().getSimpleName());
            return "FAILED";
        }
    }
}
