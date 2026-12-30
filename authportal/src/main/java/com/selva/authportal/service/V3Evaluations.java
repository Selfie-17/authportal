package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.User;
import com.selva.authportal.repository.UserRepository;
import com.selva.authportal.service.LabEvaluationService.*;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * The two queues of evaluator V3. Gemini reads the records here, several at once. The workstation evaluates one student at a
 * time, as soon as that student's record is read. Every student has an own state, so one that fails never holds up the others,
 * and only the stage that failed is repeated. The workstation never gets the record PDF.
 */
@Slf4j
@Service
public class V3Evaluations {
    static final String V3=LabEvaluationService.V3;
    private static final int ATTEMPTS=3;
    private static final long LEASE_MS=600_000L,LONGEST_WAIT_MS=1_800_000L;
    /** A student whose reading failed, or whose evaluation ended either way, is finished. */
    private static final String FINISHED="(ocr_state='FAILED' OR eval_state IN ('COMPLETED','FAILED'))";

    private final JdbcTemplate db;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final LabEvaluationService jobs;
    private final AiExportService exports;
    private final UserRepository users;
    private final RecordReader reader;
    private final GeminiReader gemini;
    private final V3Tasks tasks;
    private final ExecutorService readers;
    private final Semaphore free;

    public V3Evaluations(JdbcTemplate db,ObjectMapper mapper,TransactionTemplate tx,LabEvaluationService jobs,AiExportService exports,
                         UserRepository users,RecordReader reader,GeminiReader gemini,V3Tasks tasks) {
        this.db=db;
        this.mapper=mapper;
        this.tx=tx;
        this.jobs=jobs;
        this.exports=exports;
        this.users=users;
        this.reader=reader;
        this.gemini=gemini;
        this.tasks=tasks;
        this.readers=Executors.newFixedThreadPool(gemini.concurrency,Thread.ofPlatform().name("v3-record-",0).daemon().factory());
        this.free=new Semaphore(gemini.concurrency);
    }

    public record Selection(List<StudentSelection> students,String stage) {}
    private record Task(String id,String jobId,long workId,String studentId,long handinId,String lease,int attempts,String extraction,String note) {}

    // ---- first queue: reading ----

    /** Only this program reads records, so after a start nothing is being read. Interrupted students go on from their last saved page. */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void resume() {
        deleteLeftovers();
        reader.release();
        int left=db.update("UPDATE lab_evaluation_tasks SET ocr_state='QUEUED',ocr_attempts=GREATEST(0,ocr_attempts-1),lease_id=NULL,lease_until=0,next_ms=0 WHERE ocr_state='PROCESSING'");
        if (left>0) log.info("ai_v3 action=resumed_after_restart students={}",left);
    }

    @Scheduled(initialDelayString="${app.v3.poll-ms:3000}",fixedDelayString="${app.v3.poll-ms:3000}")
    public void poll() {
        if (gemini.unavailable()!=null) return;
        while (free.tryAcquire()) {
            Task task=null;
            try {
                task=claimReading();
                if (task==null) return;
                Task mine=task;
                readers.execute(() -> { try { read(mine); } finally { free.release(); } });
            } finally {
                if (task==null) free.release();
            }
        }
    }

    @PreDestroy
    void stop() { readers.shutdownNow(); }

    /**
     * Every change of a student first locks its job. So the numbers in refresh() are never old, and the last student ends the job
     * also when two finish at the same moment. For the same reason nothing is read before the lock.
     */
    private void lock(String jobId) { db.queryForList("SELECT id FROM lab_evaluation_jobs WHERE id=? FOR UPDATE",jobId); }

    /** The first student that fits, locked. Null when there is none or somebody else was faster: the next round asks again. */
    private Task next(String condition,String order,java.util.function.BiConsumer<Task,Long> taken) {
        long now=System.currentTimeMillis();
        var ids=db.queryForList("SELECT id,job_id FROM lab_evaluation_tasks WHERE "+condition+" ORDER BY "+order+" LIMIT 1",now,now);
        if (ids.isEmpty()) return null;
        return tx.execute(status -> {
            lock((String) ids.getFirst().get("job_id"));
            var t=db.query("SELECT * FROM lab_evaluation_tasks WHERE id=? AND ("+condition+") FOR UPDATE",V3Evaluations::task,ids.getFirst().get("id"),now,now)
                    .stream().findFirst().orElse(null);
            if (t!=null) taken.accept(t,now);
            return t;
        });
    }

    private Task claimReading() {
        var found=next("(ocr_state IN ('QUEUED','RETRYING') AND next_ms<=?) OR (ocr_state='PROCESSING' AND lease_until<?)","job_ms,job_id,student_id",(t,now) -> {
            db.update("""
                    UPDATE lab_evaluation_tasks SET ocr_state='PROCESSING',ocr_attempts=ocr_attempts+1,lease_id=?,lease_until=?,
                        ocr_started_ms=COALESCE(ocr_started_ms,?),stage='Gemini reads the record',message='' WHERE id=?
                    """,t.lease(),now+RecordReader.LEASE_MS,now,t.id());
            started(t,now);
        });
        return found==null ? null : new Task(found.id(),found.jobId(),found.workId(),found.studentId(),found.handinId(),found.lease(),found.attempts()+1,found.extraction(),found.note());
    }

