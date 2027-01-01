package com.selva.authportal.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

/** Keeps the approved material of a subject in the knowledge store and finds the parts that fit a submission. */
@Slf4j
@Service
public class SemanticRetrievalService {
    static final String OK="OK",EMPTY="EMPTY",FAILED="FAILED",NOT_CONFIGURED="NOT_CONFIGURED",EMBEDDING_FAILED="EMBEDDING_FAILED";
    /** Teaching material only. Anything else, above all work of a student, is refused. */
    private static final Set<String> SOURCES=Set.of("LAB_MANUAL","INSTRUCTIONS","COURSE_MATERIAL","COURSE_PROFILE","RUBRIC");
    private static final int MOST_CHUNKS=600,MOST_CHARS=4000,MOST_QUERIES=40,BEST=3;

    private final KnowledgeStore store;
    final String model;
    final int results;
    final double least;

    public SemanticRetrievalService(KnowledgeStore store,@Value("${app.knowledge.embedding-model:}") String model,@Value("${app.knowledge.results:6}") int results,
                                    @Value("${app.knowledge.min-similarity:0.45}") double least) {
        this.store=store;
        this.model=model.strip();
        this.results=Math.max(1,Math.min(20,results));
        this.least=least;
    }

    /** subject: the text is about the whole subject and not only about this week. vector: only when it is to be saved. */
    public record Chunk(String sourceType,String sourceId,int part,String label,String content,boolean subject,float[] vector) {
        KnowledgeStore.Key key() { return new KnowledgeStore.Key(sourceType,sourceId,part); }
    }
    /** state and, when nothing was searched, the reason for people. */
    public record Found(String state,String reason,List<KnowledgeStore.Hit> hits) {}

    /** Null when semantic search can be used now. */
    String unavailable() {
        if (model.isEmpty()) return "No embedding model is set, so semantic search is off.";
        return store.unavailable();
    }

    private static void check(List<Chunk> chunks) {
        if (chunks.size()>MOST_CHUNKS || chunks.stream().anyMatch(c -> !SOURCES.contains(c.sourceType()) || c.content()==null || c.content().isBlank()
                || c.content().length()>MOST_CHARS || c.sourceId()==null || c.sourceId().length()>200 || c.label()==null || c.label().length()>300 || c.part()<0)) {
            throw new IllegalArgumentException("This material cannot be stored.");
        }
    }

    private static KnowledgeStore.Scope scope(KnowledgeStore.Scope week,boolean subject) {
        return subject ? new KnowledgeStore.Scope(week.institution(),week.courseId(),week.semester(),0) : week;
    }

    /** Which of these chunks still need a vector, by their place in the list. Material that is gone or changed is taken away. */
    List<Integer> missing(KnowledgeStore.Scope week,List<Chunk> chunks) {
        check(chunks);
        var open=new ArrayList<Integer>();
        for (boolean subject:new boolean[]{true,false}) {
            var present=new HashSet<KnowledgeStore.Key>();
            var stored=store.known(scope(week,subject),model);
            for (int i=0;i<chunks.size();i++) {
                var chunk=chunks.get(i);
                if (chunk.subject()!=subject) continue;
                present.add(chunk.key());
                if (!sha(chunk).equals(stored.get(chunk.key()))) open.add(i);
            }
            // A subject without material here is one that was not sent, for example for a temporary profile.
            if (!present.isEmpty() || !subject) store.keepOnly(scope(week,subject),model,present);
        }
        return open;
    }

    void save(KnowledgeStore.Scope week,List<Chunk> chunks) {
        check(chunks);
        if (chunks.stream().anyMatch(c -> !usable(c.vector()) || c.vector().length!=chunks.getFirst().vector().length)) throw new IllegalArgumentException("A vector is not usable.");
        for (boolean subject:new boolean[]{true,false})
            store.save(scope(week,subject),model,chunks.stream().filter(c -> c.subject()==subject)
                    .map(c -> new KnowledgeStore.Chunk(c.key(),c.label(),c.content(),sha(c),c.vector())).toList());
    }

    private static boolean usable(float[] vector) {
        if (vector==null || vector.length==0 || vector.length>16000) return false;
        double size=0;
        for (float value:vector) size+=value*value;
        return Double.isFinite(size) && size>0;
    }

    private static String sha(Chunk chunk) {
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest((chunk.label()+"\n"+chunk.content()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** The best parts of one kind of material for each of these questions, for the hints of v0 0.4. A kind that nobody attached gives empty lists. */
    List<List<KnowledgeStore.Hit>> each(KnowledgeStore.Scope week,List<float[]> queries,String kind) {
        if (unavailable()!=null) throw new IllegalArgumentException("Semantic search is not set up.");
        if (!SOURCES.contains(kind) || queries==null || queries.isEmpty() || queries.size()>MOST_QUERIES || !queries.stream().allMatch(SemanticRetrievalService::usable))
            throw new IllegalArgumentException("This cannot be searched.");
        return queries.stream().map(query -> store.search(week,model,query,MOST_CHUNKS).stream().filter(hit -> hit.sourceType().equals(kind) && hit.similarity()>=least)
                .limit(BEST).toList()).toList();
    }

    /** The best parts for these questions. A neighbour that is not similar enough is no result, and no result is said so. */
    Found search(KnowledgeStore.Scope week,List<float[]> queries) {
        String reason=unavailable();
        if (reason!=null) return new Found(NOT_CONFIGURED,reason,List.of());
        if (queries==null || queries.isEmpty() || !queries.stream().allMatch(SemanticRetrievalService::usable))
            return new Found(EMBEDDING_FAILED,"The workstation could not turn the submission into a search.",List.of());
        try {
            var best=new LinkedHashMap<String,KnowledgeStore.Hit>();
            for (float[] query:queries) for (var hit:store.search(week,model,query,results))
                if (hit.similarity()>=least) best.merge(hit.workId()+"/"+hit.sourceType()+"/"+hit.sourceId()+"/"+hit.part(),hit,(a,b) -> a.similarity()>=b.similarity() ? a : b);
            var hits=best.values().stream().sorted(Comparator.comparingDouble(KnowledgeStore.Hit::similarity).reversed()).limit(results).toList();
            return hits.isEmpty() ? new Found(EMPTY,"Nothing in the approved material is similar enough.",hits) : new Found(OK,null,hits);
        } catch (RuntimeException ex) {
            log.warn("ai_v0 action=search result=failed error_type={}",ex.getClass().getSimpleName());
            return new Found(FAILED,"The search in the knowledge database failed.",List.of());
        }
    }
}
