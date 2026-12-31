package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.auth.support.NativeMySqlFixture;
import com.example.toiletapi.toilet.translation.ToiletTranslationModels.TranslationInput;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Job;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.LimitReached;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Source;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Superseded;
import java.util.Optional;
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
class FacilityTranslationQueueMySqlTest {
    private DataSource db;
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ToiletTranslationService translations;
    private FacilityTranslationQueue queue;

    public static DataSource setupDatabase() {
        var db = NativeMySqlFixture.create();
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE toilet (
                    toilet_id BIGINT NOT NULL PRIMARY KEY,
                    name VARCHAR(255), road_address VARCHAR(500), jibun_address VARCHAR(500),
                    mng_no VARCHAR(50), phone_number VARCHAR(50), coordinate_source VARCHAR(30),
                    data_source VARCHAR(25) DEFAULT 'PUBLIC_DATA',
                    latitude DECIMAL(10,7), longitude DECIMAL(10,7),
                    open_time VARCHAR(50),
                    region_revision BIGINT NOT NULL DEFAULT 1,
                    visibility_status VARCHAR(24) NOT NULL DEFAULT 'VISIBLE',
                    visibility_version BIGINT NOT NULL DEFAULT 0
                )
                """);
        jdbc.execute("""
                CREATE TABLE toilet_region_assignment (
                    toilet_id BIGINT PRIMARY KEY, sigungu_code VARCHAR(10), status VARCHAR(24),
                    source_revision BIGINT, assessment_id BIGINT
                )
                """);
        jdbc.execute("""
                CREATE TABLE web_cache_invalidation (
                    toilet_id BIGINT NOT NULL PRIMARY KEY,
                    event_id CHAR(36) NOT NULL, revision BIGINT NOT NULL,
                    action VARCHAR(10) NOT NULL, catalog_changed BOOLEAN NOT NULL,
                    attempts INT NOT NULL, next_attempt_at DATETIME(6) NOT NULL,
                    first_queued_at DATETIME(6) NOT NULL, last_queued_at DATETIME(6) NOT NULL,
                    delivered_at DATETIME(6), last_error_code VARCHAR(40)
                )
                """);
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V26__create_toilet_translation.sql"),
                new ClassPathResource("db/migration/V29__track_translation_address_status.sql"),
                new ClassPathResource("db/migration/V57__translation_nmt_allowance.sql"),
                new ClassPathResource("db/migration/V58__facility_translation_refresh.sql"),
                new ClassPathResource("db/migration/V59__verified_translation_month.sql"),
                new ClassPathResource("db/migration/V60__translation_month_limits.sql"),
                new ClassPathResource("db/cache-revalidation/V4__translation_cache_events.sql"),
                new ClassPathResource("db/translation-refresh/install.sql")).execute(db);
        return db;
    }

    static void approveMonth(JdbcTemplate jdbc) {
        jdbc.update("""
            INSERT INTO translation_nmt_allowance VALUES(DATE_FORMAT(UTC_DATE(),'%Y-%m'),30000,0,UTC_DATE(),0)
            """);
        jdbc.update("""
            INSERT INTO translation_month_control
            SELECT DATE_FORMAT(UTC_DATE(),'%Y-%m'),total_calls,3000,30000,UTC_TIMESTAMP(6)
            FROM facility_translation_usage WHERE id=1
            """);
    }

    @BeforeEach
    void setup() {
        db = setupDatabase();
        jdbc = new JdbcTemplate(db);
        approveMonth(jdbc);
        tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        var repository = new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db));
        translations = new ToiletTranslationService(repository);
        queue = new FacilityTranslationQueue(jdbc, tx, repository, translations,
                new FacilityTranslationSettings("test", "test", 2, 3));
        assertTrue(queue.installed());
    }

    private void createFacility() {
        tx.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO toilet (toilet_id, name, road_address) VALUES (1, '테스트 시설', '모의로 1')");
            translations.synchronizeKoreanSource(1);
        });
    }

    @Test
    void aLiveEditOutranksEarlierBackfillAndPromotesItsOwnQueuedEntry() {
        createFacility();
        jdbc.update("INSERT INTO toilet (toilet_id, name) VALUES (2, '다음 시설')");
        translations.synchronizeKoreanSource(2);
        jdbc.update("""
                UPDATE facility_translation_queue SET is_backfill=TRUE,
                    due_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY
                """);
        jdbc.update("UPDATE toilet SET name='새 이름' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE is_backfill=FALSE"));
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6) WHERE toilet_id=2");
        assertEquals(2, queue.claim(false).orElseThrow().id());
        assertEquals(1, queue.claim(false).orElseThrow().id());
    }

    private Job claimNow() {
        assertEquals(1, jdbc.update("""
                UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND
                 WHERE toilet_id=1
                """));
        return queue.claim(true).orElseThrow();
    }

    private Source start() {
        createFacility();
        return queue.source(claimNow()).orElseThrow();
    }

    private String token() {
        return jdbc.queryForObject("SELECT token FROM facility_translation_queue WHERE toilet_id=1", String.class);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private TranslationInput english(Source source) {
        return new TranslationInput(1, "en", "Test facility", "1, Mock-ro", null,
                source.korean().sourceHash(), "GOOGLE_NMT_KO", "MOIS_JUSO_ORIGINAL");
    }

    @Test
    void sourceAndJobCommitTogetherAndOnlyChangedTextRequeues() {
        tx.executeWithoutResult(status -> {
            createFacility();
            assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue"));
            status.setRollbackOnly();
        });
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
        createFacility();
        String first = token();
        jdbc.update("UPDATE toilet SET open_time='24시간' WHERE toilet_id=1");
        translations.synchronizeKoreanSource(1);
        assertEquals(first, token());
        assertEquals(0, count("SELECT COUNT(*) FROM web_cache_invalidation"));

        queue.finish(claimNow(), DONE);
        translations.synchronizeKoreanSource(1);
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
        jdbc.update("UPDATE toilet SET road_address='모의로 2' WHERE toilet_id=1");
        translations.synchronizeKoreanSource(1);
        assertNotEquals(first, token());
        jdbc.update("DELETE FROM toilet WHERE toilet_id=1");
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
    }

    @Test
    void changedSourceFencesInFlightResultAndOldAcknowledgement() {
        Source old = start();
        jdbc.update("UPDATE toilet SET name='수정 시설' WHERE toilet_id=1");
        // A canonical change must block external calls even before the mirror catches up.
        assertThrows(Superseded.class, () -> queue.reserve(old));
        translations.synchronizeKoreanSource(1);
        String newToken = token();
        assertNotEquals(old.job().token(), newToken);
        assertThrows(Superseded.class, () -> queue.save(old, english(old), Optional.empty(), null));
        queue.finish(old.job(), DONE);
        assertEquals(newToken, token());
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale='en'"));
        assertEquals("수정 시설", queue.source(claimNow()).orElseThrow().korean().name());
    }

    @Test
    void hiddenFacilityCannotConsumeBudgetOrPublishAndRestoreRequeuesIt() {
        Source old = start();
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_PRIVATE',visibility_version=1 WHERE toilet_id=1");
        assertTrue(queue.source(old.job()).isEmpty());
        assertThrows(Superseded.class, () -> queue.reserve(old));
        assertThrows(Superseded.class, () -> queue.save(old, english(old), Optional.empty(), null));
        queue.finish(old.job(), DONE);
        jdbc.update("UPDATE toilet SET visibility_status='VISIBLE',visibility_version=2 WHERE toilet_id=1");
        Source restored = queue.source(claimNow()).orElseThrow();
        assertEquals(2, restored.visibilityVersion());
        assertThrows(Superseded.class, () -> queue.reserve(old));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(0, count("SELECT COUNT(*) FROM web_cache_invalidation"));
    }

    @Test
    void leaseReclaimInvalidatesThePreviousTokenEvenWhenTheSourceIsUnchanged() {
        Source old = start();
        assertTrue(queue.claim(true).isEmpty());
        Job replacement = claimNow();
        assertNotEquals(old.job().token(), replacement.token());
        assertThrows(Superseded.class, () -> queue.save(old, english(old), Optional.empty(), null));
        queue.finish(old.job(), RETRY);
        assertEquals(0, count("SELECT attempts FROM facility_translation_queue"));
        assertEquals(replacement.token(), token());
    }

    @Test
    void translationChangesRaiseCacheEventsWithoutRecursivelyRefreshingTheSource() {
        Source source = start();
        queue.save(source, english(source), Optional.empty(), null);
        var saved = queue.current(source, "en").orElseThrow();
        assertEquals("MOIS_JUSO_ORIGINAL", saved.addressSource());
        assertEquals(1, count("""
                SELECT revision FROM web_cache_invalidation
                 WHERE toilet_id=1 AND action='UPSERT' AND catalog_changed=TRUE AND delivered_at IS NULL
                """));
        assertEquals(source.job().token(), token());
        queue.finish(source.job(), DONE);

        jdbc.update("UPDATE toilet SET name='새 시설' WHERE toilet_id=1");
        translations.synchronizeKoreanSource(1);
        Source next = queue.source(claimNow()).orElseThrow();
        var previous = queue.current(next, "en");
        assertFalse(previous.orElseThrow().current());
        queue.save(next, english(next), previous, null);
        assertTrue(queue.current(next, "en").orElseThrow().current());
        assertEquals(2, count("SELECT revision FROM web_cache_invalidation"));
        queue.finish(next.job(), DONE);
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
    }

    @Test
    void concurrentManualReviewProtectsTheLocaleAndInvalidatesDependentTranslations() {
        Source source = start();
        queue.save(source, english(source), Optional.empty(), null);
        var original = queue.current(source, "en");
        tx.executeWithoutResult(status -> translations.saveReviewedTranslation(
                new TranslationInput(1, "en", "Reviewed name", "1, Mock-ro", null,
                        source.korean().sourceHash(), "MANUAL")));
        var reviewed = queue.current(source, "en");
        assertTrue(reviewed.orElseThrow().manualOverride());
        assertThrows(Superseded.class, () -> queue.save(source, english(source), original, null));
        assertThrows(Superseded.class, () -> queue.save(source, english(source), reviewed, null));
        var dependent = new TranslationInput(1, "ja", "テスト", "1", null,
                source.korean().sourceHash(), "GOOGLE_NMT_EN_PIVOT");
        assertThrows(Superseded.class,
                () -> queue.save(source, dependent, Optional.empty(), original.orElseThrow()));
        assertEquals(reviewed, queue.current(source, "en"));
        assertTrue(queue.current(source, "ja").isEmpty());
        assertEquals(2, count("SELECT revision FROM web_cache_invalidation"));
    }

    @Test
    void dayLimitDefersWithoutConsumingRetriesAndMonthLimitSurvivesDayChange() {
        Source first = start();
        queue.reserve(first);
        queue.reserve(first);
        assertThrows(LimitReached.class, () -> queue.reserve(first));
        queue.finish(first.job(), LIMIT);
        assertEquals(1, count("""
                SELECT COUNT(*) FROM facility_translation_queue
                 WHERE attempts=0 AND state='READY' AND last_error='LIMIT' AND due_at=UTC_DATE()+INTERVAL 1 DAY
                """));
        jdbc.update("UPDATE facility_translation_usage SET budget_day=UTC_DATE()-INTERVAL 1 DAY");
        Source second = queue.source(claimNow()).orElseThrow();
        queue.reserve(second);
        assertThrows(LimitReached.class, () -> queue.reserve(second));
        assertEquals(1, count("SELECT day_calls FROM facility_translation_usage"));
        assertEquals(3, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void missingStaleFutureOrRestoredCountersCannotStartANewPeriod() {
        Source source = start();
        jdbc.update("UPDATE facility_translation_usage SET total_calls=2190,budget_day=UTC_DATE()+INTERVAL 1 DAY");
        jdbc.update("UPDATE translation_month_control SET call_start=2190");
        assertFalse(queue.callsRemaining());
        assertThrows(LimitReached.class, () -> queue.reserve(source));
        jdbc.update("UPDATE facility_translation_usage SET budget_day=UTC_DATE(),total_calls=2189");
        assertFalse(queue.callsRemaining());
        assertThrows(LimitReached.class, () -> queue.reserve(source));
        jdbc.update("UPDATE facility_translation_usage SET total_calls=2190");
        jdbc.update("DELETE FROM translation_month_control");
        assertFalse(queue.callsRemaining());
        assertThrows(LimitReached.class, () -> queue.reserve(source));
        assertEquals(2190, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void verifiedMonthUsesOffsetAndOneAtomicReservationAcrossWorkers() throws Exception {
        Source source = start();
        jdbc.update("UPDATE facility_translation_usage SET total_calls=3190");
        jdbc.update("UPDATE translation_month_control SET call_start=3190,call_limit=1");
        assertTrue(queue.callsRemaining());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(5)) {
            var attempts = java.util.stream.IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                try { queue.reserve(source); return 1; }
                catch (LimitReached exhausted) { return 0; }
            })).toList();
            int accepted=0;
            for (var attempt:attempts) accepted+=attempt.get();
            assertEquals(1, accepted);
        }
        assertEquals(3191,count("SELECT total_calls FROM facility_translation_usage"));
        assertFalse(queue.callsRemaining());
        jdbc.update("UPDATE facility_translation_usage SET budget_day=UTC_DATE()-INTERVAL 1 DAY");
        assertThrows(LimitReached.class, () -> queue.reserve(source));
    }

    @Test void expandedMonthlyApprovalPreservesTheUtcDailyCapAndLifetimeOffset() {
        Source source = start();
        var expanded = new FacilityTranslationQueue(jdbc, tx,
                new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db)), translations,
                new FacilityTranslationSettings("test", "test", 2000, 20000));
        jdbc.update("UPDATE translation_month_control SET call_start=2190,call_limit=15000,character_limit=450000");
        jdbc.update("UPDATE facility_translation_usage SET total_calls=2190+14998,day_calls=1199");
        assertFalse(queue.callsRemaining()); // The smaller configured limit is still binding.
        assertTrue(expanded.callsRemaining());
        expanded.reserve(source);
        assertEquals(1200, count("SELECT day_calls FROM facility_translation_usage"));
        assertFalse(expanded.callsRemaining());
        assertThrows(LimitReached.class, () -> expanded.reserve(source));
        jdbc.update("UPDATE facility_translation_usage SET budget_day=UTC_DATE()-INTERVAL 1 DAY");
        assertTrue(expanded.callsRemaining());
        expanded.reserve(source);
        assertEquals(1, count("SELECT day_calls FROM facility_translation_usage"));
        assertFalse(expanded.callsRemaining());
        assertThrows(LimitReached.class, () -> expanded.reserve(source));
        assertEquals(2190 + 15000, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void rollingBackTheOuterWorkNeverRefundsCalls() {
        Source source = start();
        tx.executeWithoutResult(status -> {
            queue.reserve(source);
            status.setRollbackOnly();
        });
        assertEquals(1,count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test
    void retriesStopAtReviewAndOnlyFreshInputResetsTheAttemptBudget() {
        createFacility();
        for (int attempt = 0; attempt < 5; attempt++) {
            Job job = claimNow();
            assertEquals(attempt, job.attempts());
            queue.finish(job, RETRY);
            assertTrue(queue.claim(true).isEmpty());
        }
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW' AND attempts=5"));
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY");
        translations.synchronizeKoreanSource(1);
        assertTrue(queue.claim(true).isEmpty());
        jdbc.update("UPDATE toilet SET jibun_address='모의동 1' WHERE toilet_id=1");
        translations.synchronizeKoreanSource(1);
        assertEquals(1, count("""
                SELECT COUNT(*) FROM facility_translation_queue
                 WHERE state='READY' AND attempts=0 AND last_error IS NULL
                """));
        queue.finish(claimNow(), REVIEW);
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW' AND last_error='REVIEW_UNKNOWN'"));
    }

    private void addressBackfill(long id, String road, int attempts) {
        tx.executeWithoutResult(status -> {
            jdbc.update("INSERT INTO toilet(toilet_id,name,road_address) VALUES(?, '테스트 시설', ?)", id, road);
            translations.synchronizeKoreanSource(id);
            String hash = jdbc.queryForObject(
                    "SELECT source_hash FROM toilet_translation WHERE toilet_id=? AND locale='ko'", String.class, id);
            for (String locale : java.util.List.of("en", "ja", "zh-cn", "zh-tw", "zh-hk")) {
                String source = switch (locale) {
                    case "en", "zh-tw" -> "GOOGLE_NMT_KO";
                    case "zh-hk" -> "LOCAL_HK_FROM_TW_V1";
                    default -> "GOOGLE_NMT_EN_PIVOT";
                };
                String addressSource = switch (locale) {
                    case "en" -> "MOIS_JUSO_NO_RESULT";
                    case "ja", "zh-cn" -> "UNAVAILABLE";
                    default -> source;
                };
                boolean complete = locale.equals("zh-tw") || locale.equals("zh-hk");
                assertTrue(translations.saveMachineTranslation(new TranslationInput(id, locale,
                        complete ? "測試設施" : "Test facility", complete ? "測試路 12" : null, null,
                        hash, source, addressSource)));
            }
            assertEquals(1, jdbc.update("""
                    UPDATE facility_translation_queue SET is_backfill=TRUE, state='REVIEW', last_error='REVIEW',
                           attempts=?, due_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY WHERE toilet_id=?
                    """, attempts, id));
        });
    }

    @Test void addressRecoveryIsIdempotentFencesOldWorkAndDoesNotSpendAnyQuota() {
        addressBackfill(1, "가상시 예시로12", 1);
        addressBackfill(2, "가상시 예시로 지하 12", 2);
        String old = token();
        int revision = count("SELECT SUM(revision) FROM web_cache_invalidation");
        jdbc.update("UPDATE translation_nmt_allowance SET reserved=100, day_reserved=50");
        jdbc.update("UPDATE facility_translation_usage SET total_calls=100, day_calls=2");
        assertFalse(queue.callsRemaining());
        assertEquals(2, queue.recoverAddresses());
        String registered = token();
        assertNotEquals(old, registered);
        assertEquals(2, count("""
                SELECT COUNT(*) FROM facility_translation_queue
                 WHERE state='WAITING' AND is_backfill=TRUE AND last_error='AUTO_ADDR_V2' AND attempts=toilet_id
                """));
        queue.finish(new Job(1, old, 1, null, false, false), DONE);
        assertEquals(0, queue.recoverAddresses());
        assertEquals(registered, token());
        assertFalse(queue.ready(true));
        assertFalse(queue.ready(false));
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_usage WHERE total_calls=100 AND day_calls=2"));
        assertEquals(1, count("SELECT COUNT(*) FROM translation_nmt_allowance WHERE reserved=100 AND day_reserved=50"));
        assertEquals(revision, count("SELECT SUM(revision) FROM web_cache_invalidation"));
        assertEquals(10, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko' AND version=1"));
    }

    @Test void recoverySkipsIncompleteReviewedStaleHiddenOrUnrelatedRows() {
        for (int id = 1; id <= 18; id++) addressBackfill(id, id == 1 ? "가상시 예시로 12" : "가상시 예시로12", 1);
        jdbc.update("DELETE FROM toilet_translation WHERE toilet_id=2 AND locale='en'");
        jdbc.update("UPDATE toilet_translation SET reviewed_at=UTC_TIMESTAMP() WHERE toilet_id=3 AND locale='ja'");
        jdbc.update("UPDATE toilet_translation SET manual_override=TRUE WHERE toilet_id=4 AND locale='zh-tw'");
        jdbc.update("UPDATE toilet_translation SET source_hash=REPEAT('0',64) WHERE toilet_id=5 AND locale='zh-hk'");
        jdbc.update("UPDATE toilet SET name='동기화 대기' WHERE toilet_id=6");
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_PRIVATE' WHERE toilet_id=7");
        jdbc.update("UPDATE facility_translation_queue SET is_backfill=FALSE WHERE toilet_id=8");
        jdbc.update("UPDATE facility_translation_queue SET attempts=3 WHERE toilet_id=9");
        jdbc.update("UPDATE facility_translation_queue SET previous_hash=REPEAT('0',64) WHERE toilet_id=10");
        jdbc.update("UPDATE facility_translation_queue SET name_unchanged=TRUE WHERE toilet_id=11");
        jdbc.update("UPDATE facility_translation_queue SET address_unchanged=TRUE WHERE toilet_id=12");
        jdbc.update("UPDATE facility_translation_queue SET last_error='EN_ADDR_EMPTY' WHERE toilet_id=13");
        jdbc.update("UPDATE facility_translation_queue SET attempts=0 WHERE toilet_id=14");
        jdbc.update("""
                UPDATE toilet_translation SET address_translation_source='NMT_ADDRESS_NUMBER_MISMATCH'
                 WHERE toilet_id=15 AND locale='zh-cn'
                """);
        jdbc.update("DELETE FROM toilet_translation WHERE toilet_id=16 AND locale='zh-hk'");
        jdbc.update("UPDATE toilet_translation SET manual_override=TRUE WHERE toilet_id=17 AND locale='en'");
        jdbc.update("UPDATE facility_translation_queue SET state='READY' WHERE toilet_id=18");
        assertEquals(0, queue.recoverAddresses());
        assertEquals(17, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW'"));
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='READY' AND toilet_id=18"));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void onlyTheFirstEmptyAddressGetsOneSevenDayRecheck() {
        createFacility();
        queue.finish(claimNow(), REVIEW, "EN_ADDR_EMPTY");
        assertEquals(1, count("""
                SELECT COUNT(*) FROM facility_translation_queue
                 WHERE state='WAITING' AND attempts=1 AND last_error='EN_ADDR_EMPTY'
                   AND due_at BETWEEN UTC_TIMESTAMP(6)+INTERVAL 7 DAY-INTERVAL 1 MINUTE
                                  AND UTC_TIMESTAMP(6)+INTERVAL 7 DAY
                """));
        assertFalse(queue.ready(true));
        assertTrue(queue.claim(true).isEmpty());
        queue.finish(claimNow(), REVIEW, "EN_ADDR_EMPTY");
        assertEquals(1, count("""
                SELECT COUNT(*) FROM facility_translation_queue
                 WHERE state='REVIEW' AND attempts=2 AND last_error='EN_ADDR_EMPTY'
                """));
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY");
        assertTrue(queue.claim(true).isEmpty());
        assertEquals(0, queue.recoverAddresses());
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void ambiguousOrUnsafeValuesKeepTheFirstQualityCodeAndNeverScheduleARecheck() {
        createFacility();
        for (String code : java.util.List.of("EN_ADDR_AMBIGUOUS", "EN_ADDR_DETAIL", "EN_ADDR_NUMBER",
                "TW_ADDR_NUMBERS", "JA_NAME_UNSAFE", "CN_OUTPUT_FIELD_COUNT", "MANUAL_CONFLICT")) {
            jdbc.update("UPDATE toilet SET name=? WHERE toilet_id=1", code);
            translations.synchronizeKoreanSource(1);
            Job job = claimNow();
            assertEquals(0, job.attempts());
            queue.finish(job, REVIEW, code);
            assertEquals(code, jdbc.queryForObject("""
                    SELECT last_error FROM facility_translation_queue WHERE state='REVIEW' AND attempts=1
                    """, String.class));
        }
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test
    void uninstallStopsCaptureButPreservesPendingJobsAndIndependentCacheTriggers() {
        createFacility();
        String pending = token();
        new ResourceDatabasePopulator(new ClassPathResource("db/translation-refresh/verify.sql")).execute(db);
        assertTrue(queue.installed());
        assertEquals(pending, token());
        new ResourceDatabasePopulator(new ClassPathResource("db/translation-refresh/rollback.sql")).execute(db);
        assertFalse(queue.installed());
        jdbc.update("UPDATE toilet SET name='이름 변경' WHERE toilet_id=1");
        translations.synchronizeKoreanSource(1);
        assertEquals(pending, token());
        jdbc.update("INSERT INTO toilet (toilet_id, name) VALUES (2, '다른 시설')");
        translations.synchronizeKoreanSource(2);
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue"));
        String currentHash = translations.resolve(1, "ko").text().sourceHash();
        tx.executeWithoutResult(status -> translations.saveReviewedTranslation(
                new TranslationInput(1, "en", "Reviewed", "1, Mock-ro", null, currentHash, "MANUAL")));
        assertEquals(1, count("SELECT revision FROM web_cache_invalidation"));
    }
}
