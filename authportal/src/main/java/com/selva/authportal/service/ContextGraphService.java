package com.selva.authportal.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selva.authportal.exception.ResourceNotFoundException;
import com.selva.authportal.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * The relationships around one lab week: which concepts it covers, which course outcomes and marks they belong to, where the
 * submission shows them, and what teachers wrote about the student's own earlier work. It uses the portal's tables and adds
 * only the links that those do not hold. A link that a program found is INFERRED until an administrator confirms it.
 */
@Service
@RequiredArgsConstructor
public class ContextGraphService {
    static final String VERIFIED="VERIFIED",INFERRED="INFERRED",REJECTED="REJECTED";
    private static final Map<String,String> DIMENSIONS=Map.of("D1","Experiment completion","D2","Implementation","D3","Results and observations",
            "D4","Conceptual understanding","D5","Organization");
    private static final int MOST_EARLIER=3,MOST_FEEDBACK=500;

    private final JdbcTemplate db;
    private final ObjectMapper mapper;

    public record Outcome(String code,String text) {}
    public record Concept(String name,List<String> outcomes,List<String> dimensions,List<String> related) {}
    /** What the approved profile of a subject says. source names the document. */
    public record Facts(String source,List<Outcome> outcomes,List<Concept> concepts) {}
    /** A known concept that was found in a text, and where. */
    public record Found(String name,double confidence,String place) {}
    /** One relationship path. linkId: the inferred link that an administrator can confirm, or null. */
    record Path(String text,String status,double confidence,List<String> sources,Long linkId) {}
    record Earlier(int week,String title,String feedback,List<String> practice) {}

