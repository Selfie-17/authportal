package com.selva.authportal.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;

/**
 * The knowledge store in PostgreSQL with pgvector. The portal's own database is MySQL, which cannot hold or search vectors,
 * so this is a separate connection that stays off until KNOWLEDGE_DB_URL is set. Without it v0 says so in every evaluation.
 */
@Slf4j
@Component
public class PgVectorStore implements KnowledgeStore {
    /** pgvector can index the type "vector" up to this size. */
    private static final int MOST_INDEXED=2000;
    private static final String SCOPE="institution_id=? AND course_id=? AND semester=?";

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Set<String> indexed=new HashSet<>();
    private boolean ready;

    public PgVectorStore(@Value("${app.knowledge.db.url:}") String url,@Value("${app.knowledge.db.username:}") String user,
                         @Value("${app.knowledge.db.password:}") String password) {
        if (url.isBlank()) {
            db=null;
            tx=null;
            return;
        }
        var source=new DriverManagerDataSource(url,user,password);
        db=new JdbcTemplate(source);
        db.setQueryTimeout(15);
        tx=new TransactionTemplate(new DataSourceTransactionManager(source));
    }

    @Override
    public synchronized String unavailable() {
        if (db==null) return "The knowledge database (PostgreSQL with pgvector) is not set up.";
        if (ready) return null;
        try {
            prepare();
            ready=true;
            return null;
        } catch (RuntimeException ex) {
            // The message of the driver can hold the address.
            log.warn("ai_v0 action=knowledge_db result=unavailable error_type={}",ex.getClass().getSimpleName());
            return "The knowledge database does not answer, or it has no pgvector extension.";
        }
    }

    private void prepare() {
        if (db.queryForObject("SELECT COUNT(*) FROM pg_extension WHERE extname='vector'",Integer.class)==0) db.execute("CREATE EXTENSION vector");
        // The column has no fixed size: the size comes with the embedding model and is kept in each row.
        db.execute("""
                CREATE TABLE IF NOT EXISTS knowledge_chunks (
                    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    institution_id VARCHAR(40) NOT NULL,
                    course_id BIGINT NOT NULL,
                    semester SMALLINT NOT NULL,
                    work_id BIGINT NOT NULL,
                    source_type VARCHAR(24) NOT NULL,
                    source_id VARCHAR(200) NOT NULL,
                    part INT NOT NULL,
                    label VARCHAR(300) NOT NULL,
                    content TEXT NOT NULL,
                    content_sha VARCHAR(64) NOT NULL,
                    embedding vector NOT NULL,
                    embedding_model VARCHAR(100) NOT NULL,
                    dimensions INT NOT NULL CHECK (dimensions=vector_dims(embedding)),
                    approval_status VARCHAR(16) NOT NULL DEFAULT 'APPROVED',
                    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
                    CONSTRAINT uq_knowledge_chunk UNIQUE (institution_id,course_id,semester,work_id,embedding_model,source_type,source_id,part))
                """);
    }

    @Override
    public Map<Key,String> known(Scope s,String model) {
        var found=new HashMap<Key,String>();
        db.query("SELECT source_type,source_id,part,content_sha FROM knowledge_chunks WHERE "+SCOPE+" AND work_id=? AND embedding_model=?",
                rs -> { found.put(new Key(rs.getString(1),rs.getString(2),rs.getInt(3)),rs.getString(4)); },
                s.institution(),s.courseId(),s.semester(),s.workId(),model);
        return found;
    }

    @Override
    public void save(Scope s,String model,List<Chunk> chunks) {
        if (chunks.isEmpty()) return;
        db.batchUpdate("""
                INSERT INTO knowledge_chunks(institution_id,course_id,semester,work_id,source_type,source_id,part,label,content,content_sha,embedding,embedding_model,dimensions)
                VALUES(?,?,?,?,?,?,?,?,?,?,?::vector,?,?)
                ON CONFLICT ON CONSTRAINT uq_knowledge_chunk DO UPDATE SET label=EXCLUDED.label,content=EXCLUDED.content,content_sha=EXCLUDED.content_sha,
                    embedding=EXCLUDED.embedding,dimensions=EXCLUDED.dimensions,updated_at=now()
                """,chunks.stream().map(c -> new Object[]{s.institution(),s.courseId(),s.semester(),s.workId(),c.key().sourceType(),c.key().sourceId(),
                c.key().part(),c.label(),c.content(),c.sha(),text(c.vector()),model,c.vector().length}).toList());
        index(model,chunks.getFirst().vector().length);
    }

    /** One HNSW index for each model, because an index holds vectors of one size only. */
    private synchronized void index(String model,int size) {
        if (size>MOST_INDEXED || !model.matches("[A-Za-z0-9._:/-]{1,100}") || !indexed.add(model+"/"+size)) return;
        String name="idx_knowledge_"+Integer.toHexString((model+"/"+size).hashCode());
        db.execute("CREATE INDEX IF NOT EXISTS "+name+" ON knowledge_chunks USING hnsw ((embedding::vector("+size+")) vector_cosine_ops) WHERE embedding_model='"
                +model+"' AND dimensions="+size);
    }

    @Override
    public void keepOnly(Scope s,String model,Set<Key> present) {
        var gone=known(s,model).keySet().stream().filter(k -> !present.contains(k)).toList();
        if (!gone.isEmpty()) db.batchUpdate("DELETE FROM knowledge_chunks WHERE "+SCOPE+" AND work_id=? AND embedding_model=? AND source_type=? AND source_id=? AND part=?",
                gone.stream().map(k -> new Object[]{s.institution(),s.courseId(),s.semester(),s.workId(),model,k.sourceType(),k.sourceId(),k.part()}).toList());
    }

    @Override
    public List<Hit> search(Scope s,String model,float[] query,int limit) {
        int size=query.length;
        String column="embedding::vector("+size+")",wanted=text(query);
        return tx.execute(status -> {
            // Rows of other subjects are filtered after the index was read. Reading on until enough are found keeps the result complete.
            if (size<=MOST_INDEXED) db.execute("SET LOCAL hnsw.iterative_scan = strict_order");
            return db.query("SELECT source_type,source_id,part,label,content,content_sha,work_id,1-("+column+" <=> ?::vector("+size+")) FROM knowledge_chunks"
                            +" WHERE embedding_model=? AND dimensions="+size+" AND "+SCOPE+" AND work_id IN (0,?) AND approval_status='APPROVED'"
                            +" ORDER BY "+column+" <=> ?::vector("+size+") LIMIT ?",
                    (rs,n) -> new Hit(rs.getString(1),rs.getString(2),rs.getInt(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getLong(7),rs.getDouble(8)),
                    wanted,model,s.institution(),s.courseId(),s.semester(),s.workId(),wanted,limit);
        });
    }

    private static String text(float[] vector) {
        var out=new StringBuilder("[");
        for (float value:vector) out.append(out.length()>1 ? "," : "").append(value);
        return out.append(']').toString();
    }
}
