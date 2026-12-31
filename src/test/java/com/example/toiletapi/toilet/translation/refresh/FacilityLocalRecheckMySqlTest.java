package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Outcome.REVIEW;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.TranslationInput;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class FacilityLocalRecheckMySqlTest {
    private static final String TRUNCATED = "민락국민체육센터 지하 1층A,\n민락국민체육센터 지하 1";
    private static final String CONFLICT = "전북특별자치도 완주군 화산면 운제리 3 (운제리 753-2일원)";
    private final FacilityTranslationProvider provider = mock(FacilityTranslationProvider.class);
    private final TranslationCharacterBudget budget = mock(TranslationCharacterBudget.class);
    private JdbcTemplate jdbc;
    private ToiletTranslationRepository repository;
    private ToiletTranslationService translations;
    private FacilityTranslationQueue queue;
    private FacilityTranslationRefresh worker;

    @BeforeEach void setup() {
        var db = FacilityTranslationQueueMySqlTest.setupDatabase();
        jdbc = new JdbcTemplate(db);
        repository = new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db));
        translations = new ToiletTranslationService(repository);
        queue = new FacilityTranslationQueue(jdbc, new TransactionTemplate(new DataSourceTransactionManager(db)),
                repository, translations, new FacilityTranslationSettings("test", "test", 100, 200));
        worker = new FacilityTranslationRefresh(queue, provider, budget);
        assertTrue(queue.installed());
    }

    @AfterEach void noExternalRequestsOrReusableReferences() {
        verifyNoInteractions(provider, budget);
        assertEquals(0, number("SELECT total_calls + day_calls FROM facility_translation_usage WHERE id=1"));
        assertEquals(0, number("SELECT COUNT(*) FROM facility_translation_reference"));
    }

    private int number(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private void add(long id, String registration, String name, String road, String lot) {
        jdbc.update("INSERT INTO toilet(toilet_id,mng_no,name,road_address,jibun_address) VALUES(?,?,?,?,?)",
                id, registration, name, road, lot);
        translations.synchronizeKoreanSource(id);
    }

    private void reservoir() {
        add(53616, "202647210000100002", "경천저수지 공중화장실", "", CONFLICT);
    }

    private void peter() {
        add(53883, "202659100000100170", "12사도 베드로의 집", "", "전남광주통합특별시 신안군 증도면 병풍리 기점산착장 일원");
    }

    private void sportsCenter() {
        add(53604, "202638200000100034", TRUNCATED, "경기도 의정부시 민락로 273, 민락국민체육센터 (민락동)",
                "경기도 의정부시 민락동 880 민락국민체육센터");
    }

    private void markForReview() {
        jdbc.update("""
                UPDATE facility_translation_queue SET state='REVIEW', last_error='REVIEW', is_backfill=TRUE,
                  attempts=1, due_at=UTC_TIMESTAMP(6)-INTERVAL 1 DAY
                """);
    }

    @Test void closedBudgetAllowsOnlyVerifiedFieldsAndASecondSweepDoesNotChurnCacheOrVersions() {
        sportsCenter();
        reservoir();
        peter();
        var original = repository.find(53616, "ko", false).orElseThrow();
        assertTrue(translations.saveMachineTranslation(new TranslationInput(53616, "zh-tw", "慶川水庫公共廁所",
                null, "雲地裡3 (雲地裡753-2)", original.sourceHash(), "GOOGLE_NMT_KO", "GOOGLE_NMT_KO")));
        markForReview();
        assertFalse(queue.callsRemaining());
        assertEquals(3, queue.recheckLocal());
        assertEquals(3, number("""
                SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW' AND last_error='EN_ADDR_DETAIL'
                """));
        assertEquals(15, number("""
                SELECT COUNT(*) FROM toilet_translation x JOIN toilet_translation k
                  ON k.toilet_id=x.toilet_id AND k.locale='ko' AND k.source_hash=x.source_hash
                 WHERE x.locale IN ('en','ja','zh-cn','zh-tw','zh-hk') AND x.translation_source='LOCAL_PARTIAL_V1'
                   AND x.address_translation_source='LOCAL_PARTIAL_V1' AND x.address_translation_status='PARTIAL'
                   AND x.translation_status='MACHINE_TRANSLATED' AND NOT x.manual_override AND x.reviewed_at IS NULL
                """));
        assertEquals(original, repository.find(53616, "ko", false).orElseThrow());
        assertEquals(TRUNCATED, jdbc.queryForObject("SELECT name FROM toilet WHERE toilet_id=53604", String.class));
        assertEquals(CONFLICT, jdbc.queryForObject("SELECT jibun_address FROM toilet WHERE toilet_id=53616", String.class));
        assertEquals(5, number("""
                SELECT COUNT(*) FROM toilet_translation WHERE toilet_id=53604 AND locale<>'ko'
                  AND road_address LIKE '%273%' AND jibun_address IS NULL
                """));
        assertEquals(10, number("""
                SELECT COUNT(*) FROM toilet_translation WHERE toilet_id IN (53616,53883) AND locale<>'ko'
                  AND road_address IS NULL AND jibun_address<>'' AND jibun_address NOT REGEXP '[0-9]'
                """));
        assertEquals(3, number("SELECT COUNT(*) FROM web_cache_invalidation WHERE catalog_changed AND delivered_at IS NULL"));
        int revisions = number("SELECT SUM(revision) FROM web_cache_invalidation");
        int versions = number("SELECT SUM(version) FROM toilet_translation");
        int attempts = number("SELECT SUM(attempts) FROM facility_translation_queue");
        assertEquals(0, queue.recheckLocal());
        assertEquals(revisions, number("SELECT SUM(revision) FROM web_cache_invalidation"));
        assertEquals(versions, number("SELECT SUM(version) FROM toilet_translation"));
        assertEquals(attempts, number("SELECT SUM(attempts) FROM facility_translation_queue"));
    }

    @Test void waitingEntranceNeedsTheConfirmedOfficialPointAndCompletesWithoutBudget() {
        add(49093, "202258050000100016", "원각사 입구", "전남광주통합특별시 동구 중앙로 197 (금남로4가)", "");
        jdbc.update("UPDATE toilet SET coordinate_source='COORDINATE_REVIEW' WHERE toilet_id=49093");
        jdbc.update("UPDATE facility_translation_queue SET state='WAITING',due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        assertEquals(0, queue.recheckLocal());
        jdbc.update("UPDATE toilet SET coordinate_source='ADMIN_CONFIRMED',latitude=35.1508459,longitude=126.9159115");
        assertEquals(0, queue.recheckLocal());
        assertEquals(0, number("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
        jdbc.update("UPDATE toilet SET latitude=35.1508500,longitude=126.9159100,region_revision=region_revision+1");
        assertEquals(1, queue.recheckLocal());
        assertEquals(0, number("SELECT COUNT(*) FROM facility_translation_queue"));
        assertEquals(5, number("""
                SELECT COUNT(*) FROM toilet_translation WHERE toilet_id=49093 AND locale<>'ko'
                  AND translation_source='LOCAL_VERIFIED_V1' AND address_translation_source='LOCAL_VERIFIED_V1'
                  AND address_translation_status='TRANSLATED' AND road_address LIKE '%197%'
                """));
        assertEquals(0, queue.recheckLocal());
    }

    @Test void readyCaseStaysLocalEvenWhenCallsAreAllowedAndARealCorrectionReopensTheJob() {
        FacilityTranslationQueueMySqlTest.approveMonth(jdbc);
        sportsCenter();
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        assertTrue(queue.ready(true));
        assertEquals(REVIEW, worker.runOne(true).orElseThrow());
        assertEquals(5, number("SELECT COUNT(*) FROM toilet_translation WHERE address_translation_status='PARTIAL'"));
        assertTrue(worker.runOne(true).isEmpty());
        var prior = repository.find(53604, "ko", false).orElseThrow();
        jdbc.update("UPDATE toilet SET name='민락국민체육센터 지하 1층B' WHERE toilet_id=53604");
        translations.synchronizeKoreanSource(53604);
        assertEquals(prior.sourceHash(), jdbc.queryForObject("""
                SELECT previous_hash FROM facility_translation_queue
                 WHERE state='READY' AND attempts=0 AND NOT name_unchanged AND address_unchanged
                """, String.class));
        assertFalse(repository.find(53604, "en", false).orElseThrow().current());
        assertEquals(0, queue.recheckLocal());
    }

    @Test void wrongRegistrationHiddenOrStaleSourceHasNoSideEffects() {
        sportsCenter();
        peter();
        reservoir();
        markForReview();
        jdbc.update("UPDATE toilet SET mng_no='202638200000100033' WHERE toilet_id=53604");
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_TEMPORARY' WHERE toilet_id=53883");
        jdbc.update("UPDATE toilet SET jibun_address='변경 중' WHERE toilet_id=53616");
        assertEquals(0, queue.recheckLocal());
        assertEquals(0, number("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
        assertEquals(0, number("SELECT COUNT(*) FROM web_cache_invalidation"));
    }

    @Test void protectedRowsAreNeverReplacedEvenWhenTheSourceLooksEligible() {
        peter();
        markForReview();
        String hash = repository.find(53883, "ko", false).orElseThrow().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(53883, "en", "Protected", null, "Verified area",
                hash, "MANUAL", "MANUAL"));
        translations.saveMachineTranslation(new TranslationInput(53883, "ja", "保護", null, "確認",
                hash, "GOOGLE_NMT_EN_PIVOT", "GOOGLE_NMT_EN_PIVOT"));
        jdbc.update("UPDATE toilet_translation SET reviewed_at=NOW() WHERE toilet_id=53883 AND locale='ja'");
        var manual = repository.find(53883, "en", false);
        var reviewed = repository.find(53883, "ja", false);
        queue.recheckLocal();
        assertEquals(manual, repository.find(53883, "en", false));
        assertEquals(reviewed, repository.find(53883, "ja", false));
        assertEquals(1, number("SELECT COUNT(*) FROM facility_translation_queue WHERE toilet_id=53883 AND state='REVIEW'"));
    }
}
