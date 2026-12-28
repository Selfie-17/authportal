package com.selva.authportal.service;

import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DuplicateKeyException;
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
    private static final Set<String> PROFILES = Set.of("data_structures_lab","oop_java_lab",
            "data_science_python_lab","web_technologies_lab","ann_lab","ads_python_lab");
    private static final String SUMMARY =
            "id,created_ms,state,work_ids,reports,skipped,message,notification,students,"
            + "EXISTS(SELECT 1 FROM lab_evaluation_students s WHERE s.job_id=j.id AND s.state='FAILED') AS has_failed";
    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final AiExportService exports;
    private final UserRepository users;
    private final EmailService email;
    private final AnalysisWorkerAccess worker;
    private final TransactionTemplate tx;

    public record Assignment(long workId,String profile,String manual,List<String> experimentIds) {}
    public record StudentSelection(long workId,String studentId) {}
    public record Request(AiExportService.FilterRequest filters,List<Long> selectedWorkIds,
                          String expectedSnapshotHash,List<Assignment> assignments,
                          List<StudentSelection> selectedStudents) {}
    public record Result(long workId,String studentId,Long handinId,Integer revision,
                         String status,String message,Map<String,Object> evaluation) {}
    public record ResultBatch(List<Result> results) {}
    public record Claim(String id,String lease,List<Assignment> assignments) {}
    private record Handin(long workId,String studentId,Long handinId,Integer revision,boolean submitted) {}
    private record JobPayload(Request request,List<Handin> handins) {}
    private record Running(long owner,JobPayload payload) {}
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

    private static void admin(User user) {
        if (user==null || user.getRole()!=Role.ADMIN || !user.isEnabled())
            throw new AccessDeniedException("Active administrator required");
    }

    private AiExportService.ExportSnapshot snapshot(User actor,Request req) {
        return exports.prepareDownload(actor,new AiExportService.DownloadRequest(
                req.filters(),req.selectedWorkIds(),req.expectedSnapshotHash())).snapshot();
    }

    private static AiExportService.ExportSnapshot filterSnapshotStudents(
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

    private static List<Handin> handins(AiExportService.ExportSnapshot snapshot) {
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
        admin(actor);
        require(worker.configured(),"Configure RGUKT_WORKER_TOKEN on the portal and workstation first.");
        require(req!=null && req.selectedWorkIds()!=null && !req.selectedWorkIds().isEmpty()
                && req.assignments()!=null,"Select at least one lab week to evaluate.");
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
            require(a!=null && a.workId()>0 && selected.remove(a.workId()) && a.profile()!=null && PROFILES.contains(a.profile()),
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
                req.assignments(), normalizedStudents);
        var filteredSnap = filterSnapshotStudents(rawSnap, normalizedStudents);
        var expected = handins(filteredSnap);
        require(!expected.isEmpty() && expected.stream().anyMatch(Handin::submitted),
                "No complete submissions in this selection.");

        String id=UUID.randomUUID().toString();
        try {
            tx.executeWithoutResult(status -> {
                db.update("""
                        INSERT INTO lab_evaluation_jobs(id,owner_id,created_ms,state,work_ids,request_json,message,students)
                        VALUES(?,?,?,'QUEUED',?,?,'Waiting for the evaluation workstation.',?)
                        """,id,actor.getId(),System.currentTimeMillis(),encode(req.selectedWorkIds()),
                        encode(new JobPayload(effectiveReq,expected)),expected.size());
                // The table allows one waiting or running row per student and week, so simultaneous requests cannot both pass.
                db.batchUpdate("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state) VALUES(?,?,?,?,'QUEUED')",
                        expected.stream().filter(Handin::submitted)
                                .map(h -> new Object[]{id,h.workId(),h.studentId(),h.revision()}).toList());
            });
        } catch (DuplicateKeyException ex) {
            throw new DuplicateEvaluationException(duplicateMessage(expected));
        }
        log.info("ai_job action=queued job_id={} actor_id={} students={}",id,actor.getId(),expected.size());
        return Map.of("id",id,"status","QUEUED","studentCount",expected.size());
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
                SELECT s.job_id,s.student_id,s.state,s.revision,s.marks,s.message,j.owner_id=? AS mine,v.decision,v.note
                FROM lab_evaluation_students s JOIN lab_evaluation_jobs j ON j.id=s.job_id
                LEFT JOIN lab_evaluation_reviews v ON v.job_id=s.job_id AND v.work_id=s.work_id AND v.student_id=s.student_id
                WHERE s.work_id=? AND (j.owner_id=? OR s.active=1)
                  -- After a deletion the numbering starts again; an evaluation never describes a file handed in later.
                  AND (s.active=1 OR NOT EXISTS (SELECT 1 FROM academic_handins h WHERE h.work_id=s.work_id
                       AND h.student_id=s.student_id AND h.revision=s.revision AND h.submitted_ms>j.created_ms))
                ORDER BY j.created_ms, s.student_id
                """, rs -> {
            String student=rs.getString("student_id"),state=rs.getString("state");
            if ("FAILED".equals(state) && statuses.containsKey(student)
                    && "EVALUATED".equals(statuses.get(student).get("status"))) return;
            var entry=new LinkedHashMap<String,Object>();
            entry.put("status",state);
            if (rs.getBoolean("mine")) entry.put("jobId",rs.getString("job_id"));
            if ("FAILED".equals(state)) entry.put("message",rs.getString("message"));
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
                       c.lab_name AS courseName, s.branch, s.year_level AS yearLevel,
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
        }

        var response = new LinkedHashMap<String, Object>();
        response.put("workId", workId);
        response.put("weekMeta", weekMeta);
        response.put("statuses", statuses);
        return response;
    }

    public Map<String,Object> retryFailed(User actor, String jobId) {
        admin(actor);
        var row = db.query("SELECT state, request_json, result_json FROM lab_evaluation_jobs WHERE id=? AND owner_id=?",
                (rs, n) -> Map.of(
                        "state", rs.getString(1),
                        "request", rs.getString(2),
                        "result", rs.getString(3) == null ? "" : rs.getString(3)
                ), jobId, actor.getId()).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Job not found."));
        String state = row.get("state");
        require(!"QUEUED".equals(state) && !"RUNNING".equals(state), "Wait for this job to finish before retrying.");
        JobPayload payload = decode(row.get("request"), JobPayload.class);
        List<StudentSelection> retryTargets;
        if (row.get("result").isEmpty()) {
            retryTargets = payload.handins().stream()
                    .filter(Handin::submitted)
                    .map(h -> new StudentSelection(h.workId(), h.studentId()))
                    .toList();
        } else {
            ResultBatch batch = decode(row.get("result"), ResultBatch.class);
            retryTargets = batch.results().stream()
                    .filter(r -> "FAILED".equals(r.status()) && r.handinId() != null)
                    .map(r -> new StudentSelection(r.workId(), r.studentId()))
                    .toList();
        }
        require(!retryTargets.isEmpty(), "No failed student evaluations to retry in this job.");
        Set<Long> retryWorkIds = retryTargets.stream().map(StudentSelection::workId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<Assignment> retryAssignments = payload.request().assignments().stream()
                .filter(a -> retryWorkIds.contains(a.workId()))
                .toList();
        var retryReq = new Request(payload.request().filters(), new ArrayList<>(retryWorkIds), null, retryAssignments, retryTargets);
        return enqueue(actor, retryReq);
    }

    private Map<String,Object> summary(Map<String,Object> r,Map<Long,Map<String,Object>> workLookup) {
        Long[] workIds=decode((String) r.get("work_ids"),Long[].class);
        String state=(String) r.get("state");
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("id",r.get("id"));
        data.put("createdAt",Instant.ofEpochMilli(((Number) r.get("created_ms")).longValue()).toString());
        data.put("status",state);
        data.put("workIds",workIds);
        data.put("workMeta",Arrays.stream(workIds).filter(workLookup::containsKey).map(workLookup::get).toList());
        data.put("totalStudents",r.get("students"));
        data.put("reportCount",r.get("reports"));
        data.put("skipped",r.get("skipped"));
        data.put("canRetry",!"QUEUED".equals(state) && !"RUNNING".equals(state) && ((Number) r.get("has_failed")).intValue()==1);
        data.put("message",r.get("message"));
        data.put("notification",r.get("notification"));
        return data;
    }

    private Map<Long,Map<String,Object>> loadWorkLookup(Set<Long> workIds) {
        if (workIds.isEmpty()) return Map.of();
        String placeholders = workIds.stream().map(id -> "?").collect(Collectors.joining(","));
        var rows = db.queryForList("""
                SELECT w.id AS workId, w.week_number AS weekNumber, w.title AS weekTitle,
                       c.lab_name AS courseName, s.section_name AS sectionName,
                       s.branch, s.year_level AS yearLevel
                FROM academic_work w
                JOIN academic_labs l ON l.id = w.lab_id
                JOIN academic_lab_courses c ON c.id = l.course_id
                JOIN academic_sections s ON s.id = l.section_id
                WHERE w.id IN (""" + placeholders + ")", workIds.toArray());
        Map<Long,Map<String,Object>> map = new HashMap<>();
        for (var r : rows) {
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
        data.put("results",result==null ? List.of() : decode(result,ResultBatch.class).results());
        return data;
    }

    @Transactional
    public Claim claim() {
        long now=System.currentTimeMillis();
        db.update("""
                UPDATE lab_evaluation_jobs SET state='FAILED',notification='NOT_SENT',message='Worker timed out. Run again.'
                WHERE state='RUNNING' AND lease_until<? AND attempts>=3
                """, now);
        db.update("""
                UPDATE lab_evaluation_students s JOIN lab_evaluation_jobs j ON j.id=s.job_id
                SET s.state='FAILED',s.message=j.message WHERE s.active=1 AND j.state='FAILED'
                """);
        var candidates=db.query("""
                SELECT id, request_json FROM lab_evaluation_jobs
                WHERE state='QUEUED' OR (state='RUNNING' AND lease_until<? AND attempts<3)
                ORDER BY created_ms LIMIT 1 FOR UPDATE SKIP LOCKED
                """,(rs,n)->new Claim(rs.getString(1),UUID.randomUUID().toString(),
                        decode(rs.getString(2),JobPayload.class).request().assignments()),now);
        if(candidates.isEmpty()) return null;
        Claim item=candidates.getFirst();
        db.update("""
                UPDATE lab_evaluation_jobs SET state='RUNNING',lease_id=?,lease_until=?,attempts=attempts+1,
                message='Processing on the evaluation workstation.' WHERE id=?
                """,item.lease(),now+LEASE_MS,item.id());
        db.update("UPDATE lab_evaluation_students SET state='RUNNING' WHERE job_id=?",item.id());
        return item;
    }

    private Running active(String id,String lease) {
        return db.query("""
                SELECT owner_id,request_json FROM lab_evaluation_jobs
                WHERE id=? AND lease_id=? AND state='RUNNING' AND lease_until>?
                """,(rs,n)->new Running(rs.getLong(1),decode(rs.getString(2),JobPayload.class)),
                id,lease,System.currentTimeMillis()).stream().findFirst().orElseThrow(LeaseExpired::new);
    }

    public record Progress(String stage, int current, int total) {
        String description() {
            if (stage == null || current < 0 || total < 0 || current > 10000 || total > 10000) return null;
            return switch (stage) {
                case "transcription" -> "Reading page " + current;
                case "question", "verification" -> current > 0 && current <= total
                        ? ("question".equals(stage) ? "Reviewing" : "Verifying") + " question " + current + " of " + total
                        : null;
                case "scoring" -> "Checking marks";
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
        tx.executeWithoutResult(status -> failJob(id,lease,message));
    }

    private void failJob(String id,String lease,String message) {
        int updated=db.update("""
                UPDATE lab_evaluation_jobs SET state='FAILED',message=?,notification='NOT_SENT',lease_id=NULL
                WHERE id=? AND lease_id=? AND state='RUNNING' AND lease_until>?
                """,message,id,lease,System.currentTimeMillis());
        if(updated!=1) throw new LeaseExpired();
        db.update("UPDATE lab_evaluation_students SET state='FAILED',message=? WHERE job_id=?",message,id);
        log.warn("ai_job action=failed job_id={}",id);
    }

    private int validate(JobPayload payload,ResultBatch batch) {
        require(batch!=null && batch.results()!=null && batch.results().size()==payload.handins().size(),
                "The worker must account for every assignment and student.");
        var settings=payload.request().assignments().stream().collect(Collectors.toMap(Assignment::workId, Function.identity()));
        var byStudent=payload.handins().stream().collect(Collectors.toMap(h->h.workId()+"/"+h.studentId(), Function.identity()));
        int drafts=0;
        for (var row:batch.results()) {
            var expected=byStudent.remove(row.workId()+"/"+row.studentId());
            require(expected!=null && Objects.equals(row.handinId(),expected.handinId())
                    && Objects.equals(row.revision(),expected.revision()),"Mismatched submission identity.");
            if (!"DRAFT".equals(row.status())) {
                require(("SKIPPED".equals(row.status()) || "FAILED".equals(row.status())) && row.evaluation()==null,
                        "Unexpected result status.");
                continue;
            }
            var data=mapper.valueToTree(row.evaluation());
            var config=settings.get(row.workId());
            require(expected.submitted() && "provisional".equals(data.path("status").asText())
                    && row.studentId().equals(data.path("student").path("id").asText())
                    && config.profile().equals(data.path("inputs_summary").path("lab_profile").asText())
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

    public void complete(String id,String lease,ResultBatch batch) {
        var job=active(id,lease);
        int count=validate(job.payload(),batch);
        int skipped=batch.results().size()-count;
        long failed=batch.results().stream().filter(r -> "FAILED".equals(r.status())).count();
        String state;
        String message;
        if (count > 0) {
            state = skipped > 0 ? "PARTIAL" : "COMPLETED";
            message = "Private drafts ready for admin review.";
        } else if (failed == 0 && skipped > 0) {
            // Every submission was cleanly held by moderation/preflight; no technical failure occurred.
            state = "NEEDS_REVIEW";
            message = "Completed — all submissions require manual review.";
        } else {
            state = "FAILED";
            message = "No reports generated. Review the job details.";
        }
        // Only the winning lease may trigger a single notification, after saving the reports.
        tx.executeWithoutResult(status -> {
        int updated=db.update("""
                UPDATE lab_evaluation_jobs SET state=?,reports=?,skipped=?,result_json=?,message=?,lease_id=NULL,notification=?
                WHERE id=? AND lease_id=? AND state='RUNNING' AND lease_until>?
                """,state,count,skipped,encode(batch),message,count>0?"PENDING":"NOT_SENT",id,lease,System.currentTimeMillis());
        if(updated!=1) throw new LeaseExpired();
        db.update("DELETE FROM lab_evaluation_students WHERE job_id=?",id);
        db.batchUpdate("INSERT INTO lab_evaluation_students(job_id,work_id,student_id,revision,state,marks,message) VALUES(?,?,?,?,?,?,?)",
                batch.results().stream().filter(row -> !"SKIPPED".equals(row.status())).map(row -> new Object[]{id,row.workId(),row.studentId(),
                        row.revision(),"DRAFT".equals(row.status()) ? "EVALUATED" : "FAILED",totals(row),shorten(row.message())}).toList());
        });
        log.info("ai_job action=finished job_id={} state={} reports={} skipped={}",id,state,count,skipped);
        if(count>0) db.update("UPDATE lab_evaluation_jobs SET notification=? WHERE id=?",notifyOwner(job.owner(),count),id);
    }

    private String totals(Result row) {
        if (row.evaluation()==null) return null;
        List<Object> totals=new ArrayList<>();
        for (var exp:mapper.valueToTree(row.evaluation()).path("faculty_view").path("experiments")) {
            var total=exp.path("marks").path("total");
            totals.add(total.isNumber() ? total.numberValue() : null);
        }
        return encode(totals);
    }

    private static String shorten(String text) {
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