    private static Task task(java.sql.ResultSet rs,int n) throws java.sql.SQLException {
        return new Task(rs.getString("id"),rs.getString("job_id"),rs.getLong("work_id"),rs.getString("student_id"),rs.getLong("handin_id"),
                UUID.randomUUID().toString(),rs.getInt("ocr_attempts"),rs.getString("extraction_id"),rs.getString("note"));
    }

    private void started(Task t,long now) {
        db.update("UPDATE lab_evaluation_students SET state='RUNNING' WHERE job_id=? AND work_id=? AND student_id=? AND state='QUEUED'",t.jobId(),t.workId(),t.studentId());
        db.update("UPDATE lab_evaluation_jobs SET started_ms=COALESCE(started_ms,?),attempts=GREATEST(attempts,1) WHERE id=?",now,t.jobId());
        refresh(t.jobId());
    }

    private boolean holds(Task t) {
        return db.update("UPDATE lab_evaluation_tasks SET lease_until=? WHERE id=? AND lease_id=? AND ocr_state='PROCESSING'",
                System.currentTimeMillis()+RecordReader.LEASE_MS,t.id(),t.lease())==1;
    }

    private void read(Task t) {
        long start=System.nanoTime();
        long[] prepared={0};
        Path folder=null;
        String extraction=null,note=null,state="COMPLETED",message="",status=null;
        boolean reused=false;
        long next=0;
        try {
            folder=Files.createTempDirectory(FOLDER+ProcessHandle.current().pid()+"-");
            var pdfs=db.query("""
                    SELECT f.storage_key,f.filename FROM academic_handin_files f JOIN academic_handins h ON h.id=f.handin_id
                    WHERE h.id=? AND h.work_id=? AND h.student_id=? AND LOWER(f.filename) LIKE '%.pdf' ORDER BY f.id
                    """,(rs,n) -> new RecordReader.Pdf(rs.getString(1),rs.getString(2)),t.handinId(),t.workId(),t.studentId());
            var chosen=reader.choose(pdfs,folder);
            note=chosen.note();
            var read=reader.read(chosen.file(),folder,t.id(),() -> holds(t),ms -> prepared[0]=ms);
            extraction=read.id();
            reused=read.reused();
        } catch (RecordReader.Unusable ex) {
            state="FAILED";
            message=ex.getMessage();
            status="NEEDS_REVIEW";
        } catch (RecordReader.Unfinished ex) {
            boolean waiting=ex instanceof RecordReader.Busy;
            if (ex.again && (waiting || t.attempts()<ATTEMPTS)) {
                state="RETRYING";
                next=System.currentTimeMillis()+Math.max(ex.waitMs==0 ? 0 : Math.min(ex.waitMs,LONGEST_WAIT_MS),waiting ? 0 : gemini.backoffMs*(15L<<t.attempts()));
                message=ex.getMessage()+" Trying again by itself.";
            } else {
                state="FAILED";
                message=ex.getMessage();
                status="FAILED";
            }
            if (waiting) db.update("UPDATE lab_evaluation_tasks SET ocr_attempts=GREATEST(0,ocr_attempts-1) WHERE id=? AND lease_id=?",t.id(),t.lease());
        } catch (IOException | RuntimeException ex) {
            if (Thread.currentThread().isInterrupted()) return; // the portal stops; resume() continues
            log.error("ai_v3 action=read result=error task_id={} error_type={}",t.id(),ex.getClass().getSimpleName());
            state=t.attempts()<ATTEMPTS ? "RETRYING" : "FAILED";
            next=System.currentTimeMillis()+60_000;
            message="The record could not be read because of a fault in the portal.";
            status="RETRYING".equals(state) ? null : "FAILED";
        } finally {
            delete(folder);
        }
        if (Thread.currentThread().isInterrupted()) return;
        try {
            finishReading(t,state,message,status,extraction,note,reused,next,(System.nanoTime()-start)/1_000_000,prepared[0]);
        } catch (RuntimeException ex) {
            // The claim runs out by itself, and the saved pages are used then.
            log.error("ai_v3 action=save_reading result=error task_id={} error_type={}",t.id(),ex.getClass().getSimpleName());
        }
    }

