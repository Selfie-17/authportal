package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;

/**
 * The times that the workstation measured, as a report: each submission with its page reading, model answers and retries.
 * Only numbers and short fixed words are taken over, so no student text can get in.
 */
final class EvaluationTimes {
    private static final int MAX_EVENTS=5000;
    private static final long EARLIEST=1_600_000_000_000L,LATEST=4_100_000_000_000L;
    private static final List<String> NUMBERS=List.of("page","attempt","input","output","problems");

    private EvaluationTimes() {}

    /** What is stored: the known fields only, and only for the students of this job ("work/student"). Null when nothing is usable. */
    static Map<String,Object> clean(JsonNode sent,Set<String> students) {
        if (sent==null || !sent.isObject()) return null;
        var kept=new ArrayList<Map<String,Object>>();
        for (var student:sent.path("students")) {
            String key=student.path("workId").asLong()+"/"+student.path("studentId").asText();
            if (!students.contains(key)) continue;
            kept.add(Map.of("workId",student.path("workId").asLong(),"studentId",student.path("studentId").asText(),
                    "events",events(student.path("events"))));
        }
        var steps=events(sent.path("steps"));
        return kept.isEmpty() && steps.isEmpty() ? null : Map.of("steps",steps,"students",kept);
    }

    private static List<Map<String,Object>> events(JsonNode list) {
        var events=new ArrayList<Map<String,Object>>();
        for (var e:list) {
            long at=e.path("at").asLong();
            String step=word(e,"step");
            if (events.size()==MAX_EVENTS || step==null || at<EARLIEST || at>LATEST) continue;
            var event=new LinkedHashMap<String,Object>();
            event.put("at",at);
            event.put("step",step);
            event.put("seconds",seconds(e,"seconds"));
            for (String name:List.of("stage","result")) if (word(e,name)!=null) event.put(name,word(e,name));
            for (String name:NUMBERS) {
                if (e.path(name).isIntegralNumber() && e.path(name).asLong()>=0) event.put(name,Math.min(e.path(name).asLong(),100_000_000));
            }
            if (e.path("load").isNumber()) event.put("load",seconds(e,"load"));
            events.add(event);
        }
        return events;
    }

    private static String word(JsonNode event,String name) {
        String value=event.path(name).asText("");
        return value.matches("[a-z][a-z0-9_]{0,39}") ? value : null;
    }

    private static double seconds(JsonNode event,String name) {
        double value=event.path(name).asDouble();
        return value>0 && value<1e7 ? round(value) : 0;
    }

    private static double round(double seconds) {
        return Math.round(seconds*10)/10.0;
    }

    /** One submission with its totals. The events stay in the order in which they began. */
    static Map<String,Object> student(JsonNode events) {
        var order=new ArrayList<JsonNode>();
        events.forEach(order::add);
        // A whole part stands before the steps that began with it.
        order.sort(Comparator.<JsonNode>comparingLong(e -> e.path("at").asLong()).thenComparing(e -> -e.path("seconds").asDouble()));
        double ocr=0,evaluation=0,again=0,model=0,repeated=0;
        long first=Long.MAX_VALUE,last=0,output=0;
        int pages=0,calls=0,retries=0,ocrRetries=0;
        Double report=null;
        boolean reused=false;
        Map<String,double[]> stages=new LinkedHashMap<>(); // calls, retries, seconds
        for (var e:order) {
            double seconds=e.path("seconds").asDouble();
            first=Math.min(first,e.path("at").asLong());
            last=Math.max(last,e.path("at").asLong()+Math.round(seconds*1000));
            switch (e.path("step").asText()) {
                case "ocr" -> { ocr+=seconds; reused|="reused".equals(e.path("result").asText()); }
                case "ocr_page" -> { if (e.path("attempt").asInt()>1) ocrRetries++; else pages++; }
                case "report" -> report=(report==null ? 0 : report)+seconds;
                case "evaluation" -> evaluation+=seconds;
                case "second_reading","third_reading" -> again+=seconds;
                case "model" -> {
                    boolean retry=e.path("attempt").asInt()>1;
                    calls++;
                    model+=seconds;
                    output+=e.path("output").asLong();
                    if (retry) { retries++; repeated+=seconds; }
                    var stage=stages.computeIfAbsent(e.path("stage").asText("model"),k -> new double[3]);
                    stage[0]++;
                    stage[1]+=retry ? 1 : 0;
                    stage[2]+=seconds;
                }
                default -> { }
            }
        }
        var data=new LinkedHashMap<String,Object>();
        data.put("startedAt",order.isEmpty() ? null : first);
        data.put("finishedAt",order.isEmpty() ? null : last);
        data.put("totalSeconds",round(ocr+evaluation));
        data.put("ocrSeconds",round(ocr));
        data.put("ocrPages",pages);
        data.put("ocrRetries",ocrRetries);
        data.put("ocrReused",reused);
        data.put("secondReadingSeconds",round(again));
        data.put("evaluationSeconds",round(evaluation));
        data.put("modelSeconds",round(model));
        data.put("modelCalls",calls);
        data.put("retries",retries);
        data.put("retrySeconds",round(repeated));
        data.put("outputTokens",output);
        data.put("reportSeconds",report==null ? null : round(report));
        // Loading the model, measuring the prompt, and the checks that Python makes between the answers.
        data.put("otherSeconds",round(Math.max(0,evaluation-model-again)));
        data.put("stages",stages.entrySet().stream().map(s -> Map.of("stage",s.getKey(),"calls",(int) s.getValue()[0],
                "retries",(int) s.getValue()[1],"seconds",round(s.getValue()[2]))).toList());
        data.put("events",order);
        return data;
    }
}
