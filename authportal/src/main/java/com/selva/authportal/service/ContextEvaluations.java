package com.selva.authportal.service;

import com.selva.authportal.service.LabEvaluationService.JobPayload;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * What the workstation asks the portal for while it works on a v0 job: OCR text that is stored already, and the context of
 * each submission. Every question needs the lease of a running v0 job, and is only answered for the submissions of that job.
 */
@Slf4j
@Service
public class ContextEvaluations {
    static final String PROVIDER="PaddleOCR-VL";
    private final JdbcTemplate db;
    private final LabEvaluationService jobs;
    private final SemanticRetrievalService knowledge;
    private final ContextGraphService graph;
    private final ContextFusionService fusion;
    private final EvaluationContexts contexts;
    private final String institution;
    private final int relations,mostChars;
    private final double leastConfidence;

    public ContextEvaluations(JdbcTemplate db,LabEvaluationService jobs,SemanticRetrievalService knowledge,ContextGraphService graph,ContextFusionService fusion,
                              EvaluationContexts contexts,@Value("${app.knowledge.institution:RGUKT}") String institution,@Value("${app.knowledge.relations:12}") int relations,
                              @Value("${app.knowledge.min-confidence:0.5}") double leastConfidence,@Value("${app.knowledge.max-chars:6000}") int mostChars) {
        this.db=db;
        this.jobs=jobs;
        this.knowledge=knowledge;
        this.graph=graph;
        this.fusion=fusion;
        this.contexts=contexts;
        this.institution=institution;
        this.relations=Math.max(0,Math.min(40,relations));
        this.leastConfidence=leastConfidence;
        this.mostChars=Math.max(0,Math.min(40_000,mostChars));
    }

    private static void check(boolean ok,String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    // ---- stored OCR text ----

    /** meta: the workstation's own notes about the page, returned unchanged so that it can check them. */
    public record Page(int page,String state,String text,String meta) {}
    public record Record(long workId,String studentId,String contentSha,String configSha,String settings,String model,List<Page> pages) {}

    private static LabEvaluationService.Handin handin(JobPayload payload,long workId,String studentId) {
        return payload.handins().stream().filter(h -> h.workId()==workId && h.studentId().equals(studentId) && h.submitted()).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("This submission is not part of the job."));
    }

    private static void checkRecord(Record r) {
        check(r!=null && r.contentSha()!=null && r.contentSha().matches("[0-9a-f]{64}") && r.configSha()!=null && r.configSha().matches("[0-9a-f]{64}"),"The record is not described.");
    }

    /** The pages of exactly this file, read with exactly these settings. An empty list means: read it. */
    public Map<String,Object> findRecord(String id,String lease,Record asked) {
        checkRecord(asked);
        handin(jobs.running(id,lease,EvaluationVersions.V0),asked.workId(),asked.studentId());
        var pages=db.query("""
                SELECT p.page,p.state,p.text,p.blocks_json FROM lab_extraction_pages p JOIN lab_document_extractions e ON e.id=p.extraction_id
                WHERE e.content_sha=? AND e.config_sha=? AND e.provider=? AND e.state='COMPLETED' ORDER BY p.page
                """,(rs,n) -> new Page(rs.getInt(1),rs.getString(2),Objects.requireNonNullElse(rs.getString(3),""),rs.getString(4)),asked.contentSha(),asked.configSha(),PROVIDER);
        return Map.of("pages",pages);
    }

    @Transactional
    public Map<String,Object> saveRecord(String id,String lease,Record read) {
        checkRecord(read);
        handin(jobs.running(id,lease,EvaluationVersions.V0),read.workId(),read.studentId());
        var pages=read.pages();
        check(pages!=null && !pages.isEmpty() && pages.size()<=1000 && read.settings()!=null && read.model()!=null && read.model().length()<=100,"The record is not complete.");
        for (int i=0;i<pages.size();i++) check(pages.get(i).page()==i+1 && Set.of("OK","EMPTY","UNREAD").contains(pages.get(i).state())
                && "OK".equals(pages.get(i).state())==(pages.get(i).text()!=null && !pages.get(i).text().isBlank()),"The pages are not complete.");
        long now=System.currentTimeMillis();
        db.update("""
                INSERT INTO lab_document_extractions(id,content_sha,config_sha,provider,model,config_json,state,page_count,created_ms,finished_ms) VALUES(?,?,?,?,?,?,'COMPLETED',?,?,?)
                ON DUPLICATE KEY UPDATE finished_ms=VALUES(finished_ms)
                """,UUID.randomUUID().toString(),read.contentSha(),read.configSha(),PROVIDER,read.model(),read.settings(),pages.size(),now,now);
        String extraction=db.queryForObject("SELECT id FROM lab_document_extractions WHERE content_sha=? AND config_sha=?",String.class,read.contentSha(),read.configSha());
        // A page that was read once stays as it is. Only a page that could not be read may get a text later.
        db.batchUpdate("""
                INSERT INTO lab_extraction_pages(extraction_id,page,state,text,blocks_json,saved_ms) VALUES(?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE text=IF(state='UNREAD',VALUES(text),text),blocks_json=IF(state='UNREAD',VALUES(blocks_json),blocks_json),
                    saved_ms=IF(state='UNREAD',VALUES(saved_ms),saved_ms),state=IF(state='UNREAD',VALUES(state),state)
                """,pages.stream().map(p -> new Object[]{extraction,p.page(),p.state(),"OK".equals(p.state()) ? p.text() : null,p.meta(),now}).toList());
        return Map.of("saved",pages.size());
    }

    // ---- approved material and relationships ----