    private void finishReading(Task t,String state,String message,String status,String extraction,String note,boolean reused,long next,long worked,long prepared) {
        boolean done="COMPLETED".equals(state);
        long now=System.currentTimeMillis();
        tx.executeWithoutResult(s -> {
            lock(t.jobId());
            int updated=db.update("""
                    UPDATE lab_evaluation_tasks SET ocr_state=?,extraction_id=COALESCE(?,extraction_id),note=?,ocr_reused=?,next_ms=?,message=?,stage=?,
                        ocr_finished_ms=?,ocr_work_ms=ocr_work_ms+?,pdf_work_ms=pdf_work_ms+?,eval_state=?,eval_queued_ms=?,lease_id=NULL,lease_until=0
                    WHERE id=? AND lease_id=? AND ocr_state='PROCESSING'
                    """,state,extraction,note,reused && prepared==0,next,LabEvaluationService.shorten(message),done ? "Waiting for the evaluation workstation" : "",
                    "RETRYING".equals(state) ? null : now,worked,prepared,done ? "QUEUED" : "WAITING_FOR_OCR",done ? now : null,t.id(),t.lease());
            if (updated!=1) return;
            if (status!=null) store(t,result(t,status,message));
            refresh(t.jobId());
        });
        log.info("ai_v3 action=read task_id={} state={} reused={} seconds={}",t.id(),state,reused,worked/1000);
    }

    private static final String FOLDER="rgukt-v3-";

    /** Pages of students must not stay behind when the portal was stopped in the middle of a record. */
    private static void deleteLeftovers() {
        try (var folders=Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")),FOLDER+"*")) {
            for (Path folder:folders) {
                String pid=folder.getFileName().toString().substring(FOLDER.length()).split("-")[0];
                if (pid.matches("\\d{1,9}") && ProcessHandle.of(Long.parseLong(pid)).isEmpty()) delete(folder);
            }
        } catch (IOException ex) {
            log.warn("ai_v3 action=delete_leftovers result=failed error_type={}",ex.getClass().getSimpleName());
        }
    }

