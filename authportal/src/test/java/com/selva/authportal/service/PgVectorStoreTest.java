package com.selva.authportal.service;

import com.selva.authportal.service.KnowledgeStore.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.*;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;

/**
 * The knowledge store against a real PostgreSQL with pgvector. It needs KNOWLEDGE_TEST_DB_URL, the address of an EMPTY test
 * database (user and password: postgres), and is reported as skipped without it. There is no stand-in for pgvector here.
 */
class PgVectorStoreTest {
    private static final Scope WEEK = new Scope("RGUKT", 7, 1, 42), SUBJECT = new Scope("RGUKT", 7, 1, 0);

    @Test
    void withoutAnAddressItSaysThatItIsNotSetUp() {
        assertThat(new PgVectorStore("", "", "").unavailable()).contains("not set up");
        assertThat(new PgVectorStore("jdbc:postgresql://127.0.0.1:1/none?connectTimeout=1", "someone", "secret").unavailable()).contains("does not answer").doesNotContain("secret", "127.0.0.1");
    }

    @Nested
    @EnabledIfEnvironmentVariable(named = "KNOWLEDGE_TEST_DB_URL", matches = "jdbc:postgresql://.+")
    class WithPgvector {
        private final String url = System.getenv("KNOWLEDGE_TEST_DB_URL");
        private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(url, "postgres", "postgres"));
        private PgVectorStore store;

        @BeforeEach
        void empty() {
            db.execute("DROP TABLE IF EXISTS knowledge_chunks");
            store = new PgVectorStore(url, "postgres", "postgres");
            assertThat(store.unavailable()).isNull();
        }

        private static Chunk chunk(String type, String id, String text, float... vector) { return new Chunk(new Key(type, id, 0), "Label " + id, text, "sha-" + text, vector); }

        @Test
        void nearestApprovedTextOfThisWeekAndSubjectComesFirst() {
            store.save(WEEK, "m", List.of(chunk("LAB_MANUAL", "a", "classes", 1, 0, 0), chunk("LAB_MANUAL", "b", "files", 0, 1, 0)));
            store.save(SUBJECT, "m", List.of(chunk("COURSE_PROFILE", "p", "objects", .8f, .6f, 0), chunk("RUBRIC", "r", "held back", 1, 0, 0)));
            db.update("UPDATE knowledge_chunks SET approval_status='PENDING' WHERE source_id='r'");
            for (var other : List.of(new Scope("RGUKT", 8, 1, 0), new Scope("RGUKT", 7, 2, 0), new Scope("X", 7, 1, 0), new Scope("RGUKT", 7, 1, 43)))
                store.save(other, "m", List.of(chunk("LAB_MANUAL", "z", "foreign", 1, 0, 0)));
            var hits = store.search(WEEK, "m", new float[]{1, 0, 0}, 5);
            assertThat(hits).extracting(Hit::content).containsExactly("classes", "objects", "files");
            assertThat(hits).extracting(h -> Math.round(h.similarity() * 100)).containsExactly(100L, 80L, 0L);
            assertThat(hits).extracting(Hit::workId).containsExactly(42L, 0L, 42L);
            assertThat(store.search(WEEK, "m", new float[]{1, 0, 0}, 1)).hasSize(1);
            assertThat(store.search(WEEK, "another", new float[]{1, 0, 0}, 5)).isEmpty();
        }

        @Test
        void savingAgainReplacesAndWhatIsGoneIsTakenAway() {
            store.save(WEEK, "m", List.of(chunk("LAB_MANUAL", "a", "old", 1, 0), chunk("LAB_MANUAL", "b", "x", 0, 1)));
            store.save(WEEK, "m", List.of(chunk("LAB_MANUAL", "a", "new", 0, 1)));
            assertThat(store.known(WEEK, "m")).containsOnly(Map.entry(new Key("LAB_MANUAL", "a", 0), "sha-new"), Map.entry(new Key("LAB_MANUAL", "b", 0), "sha-x"));
            store.keepOnly(WEEK, "m", Set.of(new Key("LAB_MANUAL", "a", 0)));
            assertThat(store.known(WEEK, "m")).hasSize(1);
        }

        @Test
        void anotherModelMayHaveAnotherSizeAndEachGetsItsOwnIndex() {
            store.save(WEEK, "small", List.of(chunk("LAB_MANUAL", "a", "x", 1, 0)));
            store.save(WEEK, "qwen3-embedding:0.6b", List.of(chunk("LAB_MANUAL", "a", "x", 1, 0, 0)));
            assertThat(store.search(WEEK, "small", new float[]{1, 0}, 5)).hasSize(1);
            assertThat(store.search(WEEK, "qwen3-embedding:0.6b", new float[]{1, 0, 0}, 5)).hasSize(1);
            assertThat(db.queryForList("SELECT indexdef FROM pg_indexes WHERE tablename='knowledge_chunks'", String.class)).filteredOn(i -> i.contains("hnsw"))
                    .hasSize(2).allMatch(i -> i.contains("vector_cosine_ops"));
        }

        @Test
        void theIndexIsUsedAndAFilterDoesNotLoseResults() {
            var random = new Random(1);
            var many = new ArrayList<Chunk>();
            for (int i = 0; i < 3000; i++) many.add(chunk("LAB_MANUAL", "n" + i, "n" + i, 1, random.nextFloat() / 10, random.nextFloat() / 10));
            store.save(new Scope("RGUKT", 9, 1, 0), "m", many); // nearer than ours, but of another subject
            store.save(WEEK, "m", IntStream.range(0, 5).mapToObj(i -> chunk("LAB_MANUAL", "w" + i, "w" + i, .5f, 1, i / 10f)).toList());
            assertThat(store.search(WEEK, "m", new float[]{1, 0, 0}, 5)).hasSize(5);
            db.execute("ANALYZE knowledge_chunks");
            var plan = String.join("\n", db.queryForList("EXPLAIN SELECT id FROM knowledge_chunks WHERE embedding_model='m' AND dimensions=3 ORDER BY embedding::vector(3) <=> '[1,0,0]'::vector(3) LIMIT 5", String.class));
            assertThat(plan).contains("Index Scan using idx_knowledge_");
        }
    }
}