    static String key(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}+#]+"," ").strip();
    }

    private static String cut(String text,int length) { return text.length()<=length ? text : text.substring(0,length-1)+"…"; }

    /** Saves the approved facts of a subject. Doing it again changes nothing, and what the profile no longer says goes away. */
    @Transactional
    public void learn(String profile,Facts facts) {
        if (facts==null || facts.concepts()==null || facts.concepts().isEmpty()) return;
        long now=System.currentTimeMillis();
        String source=cut(facts.source(),200);
        for (var o:facts.outcomes())
            db.update("INSERT INTO knowledge_outcomes(profile,code,text,source) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE text=VALUES(text),source=VALUES(source)",
                    profile,o.code(),cut(o.text(),500),source);
        for (var c:facts.concepts())
            db.update("INSERT INTO knowledge_concepts(profile,concept_key,name,status,source) VALUES(?,?,?,'VERIFIED',?) ON DUPLICATE KEY UPDATE name=VALUES(name),source=VALUES(source)",
                    profile,cut(key(c.name()),120),cut(c.name(),120),source);
        var concepts=concepts(profile);
        var outcomes=new HashMap<String,Long>();
        db.query("SELECT code,id FROM knowledge_outcomes WHERE profile=?",rs -> { outcomes.put(rs.getString(1),rs.getLong(2)); },profile);
        for (var c:facts.concepts()) {
            Long id=concepts.get(cut(key(c.name()),120));
            for (String code:some(c.outcomes())) if (outcomes.containsKey(code))
                link("CONCEPT_OUTCOME",id,null,null,outcomes.get(code),null,null,1,VERIFIED,source,"",now);
            for (String dimension:some(c.dimensions())) if (DIMENSIONS.containsKey(dimension))
                link("CONCEPT_DIMENSION",id,null,null,null,null,dimension,1,VERIFIED,source,"",now);
            for (String name:some(c.related())) {
                Long other=concepts.get(cut(key(name),120));
                // Both directions are the same relationship, so the smaller number always comes first.
                if (other!=null && !other.equals(id)) link("CONCEPT_CONCEPT",Math.min(id,other),null,null,null,Math.max(id,other),null,1,VERIFIED,source,"",now);
            }
        }
        db.update("""
                DELETE l FROM knowledge_links l JOIN knowledge_concepts c ON c.id=l.concept_id
                WHERE c.profile=? AND l.kind IN ('CONCEPT_OUTCOME','CONCEPT_DIMENSION','CONCEPT_CONCEPT') AND l.reviewed_by IS NULL AND l.created_ms<?
                """,profile,now);
    }

    private static List<String> some(List<String> values) { return values==null ? List.of() : values; }

    private Map<String,Long> concepts(String profile) {
        var found=new HashMap<String,Long>();
        db.query("SELECT concept_key,id FROM knowledge_concepts WHERE profile=?",rs -> { found.put(rs.getString(1),rs.getLong(2)); },profile);
        return found;
    }

    /** What a person decided about a link is never overwritten. */
    private void link(String kind,long concept,Long work,Long handin,Long outcome,Long other,String dimension,double confidence,String status,String source,String place,long now) {
        String to=work!=null ? "w"+work : handin!=null ? "h"+handin : outcome!=null ? "o"+outcome : other!=null ? "c"+other : dimension;
        db.update("""
                INSERT INTO knowledge_links(kind,concept_id,work_id,handin_id,outcome_id,other_concept_id,dimension,confidence,status,source,place,link_key,created_ms)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE confidence=IF(reviewed_by IS NULL,VALUES(confidence),confidence),source=VALUES(source),place=VALUES(place),created_ms=VALUES(created_ms)
                """,kind,concept,work,handin,outcome,other,dimension,Math.max(0,Math.min(1,confidence)),status,cut(source,200),cut(place,300),kind+"/"+concept+"/"+to,now);
    }

    /** The concepts that the material of a week names. A name that is not in the approved list is left out, never added. */
    @Transactional
    public void describeWork(long workId,String profile,List<Found> found) {
        var concepts=concepts(profile);
        long now=System.currentTimeMillis();
        for (var f:found) {
            Long id=concepts.get(cut(key(f.name()),120));
            if (id!=null) link("WORK_CONCEPT",id,workId,null,null,null,null,f.confidence(),INFERRED,"Found in the material of the week",f.place(),now);
        }
        db.update("DELETE FROM knowledge_links WHERE kind='WORK_CONCEPT' AND work_id=? AND reviewed_by IS NULL AND created_ms<?",workId,now);
    }

    /** The concepts that one submission shows, with the place. This says nothing about whether the work is right. */
    @Transactional
    public void describeSubmission(long handinId,String profile,List<Found> found) {
        var concepts=concepts(profile);
        long now=System.currentTimeMillis();
        db.update("DELETE FROM knowledge_links WHERE handin_id=?",handinId);
        for (var f:found) {
            Long id=concepts.get(cut(key(f.name()),120));
            if (id!=null) link("HANDIN_CONCEPT",id,null,handinId,null,null,null,f.confidence(),INFERRED,"Found in the submission",f.place(),now);
        }
    }

    /** The paths from this week to its concepts, outcomes and marks. Concepts of the subject that the week does not cover stay out. */
    List<Path> paths(long workId,long handinId,double least,int most) {
        String week=db.queryForObject("SELECT CONCAT('Week ',week_number,IF(title IS NULL OR title='','',CONCAT(' (',title,')'))) FROM academic_work WHERE id=?",String.class,workId);
        var rows=db.queryForList("""
                SELECT l.id,l.concept_id,l.confidence,l.status,l.source,c.name,s.place AS seen,s.confidence AS seen_confidence
                FROM knowledge_links l JOIN knowledge_concepts c ON c.id=l.concept_id
                LEFT JOIN knowledge_links s ON s.kind='HANDIN_CONCEPT' AND s.concept_id=l.concept_id AND s.handin_id=?
                WHERE l.kind='WORK_CONCEPT' AND l.work_id=? AND l.status<>'REJECTED' AND l.confidence>=?
                ORDER BY l.status='VERIFIED' DESC,l.confidence DESC,c.name LIMIT ?
                """,handinId,workId,least,most);
        var covered=rows.stream().map(r -> r.get("concept_id")).toList();
        var paths=new ArrayList<Path>();
        for (var row:rows) {
            Object concept=row.get("concept_id");
            boolean sure=VERIFIED.equals(row.get("status"));
            var text=new StringBuilder(week+" → covers → "+row.get("name"));
            var sources=new LinkedHashSet<String>(List.of((String) row.get("source")));
            var outcomes=db.queryForList("SELECT CONCAT(o.code,' (',o.text,')') AS outcome,l.source FROM knowledge_links l JOIN knowledge_outcomes o ON o.id=l.outcome_id"
                    +" WHERE l.kind='CONCEPT_OUTCOME' AND l.concept_id=? AND l.status='VERIFIED' ORDER BY o.code LIMIT 3",concept);
            if (!outcomes.isEmpty()) text.append(" → supports → ").append(String.join(", ",outcomes.stream().map(o -> (String) o.get("outcome")).toList()));
            outcomes.forEach(o -> sources.add((String) o.get("source")));
            var marks=db.queryForList("SELECT dimension FROM knowledge_links WHERE kind='CONCEPT_DIMENSION' AND concept_id=? AND status='VERIFIED' ORDER BY dimension",String.class,concept);
            if (!marks.isEmpty()) text.append(" → judged under → ").append(String.join(", ",marks.stream().map(d -> d+" "+DIMENSIONS.get(d)).toList()));
            // Only relations that stay inside this week. Another concept of the subject would be noise.
            var related=db.queryForList("""
                    SELECT c.id,c.name FROM knowledge_links l JOIN knowledge_concepts c ON c.id=IF(l.concept_id=?,l.other_concept_id,l.concept_id)
                    WHERE l.kind='CONCEPT_CONCEPT' AND ? IN (l.concept_id,l.other_concept_id) AND l.status='VERIFIED' ORDER BY c.name
                    """,concept,concept).stream().filter(r -> covered.contains(r.get("id"))).map(r -> (String) r.get("name")).toList();
            if (!related.isEmpty()) text.append("; related to ").append(String.join(", ",related));
            if (row.get("seen")!=null) text.append("; named in the submission: ").append(row.get("seen"));
            paths.add(new Path(text.toString(),sure ? VERIFIED : INFERRED,((Number) row.get("confidence")).doubleValue(),List.copyOf(sources),
                    sure ? null : ((Number) row.get("id")).longValue()));
        }
        return paths;
    }

    /**
     * What teachers wrote about this student's own earlier weeks in the same lab, and what an approved evaluation said should be
     * practised. Never a mark, never another student and never another lab.
     */
    List<Earlier> earlier(long workId,long handinId,String studentId) {
        return db.query("""
                SELECT w.week_number,w.title,h.feedback,
                       (SELECT v.draft FROM lab_evaluation_reviews v WHERE v.handin_id=h.id AND v.decision='APPROVED' ORDER BY v.reviewed_ms DESC LIMIT 1) AS draft
                FROM academic_handins h JOIN academic_work w ON w.id=h.work_id
                WHERE h.student_id=? AND w.lab_id=(SELECT lab_id FROM academic_work WHERE id=?) AND w.id<>? AND h.reviewed_ms IS NOT NULL
                  AND h.submitted_ms<(SELECT submitted_ms FROM academic_handins WHERE id=? AND student_id=?)
                  AND h.revision=(SELECT MAX(n.revision) FROM academic_handins n WHERE n.work_id=h.work_id AND n.student_id=h.student_id)
                ORDER BY w.week_number DESC LIMIT 20
                """,(rs,n) -> new Earlier(rs.getInt(1),Objects.requireNonNullElse(rs.getString(2),""),
                        cut(Objects.requireNonNullElse(rs.getString(3),"").strip().replace(studentId,"the student"),MOST_FEEDBACK),practice(rs.getString(4))),
                studentId,workId,workId,handinId,studentId)
                .stream().filter(e -> !e.feedback().isEmpty() || !e.practice().isEmpty()).limit(MOST_EARLIER).toList();
    }

    private List<String> practice(String draft) {
        if (draft==null) return List.of();
        try {
            var found=new ArrayList<String>();
            for (JsonNode item:mapper.readTree(draft).path("faculty_view").path("concepts_needing_practice")) if (found.size()<5) found.add(cut(item.path("concept").asText(),120));
            return found;
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return List.of();
        }
    }

    /** An administrator confirms or refuses a relationship that a program found. */
    @Transactional
    public void decide(User actor,long linkId,String status) {
        LabEvaluationService.admin(actor);
        if (!VERIFIED.equals(status) && !REJECTED.equals(status)) throw new IllegalArgumentException("Choose VERIFIED or REJECTED.");
        if (db.update("UPDATE knowledge_links SET status=?,reviewed_by=? WHERE id=? AND kind='WORK_CONCEPT'",status,actor.getId(),linkId)!=1)
            throw new ResourceNotFoundException("This relationship no longer exists.");
    }
}