    private static void delete(Path folder) {
        if (folder==null) return;
        try (var files=Files.walk(folder)) {
            for (Path file:files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        } catch (IOException ex) {
            log.warn("ai_v3 action=delete_pages result=failed error_type={}",ex.getClass().getSimpleName());
        }
    }

    // ---- second queue: evaluation ----

    /** The next work for the workstation, whichever evaluator it is for. The older request goes first. */
    public Claim claim() {
        expire();
        Long other=jobs.oldestWaiting(),mine=db.queryForObject("SELECT MIN(job_ms) FROM lab_evaluation_tasks WHERE "+READY,Long.class,System.currentTimeMillis(),System.currentTimeMillis());
        if (mine!=null && (other==null || mine<=other)) {
            var claim=claimEvaluation();
            if (claim!=null) return claim;
        }
        return jobs.claim();
    }

    /** Both numbers are the present time, as in next(). */
    private static final String READY="ocr_state='COMPLETED' AND eval_state IN ('QUEUED','RETRYING') AND next_ms<=? AND job_ms<=?";

    private Claim claimEvaluation() {
        var t=next(READY,"job_ms,job_id,eval_queued_ms",(found,now) -> {
            db.update("""
                    UPDATE lab_evaluation_tasks SET eval_state='PROCESSING',eval_attempts=eval_attempts+1,lease_id=?,lease_until=?,
                        eval_started_ms=?,stage='Evaluation starts',message='' WHERE id=?
                    """,found.lease(),now+LEASE_MS,now,found.id());
            started(found,now);
        });
        return t==null ? null : new Claim(t.id(),t.lease(),payload(t).settings(),true,V3,extraction(t));
    }

    /** What Gemini read. This is everything that the workstation gets of the record. */
    private Map<String,Object> extraction(Task t) {
        var data=new LinkedHashMap<String,Object>();
        data.put("model",db.queryForObject("SELECT model FROM lab_document_extractions WHERE id=?",String.class,t.extraction()));
        data.put("pages",db.query("SELECT page,state,text,unclear_json FROM lab_extraction_pages WHERE extraction_id=? ORDER BY page",(rs,n) -> {
            var page=new LinkedHashMap<String,Object>();
            String text=Objects.requireNonNullElse(rs.getString(3),"");
            page.put("page",rs.getInt(1));
            page.put("status",rs.getString(2).toLowerCase(Locale.ROOT));
            page.put("text",text);
            page.put("unclear",text.contains("[?]") || rs.getString(4)!=null && !"[]".equals(rs.getString(4)));
            return page;
        },t.extraction()));
        if (t.note()!=null) data.put("note",t.note());
        return data;
    }

    private JobPayload payload(Task t) {
        return tasks.read(db.queryForObject("SELECT request_json FROM lab_evaluation_jobs WHERE id=?",String.class,t.jobId()),JobPayload.class).only(t.workId(),t.studentId());
    }

    /** Tells whether this ID belongs to a V3 student. All other IDs are jobs of V1 or V2. */
    private boolean mine(String id) {
        return db.queryForObject("SELECT COUNT(*) FROM lab_evaluation_tasks WHERE id=?",Integer.class,id)==1;
    }

    private Task active(String id,String lease) {
        return db.query("SELECT * FROM lab_evaluation_tasks WHERE id=? AND lease_id=? AND eval_state='PROCESSING' AND lease_until>?",
                (rs,n) -> new Task(rs.getString("id"),rs.getString("job_id"),rs.getLong("work_id"),rs.getString("student_id"),rs.getLong("handin_id"),
                        lease,rs.getInt("eval_attempts"),rs.getString("extraction_id"),rs.getString("note")),
                id,lease,System.currentTimeMillis()).stream().findFirst().orElseThrow(LeaseExpired::new);
    }

    public void heartbeat(String id,String lease,Progress progress) {
        if (!mine(id)) { jobs.heartbeat(id,lease,progress); return; }
        long now=System.currentTimeMillis();
        if (db.update("UPDATE lab_evaluation_tasks SET lease_until=?,stage=COALESCE(?,stage) WHERE id=? AND lease_id=? AND eval_state='PROCESSING' AND lease_until>?",
                now+LEASE_MS,progress==null ? null : progress.description(),id,lease,now)!=1) throw new LeaseExpired();
    }

    /** The manual and the code files of one student, unchanged. The record PDF is left out, so nothing on the workstation can read it. */
    public StreamingResponseBody download(String id,String lease) {
        if (!mine(id)) return jobs.download(id,lease);
        var t=active(id,lease);
        try {
            var payload=payload(t);
            User owner=users.findById(db.queryForObject("SELECT owner_id FROM lab_evaluation_jobs WHERE id=?",Long.class,t.jobId())).orElseThrow(LeaseExpired::new);
            LabEvaluationService.admin(owner);
            var snap=LabEvaluationService.filterSnapshotStudents(jobs.snapshot(owner,payload.request()),payload.request().selectedStudents());
            if (!LabEvaluationService.handins(snap).equals(payload.handins())) throw new IllegalStateException("The hand-in changed");
            var safe=withoutRecord(snap);
            return stream -> exports.streamZip(safe,stream);
        } catch (RuntimeException ex) {
            close(t,"FAILED","The submission changed or is not available. Preview the assignments again.",null);
            throw new LeaseExpired();
        }
    }

    static AiExportService.ExportSnapshot withoutRecord(AiExportService.ExportSnapshot snap) {
        var students=new LinkedHashMap<Long,List<AiExportService.StudentExportItem>>();
        snap.studentsByWork().forEach((work,rows) -> students.put(work,rows.stream().map(s -> new AiExportService.StudentExportItem(
                s.studentId(),s.handinId(),s.revision(),s.submittedMs(),s.late(),s.submissionStatus(),s.missingRequiredPdf(),s.missingRequiredCode(),
                s.codeFiles(),List.of(),s.warnings())).toList()));
        return new AiExportService.ExportSnapshot(snap.exportId(),snap.exportedAt(),snap.snapshotHash(),snap.filters(),snap.works(),snap.materialsByWork(),students);
    }

    public void fail(String id,String lease,Map<String,Object> timing) {
        if (!mine(id)) {
            jobs.fail(id,lease,"Worker could not process this job. Check the workstation and retry.",timing);
            return;
        }
        again(active(id,lease),"The evaluation stopped on the workstation.",timing);
    }

    /** The record stays read. Only the evaluation is tried again, a few times by itself and then when somebody asks for it. */
    private void again(Task t,String message,Map<String,Object> timing) {
        if (t.attempts()>=ATTEMPTS) {
            close(t,"FAILED",message+" The text of the record is kept. Use Retry evaluation.",timing);
            return;
        }
        tx.executeWithoutResult(s -> {
            lock(t.jobId());
            if (db.update("""
                    UPDATE lab_evaluation_tasks SET eval_state='RETRYING',next_ms=?,message=?,stage='',lease_id=NULL,lease_until=0,timing_json=?
                    WHERE id=? AND lease_id=? AND eval_state='PROCESSING'
                    """,System.currentTimeMillis()+gemini.backoffMs*(15L<<t.attempts()),LabEvaluationService.shorten(message+" Trying again by itself."),
                    timing(t,timing),t.id(),t.lease())!=1) throw new LeaseExpired();
            refresh(t.jobId());
        });
    }

    /** A workstation that went silent. Its lease is over, so the next claim may take the student again. */
    private void expire() {
        for (var t:db.query("SELECT * FROM lab_evaluation_tasks WHERE eval_state='PROCESSING' AND lease_until<?",
                (rs,n) -> new Task(rs.getString("id"),rs.getString("job_id"),rs.getLong("work_id"),rs.getString("student_id"),rs.getLong("handin_id"),
                        rs.getString("lease_id"),rs.getInt("eval_attempts"),rs.getString("extraction_id"),rs.getString("note")),System.currentTimeMillis())) {
            try { again(t,"The workstation did not answer any more.",null); }
            catch (LeaseExpired ex) { log.info("ai_v3 action=expire result=already_done task_id={}",t.id()); }
        }
    }

    public void complete(String id,String lease,ResultBatch batch) {
        if (!mine(id)) { jobs.complete(id,lease,batch); return; }
        var t=active(id,lease);
        var payload=payload(t);
        try {
            jobs.validate(payload,batch,V3);
        } catch (RuntimeException ex) {
            again(t,"The result of the evaluation was not usable.",batch==null ? null : batch.timing());
            throw ex;
        }
        var row=batch.results().getFirst();
        if ("FAILED".equals(row.status())) again(t,row.message()==null ? "The evaluation failed." : row.message(),batch.timing());
        else close(t,row,batch.timing(),batch.evaluatorVersion());
    }

    private static Result result(Task t,String status,String message) {
        return new Result(t.workId(),t.studentId(),t.handinId(),null,status,message,null);
    }

    private void close(Task t,String status,String message,Map<String,Object> timing) {
        close(t,result(t,status,message),timing,null);
    }

    private void close(Task t,Result row,Map<String,Object> timing,String version) {
        long now=System.currentTimeMillis();
        boolean failed="FAILED".equals(row.status());
        String times=timing(t,timing);
        tx.executeWithoutResult(s -> {
            lock(t.jobId());
            if (db.update("""
                    UPDATE lab_evaluation_tasks SET eval_state=?,eval_finished_ms=?,report_saved_ms=?,message=?,stage='',lease_id=NULL,lease_until=0,timing_json=?
                    WHERE id=? AND lease_id=? AND eval_state='PROCESSING'
                    """,failed ? "FAILED" : "COMPLETED",now,"DRAFT".equals(row.status()) ? now : null,LabEvaluationService.shorten(row.message()),times,t.id(),t.lease())!=1)
                throw new LeaseExpired();
            if (version!=null) db.update("UPDATE lab_evaluation_jobs SET evaluator_version=? WHERE id=?",version,t.jobId());
            store(t,row);
            refresh(t.jobId());
        });
        log.info("ai_v3 action=evaluated task_id={} status={}",t.id(),row.status());
    }

    /** The events of this student and those of the whole run, which is about this student only. */
    private String timing(Task t,Map<String,Object> sent) {
        String clean=jobs.timing(payload(t),sent,t.id());
        if (clean==null) return null;
        var timing=tasks.read(clean,JsonNode.class);
        var events=mapper.createArrayNode();
        timing.path("steps").forEach(events::add);
        timing.path("students").path(0).path("events").forEach(events::add);
        return tasks.write(events);
    }

    // ---- the whole job ----

    /** Saves the result of one student at once: for the page, for the teacher and for the export. */
    private void store(Task t,Result found) {
        Integer revision=db.queryForObject("SELECT revision FROM lab_evaluation_tasks WHERE id=?",Integer.class,t.id());
        var row=new Result(found.workId(),found.studentId(),found.handinId(),revision,found.status(),found.message(),found.evaluation(),
                found.transcript(),found.reportHtml(),found.studentHtml());
        db.update("UPDATE lab_evaluation_tasks SET result_json=? WHERE id=?",tasks.write(row.withoutArtifacts()),t.id());
        db.update("UPDATE lab_evaluation_students SET state=?,marks=?,message=? WHERE job_id=? AND work_id=? AND student_id=?",
                "DRAFT".equals(row.status()) ? "EVALUATED" : row.status(),jobs.totals(row),LabEvaluationService.shorten(row.message()),t.jobId(),t.workId(),t.studentId());
        db.update("DELETE FROM lab_evaluation_artifacts WHERE job_id=? AND work_id=? AND student_id=?",t.jobId(),t.workId(),t.studentId());
        jobs.saveArtifacts(t.jobId(),row);
    }

    /** Sets the state of the job from its students. The last one ends it. Call it inside the transaction that changed a student. */
    private void refresh(String jobId) {
        var job=db.queryForMap("SELECT state,request_json FROM lab_evaluation_jobs WHERE id=? FOR UPDATE",jobId);
        var n=db.queryForMap("SELECT COUNT(*) AS all_students,SUM("+FINISHED+") AS finished,SUM(ocr_state='COMPLETED') AS was_read,"
                +"SUM(eval_state='PROCESSING') AS working FROM lab_evaluation_tasks WHERE job_id=?",jobId);
        long all=number(n,"all_students"),finished=number(n,"finished");
        if (finished<all) {
            db.update("UPDATE lab_evaluation_jobs SET state='RUNNING',finished_ms=NULL,reports=(SELECT COUNT(*) FROM lab_evaluation_students s WHERE s.job_id=? AND s.state='EVALUATED'),message=? WHERE id=?",
                    jobId,"Read by Gemini: "+number(n,"was_read")+" of "+all+" · finished: "+finished+" of "+all
                            +(number(n,"working")>0 ? " · one is being evaluated" : ""),jobId);
            return;
        }
        var rows=new ArrayList<>(tasks.results(jobId));
        rows.addAll(LabEvaluationService.skipped(tasks.read((String) job.get("request_json"),JobPayload.class)));
        int reports=count(rows,"DRAFT"),failed=count(rows,"FAILED"),skipped=rows.size()-reports-failed;
        var end=LabEvaluationService.Ending.of(reports,skipped,failed);
        db.update("UPDATE lab_evaluation_jobs SET state=?,reports=?,skipped=?,result_json=?,message=?,notification='NOT_SENT',finished_ms=?,timing_json=? WHERE id=?",
                end.state(),reports,skipped,tasks.write(new ResultBatch(rows)),end.message(),System.currentTimeMillis(),tasks.write(tasks.timing(jobId)),jobId);
        log.info("ai_job action=finished job_id={} evaluator=V3 state={} reports={} skipped={} failed={}",jobId,end.state(),reports,skipped,failed);
    }

    private static int count(List<Result> rows,String status) {
        return (int) rows.stream().filter(r -> status.equals(r.status())).count();
    }

    private static long number(Map<String,Object> row,String name) {
        return row.get(name)==null ? 0 : ((Number) row.get(name)).longValue();
    }

    // ---- for the pages of the administrator ----

    private Map<String,Object> owned(User actor,String jobId) {
        LabEvaluationService.admin(actor);
        return db.queryForList("SELECT id,state,evaluator FROM lab_evaluation_jobs WHERE id=? AND owner_id=?",jobId,actor.getId())
                .stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("Job not found."));
    }

