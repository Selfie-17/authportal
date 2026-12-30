package com.selva.authportal.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

/** What is stored for each student of a V3 job, for everyone who shows or exports it. */
@Component
@RequiredArgsConstructor
class V3Tasks {
    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    record NewTask(long workId,String studentId,long handinId,int revision) {}

    void create(String job,long now,List<NewTask> students) {
        db.batchUpdate("""
                INSERT INTO lab_evaluation_tasks(id,job_id,job_ms,work_id,student_id,handin_id,revision,ocr_state,ocr_queued_ms,eval_state,message)
                VALUES(?,?,?,?,?,?,?,'QUEUED',?,'WAITING_FOR_OCR','Waiting for Gemini.')
                """,students.stream().map(s -> new Object[]{UUID.randomUUID().toString(),job,now,s.workId(),s.studentId(),s.handinId(),s.revision(),now}).toList());
    }

    /** The results that exist so far, one for each finished student. */
    List<LabEvaluationService.Result> results(String job) {
        return db.query("SELECT result_json FROM lab_evaluation_tasks WHERE job_id=? AND result_json IS NOT NULL ORDER BY work_id,student_id",
                (rs,n) -> read(rs.getString(1),LabEvaluationService.Result.class),job);
    }

    /** The same form as the times that the workstation sends for V2: {steps, students: [{workId, studentId, events}]}. */
    JsonNode timing(String job) {
        var students=mapper.createArrayNode();
        for (var task:db.queryForList("SELECT * FROM lab_evaluation_tasks WHERE job_id=? ORDER BY work_id,student_id",job)) {
            var events=events(task);
            if (events.isEmpty()) continue;
            students.addObject().put("workId",((Number) task.get("work_id")).longValue()).put("studentId",(String) task.get("student_id"))
                    .set("events",mapper.valueToTree(events));
        }
        var timing=mapper.createObjectNode();
        timing.putArray("steps");
        timing.set("students",students);
        return timing;
    }

    /** Only what was measured. Steps that V3 does not have say so instead of having a time. */
    List<Object> events(Map<String,Object> task) {
        var events=new ArrayList<>();
        Long queued=ms(task,"ocr_queued_ms"),started=ms(task,"ocr_started_ms"),finished=ms(task,"ocr_finished_ms");
        if (started==null) return events;
        events.add(event(queued,"ocr_queue",started-queued,null));
        if (ms(task,"pdf_work_ms")>0) events.add(event(started,"pdf_pages",ms(task,"pdf_work_ms"),null));
        db.query("SELECT page,attempt,started_ms,duration_ms,result,input_tokens,output_tokens FROM lab_extraction_calls WHERE task_id=? ORDER BY id",rs -> {
            var call=event(rs.getLong(3),"ocr_page",rs.getLong(4),rs.getString(5));
            call.put("page",rs.getInt(1));
            call.put("attempt",rs.getInt(2));
            for (String name:List.of("input","output")) if (rs.getObject(name+"_tokens")!=null) call.put(name,rs.getLong(name+"_tokens"));
            events.add(call);
        },task.get("id"));
        if (finished==null) return events;
        events.add(event(started,"ocr",ms(task,"ocr_work_ms"),Boolean.TRUE.equals(task.get("ocr_reused")) ? "reused"
                : "COMPLETED".equals(task.get("ocr_state")) ? "ok" : "failed"));
        for (String step:List.of("paddle_ocr","model_page_reading")) events.add(event(finished,step,0,"skipped"));
        Long waiting=ms(task,"eval_queued_ms"),working=ms(task,"eval_started_ms");
        if (waiting!=null && working!=null) events.add(event(waiting,"model_queue",Math.max(0,working-waiting),null));
        if (task.get("timing_json")!=null) read((String) task.get("timing_json"),JsonNode.class).forEach(events::add);
        return events;
    }

    static Map<String,Object> event(long at,String step,long ms,String result) {
        var event=new LinkedHashMap<String,Object>();
        event.put("at",at);
        event.put("step",step);
        event.put("seconds",Math.round(ms/100.0)/10.0);
        if (result!=null) event.put("result",result);
        return event;
    }

    static Long ms(Map<String,Object> row,String name) {
        return row.get(name)==null ? null : ((Number) row.get(name)).longValue();
    }

    <T> T read(String json,Class<T> type) {
        try { return mapper.readValue(json,type); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot read stored V3 data",ex); }
    }

    String write(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException ex) { throw new IllegalStateException("Cannot store V3 data",ex); }
    }
}
