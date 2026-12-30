package com.example.toiletapi.toilet.translation.refresh;

import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class FacilityTranslationSeedMySqlTest {
    private DataSource db;
    private JdbcTemplate jdbc;

    @BeforeEach void setup() {
        db = FacilityTranslationQueueMySqlTest.setupDatabase();
        jdbc = new JdbcTemplate(db);
    }

    private void existingFacilities(int count) {
        jdbc.update("""
                INSERT INTO toilet(toilet_id,name,road_address)
                WITH RECURSIVE ids(id) AS (SELECT 1 UNION ALL SELECT id+1 FROM ids WHERE id<?)
                SELECT id,CONCAT('모의 시설 ',id),'모의로 1' FROM ids
                """, count);
        jdbc.update("""
                INSERT INTO toilet_translation(toilet_id,locale,name,road_address,jibun_address,
                        source_hash,translation_status,translation_source)
                SELECT t.toilet_id,'ko',t.name,t.road_address,t.jibun_address,
                """ + ToiletTranslationRepository.SOURCE_HASH_SQL + ",'SOURCE','SOURCE' FROM toilet t");
        // Simulate rows that were already present before the opt-in triggers were installed.
        jdbc.update("DELETE FROM facility_translation_queue");
    }

    private void seed() {
        new ResourceDatabasePopulator(new ClassPathResource("db/translation-refresh/seed-missing.sql")).execute(db);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql,Integer.class);
    }

    @Test void seedLeavesManualTextAndAllExistingQueueStatesIntact() {
        existingFacilities(15);
        // 1 has no translation. 2 has only stale, manually protected English.
        jdbc.update("""
                INSERT INTO toilet_translation(toilet_id,locale,name,source_hash,translation_status,
                       translation_source,manual_override)
                VALUES(2,'en','Reviewed name',REPEAT('0',64),'TRANSLATED','MANUAL',TRUE)
                """);
        int id = 3;
        for (String locale : List.of("en","ja","zh-cn","zh-hk","zh-tw")) {
            jdbc.update("""
                    INSERT INTO toilet_translation(toilet_id,locale,name,source_hash,translation_status,translation_source)
                    SELECT toilet_id,?,'Current',source_hash,'TRANSLATED','MACHINE'
                      FROM toilet_translation WHERE locale='ko' AND toilet_id=?
                    """,locale,id++);
        }
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_PRIVATE' WHERE toilet_id=8");
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_DUPLICATE' WHERE toilet_id=9");
        jdbc.update("DELETE FROM toilet_translation WHERE toilet_id=10");
        jdbc.update("UPDATE toilet SET name='원본 변경' WHERE toilet_id=11");
        jdbc.update("UPDATE toilet_translation SET name='거울 값 불일치' WHERE toilet_id=12");
        id = 13;
        for (String state : List.of("READY","WAITING","REVIEW")) {
            jdbc.update("""
                    INSERT INTO facility_translation_queue(toilet_id,token,due_at,attempts,state,last_error)
                    VALUES(?,UUID(),UTC_TIMESTAMP(6)+INTERVAL 3 MINUTE,3,?,'RETRY')
                    """,id++,state);
        }
        String existing = "SELECT * FROM facility_translation_queue WHERE toilet_id>=13 ORDER BY toilet_id";
        var before = jdbc.queryForList(existing);
        var manual = jdbc.queryForMap("SELECT * FROM toilet_translation WHERE toilet_id=2 AND locale='en'");
        seed();
        assertEquals(List.of(1L,2L),jdbc.queryForList("""
                SELECT toilet_id FROM facility_translation_queue WHERE is_backfill=TRUE AND state='READY'
                    AND attempts=0 AND last_error IS NULL ORDER BY toilet_id
                """,Long.class));
        assertEquals(before,jdbc.queryForList(existing));
        var first = jdbc.queryForList("SELECT * FROM facility_translation_queue ORDER BY toilet_id");
        assertEquals(5,first.size());
        seed();
        assertEquals(first,jdbc.queryForList("SELECT * FROM facility_translation_queue ORDER BY toilet_id"));
        assertEquals(manual,jdbc.queryForMap("SELECT * FROM toilet_translation WHERE toilet_id=2 AND locale='en'"));
        assertEquals(0,count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(0,count("SELECT COUNT(*) FROM translation_nmt_allowance"));
    }

    @Test void oversizeCohortDoesNotPartiallySeedAndApprovedJobsAreStaggered() {
        existingFacilities(410);
        seed();
        assertEquals(0,count("SELECT COUNT(*) FROM facility_translation_queue"));
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_PRIVATE' WHERE toilet_id=410");
        var start = jdbc.queryForObject("SELECT UTC_TIMESTAMP(6)+INTERVAL 5 SECOND",java.time.LocalDateTime.class);
        seed();
        assertEquals(409,count("SELECT COUNT(DISTINCT token) FROM facility_translation_queue"));
        assertEquals(409,count("SELECT COUNT(DISTINCT due_at) FROM facility_translation_queue"));
        assertEquals(408,count("SELECT TIMESTAMPDIFF(SECOND,MIN(due_at),MAX(due_at)) FROM facility_translation_queue"));
        assertFalse(jdbc.queryForObject("SELECT MIN(due_at) FROM facility_translation_queue",
                java.time.LocalDateTime.class).isBefore(start));
    }

    @Test void aConcurrentKoreanChangeKeepsItsTokenAndSupersedesTheBackfill() throws Exception {
        existingFacilities(2);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        var translations = new ToiletTranslationService(new ToiletTranslationRepository(
                new NamedParameterJdbcTemplate(db)));
        var changed = new CountDownLatch(1);
        var seedStarted = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var edit = pool.submit(() -> tx.execute(status -> {
                jdbc.update("UPDATE toilet SET name='수정 시설' WHERE toilet_id=1");
                translations.synchronizeKoreanSource(1);
                changed.countDown();
                try {
                    assertTrue(seedStarted.await(10,TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return jdbc.queryForMap("SELECT * FROM facility_translation_queue WHERE toilet_id=1");
            }));
            assertTrue(changed.await(10,TimeUnit.SECONDS));
            var batch = pool.submit(() -> {
                seedStarted.countDown();
                seed();
            });
            var liveJob = edit.get(15,TimeUnit.SECONDS);
            batch.get(15,TimeUnit.SECONDS);
            assertEquals(liveJob,jdbc.queryForMap("SELECT * FROM facility_translation_queue WHERE toilet_id=1"));
            assertEquals(1,count("SELECT COUNT(*) FROM facility_translation_queue WHERE toilet_id=2 AND is_backfill=TRUE"));
        }
        jdbc.update("UPDATE toilet SET name='다음 수정' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        assertEquals(2,count("SELECT COUNT(*) FROM facility_translation_queue WHERE is_backfill=FALSE"));
    }
}