    public boolean isV3(User actor,String jobId) { return V3.equals(owned(actor,jobId).get("evaluator")); }

    /**
     * Repeats what failed, in the same job: "OCR" reads the missing pages again, "EVALUATION" keeps the text and only evaluates again,
     * and without a stage each student gets what is needed. A finished report is never touched: that is what Force re-run is for.
     */
    public Map<String,Object> retry(User actor,String jobId,Selection chosen) {
        var job=owned(actor,jobId);
        String stage=chosen==null ? null : chosen.stage();
        check(V3.equals(job.get("evaluator")),"Only V3 can repeat one stage. Use Retry failed.");
        check(stage==null || Set.of("OCR","EVALUATION").contains(stage),"Choose OCR or EVALUATION.");
        check(gemini.unavailable()==null || "EVALUATION".equals(stage),gemini.unavailable());
        var only=chosen==null || chosen.students()==null ? null : new HashSet<>(chosen.students());
        long now=System.currentTimeMillis();
        try {
            Integer count=tx.execute(s -> {
                lock(jobId);
                int queued=0;
                for (var t:db.queryForList("SELECT t.*,s.state AS outcome FROM lab_evaluation_tasks t JOIN lab_evaluation_students s ON s.job_id=t.job_id AND s.work_id=t.work_id"
                        +" AND s.student_id=t.student_id WHERE t.job_id=? ORDER BY t.id FOR UPDATE",jobId)) {
                    if (only!=null && !only.contains(new StudentSelection(number(t,"work_id"),(String) t.get("student_id")))) continue;
                    boolean noText="FAILED".equals(t.get("ocr_state")),failed="FAILED".equals(t.get("eval_state"));
                    // Without a choice only technical failures are repeated. Held submissions need a person, or a click on that student.
                    boolean held="NEEDS_REVIEW".equals(t.get("outcome"));
                    if (!noText && !failed && !("COMPLETED".equals(t.get("eval_state")) && held) || held && only==null) continue;
                    boolean unread=noText || !"EVALUATION".equals(stage) && held && t.get("extraction_id")!=null && db.queryForObject(
                            "SELECT COUNT(*) FROM lab_extraction_pages WHERE extraction_id=? AND state='UNREAD'",Integer.class,t.get("extraction_id"))>0;
                    if ("OCR".equals(stage) && !unread || "EVALUATION".equals(stage) && noText) continue;
                    if (unread) {
                        if (t.get("extraction_id")!=null) reader.readAgain((String) t.get("extraction_id"));
                        // The time already spent is kept with the pages already read: the reading time is that of every try.
                        db.update("""
                                UPDATE lab_evaluation_tasks SET ocr_state='QUEUED',ocr_attempts=0,ocr_reused=FALSE,ocr_queued_ms=?,ocr_started_ms=NULL,ocr_finished_ms=NULL,
                                    eval_state='WAITING_FOR_OCR',eval_queued_ms=NULL,message='Waiting for Gemini.' WHERE id=?
                                """,now,t.get("id"));
                    } else {
                        db.update("UPDATE lab_evaluation_tasks SET eval_state='QUEUED',eval_queued_ms=?,message='Waiting for the evaluation workstation.' WHERE id=?",now,t.get("id"));
                    }
                    db.update("""
                            UPDATE lab_evaluation_tasks SET eval_attempts=0,eval_started_ms=NULL,eval_finished_ms=NULL,report_saved_ms=NULL,next_ms=0,stage='',
                                manual_retries=manual_retries+1,result_json=NULL,timing_json=NULL WHERE id=?
                            """,t.get("id"));
                    db.update("UPDATE lab_evaluation_students SET state='QUEUED',message='' WHERE job_id=? AND work_id=? AND student_id=?",jobId,t.get("work_id"),t.get("student_id"));
                    queued++;
                }
                check(queued>0,"Nothing in this selection has failed at this stage.");
                refresh(jobId);
                return queued;
            });
            log.info("ai_v3 action=retry job_id={} actor_id={} stage={} students={}",jobId,actor.getId(),stage,count);
            return Map.of("id",jobId,"studentCount",count,"evaluator",V3);
        } catch (DuplicateKeyException ex) {
            throw new DuplicateEvaluationException("Some of these evaluations are already queued or running. Refresh and try again.");
        }
    }

