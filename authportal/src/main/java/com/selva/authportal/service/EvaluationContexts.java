package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ResourceNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/** What v0 looked up and used for each submission (table lab_evaluation_contexts). */
@Component
@RequiredArgsConstructor
class EvaluationContexts {
    private static final int LONGEST=2_000_000;
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    void retrieved(String job,long work,String student,String vector,int hits,String graph,int paths,Map<String,Object> retrieval) {
        db.update("""
                INSERT INTO lab_evaluation_contexts(job_id,work_id,student_id,vector_state,vector_count,graph_state,graph_count,state,started_ms,retrieval_json)
                VALUES(?,?,?,?,?,?,?,'RETRIEVED',?,?)
                ON DUPLICATE KEY UPDATE vector_state=VALUES(vector_state),vector_count=VALUES(vector_count),graph_state=VALUES(graph_state),graph_count=VALUES(graph_count),
                    state='RETRIEVED',started_ms=VALUES(started_ms),finished_ms=NULL,retrieval_json=VALUES(retrieval_json),trace_json=NULL
                """,job,work,student,vector,hits,graph,paths,System.currentTimeMillis(),write(retrieval));
    }

    /** The workstation's own account of the run. It can add how things were used, but not change what the portal found. */
    void finished(String job,long work,String student,String state,Map<String,Object> trace) {
        if (trace==null) return; // nothing was started for this submission
        JsonNode t=mapper.valueToTree(trace);
        String text=write(trace);
        // The workstation could not ask for a context. The evaluation then ran without one, and that must be visible.
        db.update("INSERT IGNORE INTO lab_evaluation_contexts(job_id,work_id,student_id,vector_state,graph_state,state,started_ms,retrieval_json) VALUES(?,?,?,'NOT_ASKED','NOT_ASKED','RETRIEVED',?,'{}')",
                job,work,student,System.currentTimeMillis());
        db.update("""
                UPDATE lab_evaluation_contexts SET state=?,finished_ms=?,ocr_state=?,ocr_reused=?,code_files=?,model=?,config_version=?,trace_json=?
                WHERE job_id=? AND work_id=? AND student_id=?
                """,state,System.currentTimeMillis(),word(t.path("ocr").path("state").asText("UNKNOWN"),16),t.path("ocr").path("reused").asBoolean(),
                t.path("code").size(),word(t.path("model").asText(""),100),word(t.path("configVersion").asText(""),60),text.length()<=LONGEST ? text : null,job,work,student);
    }

    /** For the lab's teachers and administrators. The caller has checked who may see it. */
    Map<String,Object> of(String job,long work,String student) {
        var row=db.queryForList("SELECT * FROM lab_evaluation_contexts WHERE job_id=? AND work_id=? AND student_id=?",job,work,student).stream().findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("No context is stored for this evaluation."));
        var result=new LinkedHashMap<String,Object>();
        result.put("state",row.get("state"));
        result.put("ocrState",row.get("ocr_state"));
        result.put("ocrReused",row.get("ocr_reused"));
        result.put("codeFiles",row.get("code_files"));
        result.put("vectorState",row.get("vector_state"));
        result.put("vectorCount",row.get("vector_count"));
        result.put("graphState",row.get("graph_state"));
        result.put("graphCount",row.get("graph_count"));
        result.put("model",row.get("model"));
        result.put("configVersion",row.get("config_version"));
        result.put("startedMs",row.get("started_ms"));
        result.put("finishedMs",row.get("finished_ms"));
        result.put("retrieval",read((String) row.get("retrieval_json")));
        result.put("trace",read((String) row.get("trace_json")));
        return result;
    }

    private static String word(String text,int length) { return text.length()<=length ? text : text.substring(0,length); }

    private String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException("Cannot store the context",ex); }
    }

    private Object read(String text) {
        try { return text==null ? null : mapper.readValue(text,Object.class); }
        catch (com.fasterxml.jackson.core.JsonProcessingException ex) { throw new IllegalStateException("Cannot read the context",ex); }
    }
}