    /** facts: null for a week whose profile only stands in for another subject. Its outcomes would be wrong there. */
    public record Preparation(long workId,ContextGraphService.Facts facts,String profile,List<ContextGraphService.Found> concepts,List<SemanticRetrievalService.Chunk> chunks) {}
    public record Vectors(long workId,List<SemanticRetrievalService.Chunk> chunks) {}

    private KnowledgeStore.Scope scope(JobPayload payload,long workId) {
        check(payload.request().assignments().stream().anyMatch(a -> a.workId()==workId),"This week is not part of the job.");
        // The subject and the semester come from the portal, never from the workstation.
        return db.queryForObject("SELECT l.course_id,s.semester FROM academic_work w JOIN academic_labs l ON l.id=w.lab_id JOIN academic_sections s ON s.id=l.section_id WHERE w.id=?",
                (rs,n) -> new KnowledgeStore.Scope(institution,rs.getLong(1),rs.getInt(2),workId),workId);
    }

    /** Before the first student of a week. The two parts are independent: one can fail while the other works. */
    public Map<String,Object> prepare(String id,String lease,Preparation week) {
        var payload=jobs.running(id,lease,EvaluationVersions.V0);
        var scope=scope(payload,week.workId());
        check(week.profile()!=null && week.profile().matches("[a-z_]{1,64}"),"The profile is not known.");
        var result=new LinkedHashMap<String,Object>();
        try {
            graph.learn(week.profile(),week.facts());
            graph.describeWork(week.workId(),week.profile(),week.concepts()==null ? List.of() : week.concepts());
            result.put("graph",SemanticRetrievalService.OK);
        } catch (RuntimeException ex) {
            log.warn("ai_v0 action=prepare_graph result=failed job_id={} error_type={}",id,ex.getClass().getSimpleName());
            result.put("graph",SemanticRetrievalService.FAILED);
        }
        String reason=knowledge.unavailable();
        result.put("vector",reason==null ? SemanticRetrievalService.OK : SemanticRetrievalService.NOT_CONFIGURED);
        result.put("missing",List.of());
        if (reason==null) {
            result.put("model",knowledge.model);
            try {
                result.put("missing",knowledge.missing(scope,week.chunks()==null ? List.of() : week.chunks()));
            } catch (IllegalArgumentException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                log.warn("ai_v0 action=prepare_knowledge result=failed job_id={} error_type={}",id,ex.getClass().getSimpleName());
                result.put("vector",SemanticRetrievalService.FAILED);
            }
        }
        return result;
    }

    public Map<String,Object> saveVectors(String id,String lease,Vectors week) {
        var scope=scope(jobs.running(id,lease,EvaluationVersions.V0),week.workId());
        check(knowledge.unavailable()==null,"Semantic search is not set up.");
        check(week.chunks()!=null && !week.chunks().isEmpty(),"There is nothing to store.");
        knowledge.save(scope,week.chunks());
        return Map.of("saved",week.chunks().size());
    }

    /** vectors: the questions of the manual as numbers. kind: which material is searched. Nothing about a student is asked or answered here. */
    public record Search(long workId,String kind,List<float[]> vectors) {}

    /** v0 0.4, once for each week: what the material of the week says about each question. */
    public Map<String,Object> search(String id,String lease,Search asked) {
        var scope=scope(jobs.running(id,lease,EvaluationVersions.V0),asked.workId());
        return Map.of("results",knowledge.each(scope,asked.vectors(),asked.kind()==null ? "" : asked.kind()).stream().map(hits -> hits.stream().map(h -> Map.of(
                "text",h.content(),"label",h.label(),"source",h.sourceType()+"/"+h.sourceId()+"#"+h.part(),"similarity",Math.round(h.similarity()*1000)/1000.0)).toList()).toList());
    }

    // ---- the context of one submission ----

    /** vectors: the questions of this submission as numbers. Empty when the workstation could not make them. */
    public record Question(long workId,String studentId,String profile,List<ContextGraphService.Found> concepts,List<float[]> vectors) {}

    public Map<String,Object> context(String id,String lease,Question asked) {
        var payload=jobs.running(id,lease,EvaluationVersions.V0);
        var handin=handin(payload,asked.workId(),asked.studentId());
        var scope=scope(payload,asked.workId());
        var found=knowledge.search(scope,asked.vectors());
        List<ContextGraphService.Path> paths=List.of();
        List<ContextGraphService.Earlier> earlier=List.of();
        String state;
        try {
            graph.describeSubmission(handin.handinId(),asked.profile(),asked.concepts()==null ? List.of() : asked.concepts());
            paths=graph.paths(asked.workId(),handin.handinId(),leastConfidence,relations);
            earlier=graph.earlier(asked.workId(),handin.handinId(),asked.studentId());
            state=paths.isEmpty() ? SemanticRetrievalService.EMPTY : SemanticRetrievalService.OK;
        } catch (RuntimeException ex) {
            log.warn("ai_v0 action=graph result=failed job_id={} error_type={}",id,ex.getClass().getSimpleName());
            paths=List.of();
            earlier=List.of();
            state=SemanticRetrievalService.FAILED;
        }
        var items=fusion.fuse(found.hits(),paths,mostChars);
        int hits=(int) items.stream().filter(i -> "KNOWLEDGE".equals(i.kind())).count();
        var result=new LinkedHashMap<String,Object>();
        result.put("vectorState",found.state());
        result.put("vectorReason",found.reason());
        result.put("embeddingModel",knowledge.model.isEmpty() ? null : knowledge.model);
        result.put("graphState",state);
        result.put("items",items);
        result.put("earlier",earlier);
        contexts.retrieved(id,asked.workId(),asked.studentId(),found.state(),hits,state,items.size()-hits,result);
        log.info("ai_v0 action=context job_id={} vector={} knowledge={} graph={} relations={} earlier={}",id,found.state(),hits,state,items.size()-hits,earlier.size());
        return result;
    }
}