    private static void check(boolean ok,String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    /** Where every student is now, with measured times only. A time that is not known is null. */
    public Map<String,Object> progress(User actor,String jobId) {
        check(isV3(actor,jobId),"Only V3 shows its stages.");
        var ocr=new TreeMap<String,Integer>();
        var evaluation=new TreeMap<String,Integer>();
        long now=System.currentTimeMillis();
        Map<Object,Map<String,Object>> pages=new HashMap<>();
        db.query("""
                SELECT t.id,COUNT(p.page),SUM(p.state IN ('OK','EMPTY')),SUM(p.state='UNREAD'),SUM(p.state='FAILED') FROM lab_evaluation_tasks t
                JOIN lab_extraction_pages p ON p.extraction_id=t.extraction_id WHERE t.job_id=? GROUP BY t.id
                """,rs -> { pages.put(rs.getString(1),Map.of("all",rs.getInt(2),"read",rs.getInt(3),"unread",rs.getInt(4),"failed",rs.getInt(5))); },jobId);
        Map<Object,Map<String,Object>> calls=new HashMap<>();
        db.query("""
                SELECT c.task_id,COUNT(*),SUM(c.attempt>1),COALESCE(SUM(c.input_tokens),0),COALESCE(SUM(c.output_tokens),0) FROM lab_extraction_calls c
                JOIN lab_evaluation_tasks t ON t.id=c.task_id WHERE t.job_id=? GROUP BY c.task_id
                """,rs -> { calls.put(rs.getString(1),Map.of("requests",rs.getLong(2),"retries",rs.getLong(3),"inputTokens",rs.getLong(4),"outputTokens",rs.getLong(5))); },jobId);
        var students=new ArrayList<Map<String,Object>>();
        for (var t:db.queryForList("SELECT t.*,s.state AS outcome FROM lab_evaluation_tasks t JOIN lab_evaluation_students s ON s.job_id=t.job_id AND s.work_id=t.work_id"
                +" AND s.student_id=t.student_id WHERE t.job_id=? ORDER BY t.work_id,t.student_id",jobId)) {
            ocr.merge((String) t.get("ocr_state"),1,Integer::sum);
            evaluation.merge((String) t.get("eval_state"),1,Integer::sum);
            var times=EvaluationTimes.student(mapper.valueToTree(tasks.events(t)));
            var row=new LinkedHashMap<String,Object>();
            for (var name:Map.of("workId","work_id","studentId","student_id","ocrState","ocr_state","evaluationState","eval_state","outcome","outcome","stage","stage",
                    "message","message","manualRetries","manual_retries","ocrAttempts","ocr_attempts","evaluationAttempts","eval_attempts").entrySet()) row.put(name.getKey(),t.get(name.getValue()));
            for (var name:Map.of("ocrQueuedAt","ocr_queued_ms","ocrStartedAt","ocr_started_ms","ocrFinishedAt","ocr_finished_ms","evaluationQueuedAt","eval_queued_ms",
                    "evaluationStartedAt","eval_started_ms","evaluationFinishedAt","eval_finished_ms","reportSavedAt","report_saved_ms").entrySet()) {
                Long at=V3Tasks.ms(t,name.getValue());
                row.put(name.getKey(),at==null ? null : Instant.ofEpochMilli(at).toString());
            }
            Long queued=V3Tasks.ms(t,"ocr_queued_ms"),started=V3Tasks.ms(t,"ocr_started_ms"),read=V3Tasks.ms(t,"ocr_finished_ms"),waiting=V3Tasks.ms(t,"eval_queued_ms"),
                    working=V3Tasks.ms(t,"eval_started_ms"),end=V3Tasks.ms(t,"eval_finished_ms");
            row.put("ocrWaitSeconds",((started==null ? now : started)-queued)/1000);
            row.put("pdfSeconds",read==null ? null : V3Tasks.ms(t,"pdf_work_ms")/1000.0);
            row.put("ocrSeconds",read==null ? null : V3Tasks.ms(t,"ocr_work_ms")/1000.0);
            row.put("ocrReused",t.get("ocr_reused"));
            row.put("evaluationWaitSeconds",waiting==null ? null : ((working==null ? now : working)-waiting)/1000);
            row.put("evaluationSeconds",working==null || end==null ? null : (end-working)/1000);
            row.put("pages",pages.get(t.get("id")));
            row.put("gemini",calls.get(t.get("id")));
            row.put("modelStages",times.get("stages"));
            row.put("modelCalls",times.get("modelCalls"));
            row.put("modelRetries",times.get("retries"));
            row.put("reportSeconds",times.get("reportSeconds"));
            row.put("skippedStages",List.of("PaddleOCR","Qwen page reading"));
            students.add(row);
        }
        return mapper.convertValue(Map.of("id",jobId,"ocr",ocr,"evaluation",evaluation,"students",students),Map.class);
    }

    /** What Gemini read in one record, page by page. */
    public Map<String,Object> extraction(User actor,String jobId,long workId,String studentId) {
        owned(actor,jobId);
        var found=db.queryForList("""
                SELECT e.id,e.provider,e.model,e.state,e.page_count FROM lab_evaluation_tasks t JOIN lab_document_extractions e ON e.id=t.extraction_id
                WHERE t.job_id=? AND t.work_id=? AND t.student_id=?
                """,jobId,workId,studentId).stream().findFirst().orElseThrow(() -> new ResourceNotFoundException("This record has not been read yet."));
        var pages=db.query("SELECT page,state,blocks_json,unclear_json FROM lab_extraction_pages WHERE extraction_id=? ORDER BY page",(rs,n) -> {
            var page=new LinkedHashMap<String,Object>();
            page.put("page",rs.getInt(1));
            page.put("state",rs.getString(2));
            page.put("blocks",rs.getString(3)==null ? List.of() : tasks.read(rs.getString(3),List.class));
            page.put("unclear",rs.getString(4)==null ? List.of() : tasks.read(rs.getString(4),List.class));
            return page;
        },found.get("id"));
        return Map.of("provider",found.get("provider"),"model",found.get("model"),"state",found.get("state"),"pageCount",found.get("page_count"),"pages",pages);
    }

    /**
     * How long finished submissions really took with each version, and how often they failed. Numbers only, from every administrator's jobs.
     * Submissions whose page reading was used again are counted apart, because their time says nothing about reading.
     */
    public List<Map<String,Object>> comparison(User actor) {
        LabEvaluationService.admin(actor);
        class Sum { int all,failed,held,reports,reused,retries; final List<Double> total=new ArrayList<>(),ocr=new ArrayList<>(),evaluation=new ArrayList<>(); }
        var sums=new TreeMap<String,Sum>();
        for (var job:db.queryForList("SELECT id,evaluator,evaluator_version,timing_json FROM lab_evaluation_jobs WHERE state NOT IN ('QUEUED','RUNNING') ORDER BY created_ms DESC LIMIT 300")) {
            var sum=sums.computeIfAbsent(LabEvaluationService.evaluatorName(job.get("evaluator"),job.get("evaluator_version")),k -> new Sum());
            Map<String,String> states=new HashMap<>();
            db.query("SELECT work_id,student_id,state FROM lab_evaluation_students WHERE job_id=?",rs -> { states.put(rs.getLong(1)+"/"+rs.getString(2),rs.getString(3)); },job.get("id"));
            sum.all+=states.size();
            sum.failed+=Collections.frequency(states.values(),"FAILED");
            sum.held+=Collections.frequency(states.values(),"NEEDS_REVIEW");
            sum.reports+=Collections.frequency(states.values(),"EVALUATED");
            if (job.get("timing_json")==null) continue;
            for (JsonNode s:tasks.read((String) job.get("timing_json"),JsonNode.class).path("students")) {
                if (!"EVALUATED".equals(states.get(s.path("workId").asLong()+"/"+s.path("studentId").asText()))) continue;
                var times=EvaluationTimes.student(s.path("events"));
                sum.retries+=(int) times.get("retries")+(int) times.get("ocrRetries");
                if (Boolean.TRUE.equals(times.get("ocrReused"))) { sum.reused++; continue; }
                sum.total.add((Double) times.get("totalSeconds"));
                sum.ocr.add((Double) times.get("ocrSeconds"));
                sum.evaluation.add((Double) times.get("evaluationSeconds"));
            }
        }
        return sums.entrySet().stream().map(e -> {
            var s=e.getValue();
            var row=new LinkedHashMap<String,Object>();
            row.put("evaluatorName",e.getKey());
            row.put("submissions",s.all);
            row.put("reports",s.reports);
            row.put("needReview",s.held);
            row.put("failed",s.failed);
            row.put("failurePercent",s.all==0 ? null : Math.round(1000.0*s.failed/s.all)/10.0);
            row.put("measured",s.total.size());
            row.put("reusedReadings",s.reused);
            row.put("retries",s.retries);
            row.put("averageSeconds",average(s.total));
            row.put("fastestSeconds",s.total.stream().min(Double::compare).orElse(null));
            row.put("slowestSeconds",s.total.stream().max(Double::compare).orElse(null));
            row.put("averageOcrSeconds",average(s.ocr));
            row.put("averageEvaluationSeconds",average(s.evaluation));
            return (Map<String,Object>) row;
        }).toList();
    }

    private static Double average(List<Double> values) {
        return values.isEmpty() ? null : Math.round(values.stream().collect(Collectors.averagingDouble(v -> v))*10)/10.0;
    }
}
