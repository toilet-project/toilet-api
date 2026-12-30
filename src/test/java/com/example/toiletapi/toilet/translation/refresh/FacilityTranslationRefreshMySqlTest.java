package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.TranslationInput;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import static org.mockito.Mockito.*;
import com.example.toiletapi.toilet.service.ToiletSitemapService;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class FacilityTranslationRefreshMySqlTest {
    private JdbcTemplate jdbc;
    private FacilityTranslationRefresh worker;
    private FacilityTranslationQueue queue;
    private ToiletTranslationService translations;
    private final Stub provider = new Stub();
    private final TranslationCharacterBudget budget = mock(TranslationCharacterBudget.class);

    private static final class Stub extends FacilityTranslationProvider {
        final List<String> calls = new ArrayList<>();
        String failLocale;
        String invalid;
        String badAddressLocale;
        String badAddress = "測試路 99";
        Runnable onEnglish = () -> {};
        boolean official = true;
        Stub() { super(null, null, null); }
        @Override AddressLookup lookupAddress(String korean, boolean road) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            calls.add("address");
            return official ? AddressLookup.found("Example " + korean.split(" ")[1])
                    : AddressLookup.failure(AddressIssue.MISMATCH);
        }
        @Override List<String> translate(String from, String to, List<String> values) {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            calls.add(from + "-" + to);
            if (to.equals(failLocale)) throw new IllegalStateException();
            if (to.equals("en")) onEnglish.run();
            var result = new ArrayList<String>();
            for (String field : values) {
                if (field.endsWith("12") || field.endsWith("13"))
                    result.add((to.equals("zh-tw") ? "測試路 " : "Address ") + field.substring(field.length() - 2));
                else if (to.equals("zh-tw")) result.add(invalid == null ? "測試公共廁所" : invalid);
                else result.add("Name " + to);
            }
            if (to.equals(badAddressLocale) && values.size() > 1) {
                if (to.equals("ja")) result.set(0, "テスト");
                if (to.equals("zh-cn")) result.set(0, "测试");
                result.set(1, badAddress);
            }
            return result;
        }
    }

    @BeforeEach void setup() {
        var db = FacilityTranslationQueueMySqlTest.setupDatabase();
        jdbc = new JdbcTemplate(db);
        FacilityTranslationQueueMySqlTest.approveMonth(jdbc);
        var repository = new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db));
        translations = new ToiletTranslationService(repository);
        queue = new FacilityTranslationQueue(jdbc, new TransactionTemplate(new DataSourceTransactionManager(db)),
                repository, translations, new FacilityTranslationSettings("test", "test", 100, 200));
        when(budget.reserve(anyList())).thenReturn(true);
        worker = new FacilityTranslationRefresh(queue, provider, budget);
        jdbc.update("INSERT INTO toilet (toilet_id,name,road_address) VALUES(1,'테스트 시설','모의로 12')");
        translations.synchronizeKoreanSource(1);
    }

    @Test void localPlaceRepairPreservesNamesNumbersAndProtectedTranslationsWithoutCalls() {
        for (long id = 2; id <= 7; id++) {
            jdbc.update("""
                    INSERT INTO toilet(toilet_id,name,road_address,jibun_address)
                    VALUES (?, '젓갈타운 A','전남광주통합특별시 신안군 지도읍 해제지도로 1283-24',
                            '전남광주통합특별시 신안군 지도읍 읍내리 350-8')
                    """, id);
            translations.synchronizeKoreanSource(id);
            String hash = jdbc.queryForObject("SELECT source_hash FROM toilet_translation WHERE toilet_id=? AND locale='ko'", String.class, id);
            assertTrue(translations.saveMachineTranslation(new TranslationInput(id, "zh-tw", "海鮮城 A",
                    "新安郡知島邑海濟島路1283-24", "新安郡智道邑內裡350-8", hash, "GOOGLE_NMT_KO", "GOOGLE_NMT_KO")));
        }
        jdbc.update("UPDATE toilet_translation SET manual_override=1 WHERE toilet_id=3 AND locale='zh-tw'");
        jdbc.update("UPDATE toilet_translation SET reviewed_at=NOW() WHERE toilet_id=4 AND locale='zh-tw'");
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN' WHERE toilet_id=5");
        jdbc.update("UPDATE toilet SET name='변경' WHERE toilet_id=6");
        jdbc.update("UPDATE toilet_translation SET road_address='新安郡知島邑海濟島路1283-25' WHERE toilet_id=7 AND locale='zh-tw'");
        assertEquals(1, queue.correctPlaceNames());
        assertEquals(0, queue.correctPlaceNames());
        assertEquals("海鮮城 A|新安郡智島邑海濟島路1283-24|新安郡智島邑邑內里350-8", jdbc.queryForObject(
                "SELECT CONCAT_WS('|',name,road_address,jibun_address) FROM toilet_translation WHERE toilet_id=2 AND locale='zh-tw'", String.class));
        assertEquals(5, jdbc.queryForObject("SELECT COUNT(*) FROM toilet_translation WHERE locale='zh-tw' AND road_address LIKE '%知島邑%'", Integer.class));
        assertTrue(provider.calls.isEmpty());
        verifyNoInteractions(budget);
    }

    private FacilityTranslationQueue.Outcome runDue() {
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        assertTrue(queue.ready(true));
        return worker.runOne(true).orElseThrow();
    }

    private int count(String sql) { return jdbc.queryForObject(sql, Integer.class); }

    private void duplicate() {
        jdbc.update("INSERT INTO toilet (toilet_id,name,road_address) VALUES(2,'테스트 시설','모의로 12')");
        translations.synchronizeKoreanSource(2);
        provider.calls.clear();
        clearInvocations(budget);
    }

    private FacilityTranslationQueue.Outcome runLocal() {
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        assertTrue(queue.ready(false));
        var result = worker.runOne(false).orElseThrow();
        assertTrue(provider.calls.isEmpty());
        verifyNoInteractions(budget);
        return result;
    }

    @Test void agreementBetweenThreeCurrentNamesRepairsOnlyHongKongWithNoAllocation() {
        jdbc.update("UPDATE toilet SET name='예리1'");
        translations.synchronizeKoreanSource(1);
        jdbc.update("DELETE FROM translation_month_control");
        String hash = jdbc.queryForObject("SELECT source_hash FROM toilet_translation WHERE locale='ko'", String.class);
        for (String lang : List.of("en","ja","zh-cn","zh-tw")) {
            String method = lang.equals("en") || lang.equals("zh-tw") ? "GOOGLE_NMT_KO" : "GOOGLE_NMT_EN_PIVOT";
            assertTrue(translations.saveMachineTranslation(new TranslationInput(
                    1, lang, lang.equals("ja") ? "イェリ1" : "Yeri1", lang.equals("en") ? "12 Example" : "測試路 12",
                    null, hash, method, lang.equals("en") ? "MOIS_JUSO_ORIGINAL" : method)));
        }
        assertFalse(queue.ready(true));
        assertEquals(DONE, runLocal());
        assertEquals(1, count("SELECT COUNT(*) FROM toilet_translation WHERE locale='zh-hk' AND name='Yeri1' AND version=1"));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
    }

    @Test void abbreviatedRoadRequiresCurrentAgreementAtClaimAndCommit() {
        jdbc.update("UPDATE toilet SET latitude=35,longitude=127,road_address='예시로 지하 56 (예시동)'");
        translations.synchronizeKoreanSource(1);
        jdbc.execute("ALTER TABLE toilet_region_assignment ADD source_hash VARCHAR(64),"
                + " ADD evaluated_latitude DECIMAL(10,7),ADD evaluated_longitude DECIMAL(10,7)");
        jdbc.execute("CREATE TABLE toilet_region_assessment_history (assessment_id BIGINT PRIMARY KEY,toilet_id BIGINT,"
                + " source_hash VARCHAR(64),status VARCHAR(24),reason VARCHAR(80),result_json JSON)");
        jdbc.update("INSERT INTO toilet_region_assignment VALUES(1,'1','VERIFIED',1,2,'hash',35,127)");
        String key = """
                {"roadAddress":"가상시 동구 예시로 지하 56","jibunAddress":"가상시 동구 예시동 12-3",
                 "totalCount":1,"roadSidoName":"가상시","roadSigunguName":"동구"}
                """;
        jdbc.update("""
                INSERT INTO toilet_region_assessment_history VALUES(2,1,'hash','VERIFIED','STRUCTURED_ADDRESS_CORROBORATED',?)
                """, """
                {"evidence":{"reverseAddress":%s,"addresses":[{"lookup":%s}]}}
                """.formatted(key, key));
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)");
        var job = queue.claim(false).orElseThrow();
        var source = queue.source(job).orElseThrow();
        assertEquals("가상시 동구 예시로 지하56", source.plan().road());
        assertEquals("가상시 동구 예시동 12-3", source.plan().jibun());
        jdbc.update("UPDATE toilet_region_assessment_history SET result_json=JSON_SET(result_json,"
                + "'$.evidence.reverseAddress.jibunAddress','가상시 동구 예시동 22-3')");
        assertTrue(queue.source(job).orElseThrow().plan().blocked());
        assertThrows(FacilityTranslationQueue.Superseded.class, () -> queue.reserve(source));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void shortProvinceStillRequiresNearbyVerifiedDistrictAndOfficialLookup() {
        jdbc.update("UPDATE toilet SET latitude=36.4,longitude=127.4,road_address=NULL,jibun_address='대전 서구 둔산동 12'");
        translations.synchronizeKoreanSource(1);
        jdbc.execute("ALTER TABLE toilet_region_assignment ADD evaluated_latitude DECIMAL(10,7),"
                + " ADD evaluated_longitude DECIMAL(10,7)");
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)");
        var job = queue.claim(false).orElseThrow();
        assertTrue(queue.source(job).orElseThrow().plan().blocked());
        jdbc.update("INSERT INTO toilet(toilet_id,name,latitude,longitude,jibun_address)"
                + " VALUES(2,'둘째',36.401,127.401,'대전광역시 서구 둔산동 99')");
        jdbc.update("INSERT INTO toilet_region_assignment VALUES(2,'123','VERIFIED',1,3,36.401,127.401)");
        var source = queue.source(job).orElseThrow();
        assertEquals("대전광역시 서구 둔산동 12", source.plan().jibun());
        jdbc.update("UPDATE toilet SET latitude=36.9 WHERE toilet_id=1");
        assertThrows(FacilityTranslationQueue.Superseded.class, () -> queue.reserve(source));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void unmatchedJobsWaitWithoutSpinningAndResumeOnlyWithExternalPermission() {
        assertEquals(WAITING, runLocal());
        assertFalse(queue.ready(false));
        assertTrue(queue.ready(true));
        assertTrue(worker.runOne(false).isEmpty());
        assertTrue(new FacilityTranslationRefresh(queue, null, budget).runOne(true).isEmpty());
        assertEquals(0, count("SELECT attempts FROM facility_translation_queue"));
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(DONE, worker.runOne(true).orElseThrow());
        assertEquals(5, provider.calls.size());
    }

    @Test void exactMatchReusesFourLocalesAndDerivesHongKongAtZeroBudgetWithoutCopyChains() {
        assertEquals(DONE, runDue());
        duplicate();
        jdbc.update("UPDATE facility_translation_usage SET total_calls=200");
        assertFalse(queue.ready(true));
        assertEquals(DONE, runLocal());
        assertEquals(5, translations.currentTranslations(List.of(2L)).get(2L).size());
        assertEquals(5, count("SELECT revision FROM web_cache_invalidation WHERE toilet_id=2"));
        assertEquals(4, count("SELECT COUNT(*) FROM facility_translation_reference"));
        assertEquals(200, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void priorRowsWithoutVerifiedOriginAreNotReused() {
        assertEquals(DONE, runDue());
        jdbc.update("DELETE FROM facility_translation_reference");
        duplicate();
        assertEquals(WAITING, runLocal());
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE toilet_id=2 AND locale<>'ko'"));
    }

    @Test void evenWithExternalPermissionExactReferencesTakePriorityOverNewCalls() {
        assertEquals(DONE, runDue());
        duplicate();
        assertEquals(DONE, runDue());
        assertTrue(provider.calls.isEmpty());
        verifyNoInteractions(budget);
        assertEquals(5, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void differentAddressOrAnUnverifiedPivotCannotSupplyTranslations() {
        assertEquals(DONE, runDue());
        duplicate();
        jdbc.update("UPDATE toilet SET road_address='모의로 13' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        assertEquals(WAITING, runLocal());
        assertTrue(translations.currentTranslations(List.of(2L)).isEmpty());
        jdbc.update("UPDATE toilet SET road_address='모의로 12' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        jdbc.update("DELETE FROM facility_translation_reference WHERE locale='en'");
        var hash = translations.resolve(2, "ko").text().sourceHash();
        translations.saveMachineTranslation(new TranslationInput(2,"en","Name en","Example 12",null,hash,"LEGACY"));
        assertEquals(WAITING, runLocal());
        assertTrue(translations.resolve(2, "ja").fallbackToKorean());
        assertTrue(translations.resolve(2, "zh-cn").fallbackToKorean());
        assertFalse(translations.resolve(2, "zh-tw").fallbackToKorean());
    }

    @Test void visibilityAndRawSourceAreCheckedAgainAndNewEditsWakeWaitingJobs() {
        assertEquals(DONE, runDue());
        duplicate();
        jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_TEMPORARY' WHERE toilet_id=1");
        assertEquals(WAITING, runLocal());
        jdbc.update("UPDATE toilet SET visibility_status='VISIBLE', name='다른 이름' WHERE toilet_id=1");
        jdbc.update("UPDATE toilet SET name='둘째' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        jdbc.update("UPDATE toilet SET name='테스트 시설' WHERE toilet_id=2");
        translations.synchronizeKoreanSource(2);
        jdbc.update("UPDATE facility_translation_queue SET state='REVIEW' WHERE toilet_id=1");
        assertEquals(WAITING, runLocal());
        assertTrue(translations.currentTranslations(List.of(2L)).isEmpty());
    }

    @Test void reviewedReferenceAndDependentPivotsAreNotCopied() {
        assertEquals(DONE, runDue());
        var hash = translations.resolve(1, "ko").text().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(1,"en","Manual","Road 12",null,hash,"MANUAL"));
        duplicate();
        assertEquals(WAITING, runLocal());
        assertEquals(java.util.Set.of("zh-tw","zh-hk"), translations.currentTranslations(List.of(2L)).get(2L).keySet());
    }

    @Test void changedDestinationEnglishBlocksPivotReuseAndManualValueIsPreserved() {
        assertEquals(DONE, runDue());
        duplicate();
        var hash = translations.resolve(2, "ko").text().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(2,"en","Manual","Road 12",null,hash,"MANUAL"));
        assertEquals(WAITING, runLocal());
        assertEquals("Manual", translations.resolve(2, "en").text().name());
        assertTrue(translations.resolve(2, "ja").fallbackToKorean());
        assertTrue(translations.resolve(2, "zh-cn").fallbackToKorean());
    }

    @Test void noTranslationAfterCharacterAllowanceIsExhausted() {
        when(budget.reserve(anyList())).thenReturn(false);
        assertEquals(LIMIT, runDue());
        assertEquals(List.of("address"), provider.calls);
        assertEquals(0, count("SELECT attempts FROM facility_translation_queue"));
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
    }

    @Test void visibilityChangeDuringCharacterReservationPreventsDispatch() {
        when(budget.reserve(anyList())).thenAnswer(invocation -> {
            jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_TEMPORARY',visibility_version=1");
            return true;
        });
        assertEquals(RETRY, runDue());
        assertEquals(List.of("address"), provider.calls);
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
    }

    @Test void fiveLocalesAreRefreshedWithFourNmtCallsAndOnlyOncePerRevision() {
        assertEquals(DONE, runDue());
        assertEquals(List.of("address", "ko-en", "en-ja", "en-zh-cn", "ko-zh-tw"), provider.calls);
        assertEquals(5, translations.currentTranslations(List.of(1L)).get(1L).size());
        assertEquals(5, count("SELECT revision FROM web_cache_invalidation"));
        assertEquals("MOIS_JUSO_ORIGINAL", translations.resolve(1, "en").text().addressSource());
        assertEquals("GOOGLE_NMT_EN_PIVOT", translations.resolve(1, "ja").text().source());
        var hk = translations.resolve(1, "zh-hk");
        assertFalse(hk.fallbackToKorean());
        assertEquals("測試公眾洗手間", hk.text().name());
        assertEquals("LOCAL_HK_FROM_TW_V1", hk.text().source());
        assertEquals("LOCAL_HK_FROM_TW_V1", hk.text().addressSource());
        verify(budget, times(4)).reserve(anyList());
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_queue"));
        assertFalse(queue.ready(true));
        jdbc.update("UPDATE toilet SET open_time='상시'");
        translations.synchronizeKoreanSource(1);
        assertTrue(worker.runOne(true).isEmpty());
        jdbc.update("UPDATE toilet SET name='수정 시설'");
        translations.synchronizeKoreanSource(1);
        assertTrue(translations.resolve(1, "ja").fallbackToKorean());
        assertEquals(DONE, runDue());
        assertEquals(5, count("SELECT COUNT(*) FROM toilet_translation WHERE version=2 AND locale<>'ko'"));
        assertEquals(9, count("SELECT total_calls FROM facility_translation_usage"));
        assertEquals(1, provider.calls.stream().filter("address"::equals).count());
        var sitemap = new ToiletSitemapService(jdbc);
        for (String lang : List.of("en","ja","zh-cn","zh-tw","zh-hk"))
            assertEquals(1, sitemap.entries(0,lang).size());
        provider.calls.clear();
        jdbc.update("UPDATE toilet SET road_address='모의로 13'");
        translations.synchronizeKoreanSource(1);
        assertTrue(sitemap.entries(0,"en").isEmpty());
        assertEquals(DONE, runDue());
        assertEquals(List.of("address","en-ja","en-zh-cn","ko-zh-tw"), provider.calls);
        assertEquals(5, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko' AND road_address LIKE '%13'"));
        assertEquals("測試公眾洗手間", translations.resolve(1, "zh-hk").text().name());
    }

    @Test void providerFailureFollowedByBudgetExhaustionStillCountsAsFailure() {
        provider.failLocale = "en";
        for (int i = 1; i <= 5; i++) {
            jdbc.update("UPDATE facility_translation_usage SET day_calls=98, budget_day=UTC_DATE()");
            assertEquals(RETRY, runDue());
            assertEquals(i, count("SELECT attempts FROM facility_translation_queue"));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW'"));
        assertEquals(10, provider.calls.size());
    }

    @Test void damagedKoreanMirrorCannotBeSentEvenWhenItsStoredHashMatches() {
        jdbc.update("UPDATE toilet_translation SET name='다른 원문' WHERE locale='ko'");
        assertEquals(RETRY, runDue());
        assertTrue(provider.calls.isEmpty());
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        translations.synchronizeKoreanSource(1);
        assertEquals(DONE, runDue());
    }

    @Test void coalescedEditsNeverReuseTranslationFromTwoVersionsAgo() {
        assertEquals(DONE, runDue());
        jdbc.update("UPDATE toilet SET road_address='모의로 13'");
        translations.synchronizeKoreanSource(1);
        jdbc.update("UPDATE toilet SET name='최근 시설'");
        translations.synchronizeKoreanSource(1);
        assertEquals(DONE, runDue());
        assertEquals(5, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko' AND road_address LIKE '%13'"));
    }

    @Test void retrySkipsCompletedLocalesAndKeepsValidSiblings() {
        provider.failLocale = "ja";
        assertEquals(RETRY, runDue());
        assertEquals(4, translations.currentTranslations(List.of(1L)).get(1L).size());
        provider.failLocale = null;
        provider.calls.clear();
        assertEquals(DONE, runDue());
        assertEquals(List.of("en-ja"), provider.calls);
        assertEquals(6, count("SELECT total_calls FROM facility_translation_usage"));
    }

    @Test void unconfirmedAddressNeverEntersForeignSitemapAsAnInventedValue() {
        provider.official = false;
        assertEquals(REVIEW, runDue());
        assertEquals(3, count("""
                SELECT COUNT(*) FROM toilet_translation WHERE locale IN ('en','ja','zh-cn')
                  AND road_address IS NULL AND jibun_address IS NULL AND address_translation_status='NO_RESULT'
                """));
        assertEquals(2, count("SELECT COUNT(*) FROM toilet_translation WHERE address_translation_status='TRANSLATED'"));
        var sitemap = new ToiletSitemapService(jdbc);
        assertTrue(sitemap.entries(0,"en").isEmpty());
        assertEquals(1, sitemap.entries(0,"ko").size());
        assertEquals(1, sitemap.entries(0,"zh-hk").size());
        assertFalse(queue.ready(true));
    }

    @Test void onlyRequeuedMissingAddressesAreCompletedWithoutChargingForNames() {
        provider.official = false;
        assertEquals(REVIEW, runDue());
        assertFalse(queue.ready(true));
        provider.calls.clear();
        clearInvocations(budget);
        provider.official = true;
        jdbc.update("UPDATE facility_translation_queue SET state='WAITING' WHERE state='REVIEW'");
        assertEquals(DONE, runDue());
        assertEquals(List.of("address", "en-ja", "en-zh-cn"), provider.calls);
        verify(budget, times(2)).reserve(List.of("Example 12"));
        verifyNoMoreInteractions(budget);
        assertEquals(5, count("SELECT COUNT(*) FROM toilet_translation WHERE address_translation_status='TRANSLATED'"));
        assertEquals(3, count("SELECT COUNT(*) FROM toilet_translation WHERE locale IN ('en','ja','zh-cn')"
                + " AND version=2 AND name=CONCAT('Name ',locale)"));
    }

    @Test void noMatchOnRecheckLeavesVersionAndNameAlone() {
        provider.official = false;
        assertEquals(REVIEW, runDue());
        provider.calls.clear();
        jdbc.update("UPDATE facility_translation_queue SET state='WAITING' WHERE state='REVIEW'");
        assertEquals(REVIEW, runDue());
        assertEquals(List.of("address"), provider.calls);
        assertEquals(3, count("SELECT COUNT(*) FROM toilet_translation WHERE version=1"
                + " AND address_translation_status='NO_RESULT'"));
    }

    @Test void oneDamagedTaiwanNumberHoldsBothAddressesAndHongKongUntilApprovedRecheck() {
        jdbc.update("UPDATE toilet SET jibun_address='모의동 13'");
        translations.synchronizeKoreanSource(1);
        provider.badAddressLocale = "zh-tw";
        assertEquals(REVIEW, runDue());
        assertEquals(5, provider.calls.size());
        var tw = translations.resolve(1, "zh-tw").text();
        assertEquals("測試公共廁所", tw.name());
        assertNull(tw.roadAddress());
        assertNull(tw.jibunAddress());
        assertEquals("NO_RESULT", tw.addressStatus());
        assertEquals(FacilityTranslationQueue.REJECTED_ADDRESS, tw.addressSource());
        assertTrue(translations.resolve(1, "zh-hk").fallbackToKorean());
        assertTrue(new ToiletSitemapService(jdbc).entries(0,"zh-tw").isEmpty());
        assertEquals(0, count("SELECT COUNT(*) FROM facility_translation_reference WHERE locale='zh-tw'"));
        assertFalse(queue.ready(true));
        provider.badAddressLocale = null;
        provider.calls.clear();
        clearInvocations(budget);
        jdbc.update("UPDATE facility_translation_queue SET state='WAITING' WHERE state='REVIEW'");
        assertEquals(DONE, runDue());
        assertEquals(List.of("ko-zh-tw"), provider.calls);
        verify(budget).reserve(List.of("모의로 12", "모의동 13"));
        verifyNoMoreInteractions(budget);
        var updated = translations.resolve(1, "zh-tw").text();
        assertEquals(tw.name(), updated.name());
        assertEquals("測試路 12", updated.roadAddress());
        assertEquals("測試路 13", updated.jibunAddress());
        assertEquals("測試公眾洗手間", translations.resolve(1, "zh-hk").text().name());
    }

    @Test void damagedPivotAddressDoesNotCauseAnAutomaticRetryWhenAnotherLanguageHitsItsLimit() {
        provider.badAddressLocale = "ja";
        when(budget.reserve(anyList())).thenReturn(true, true, false);
        assertEquals(REVIEW, runDue());
        assertEquals(List.of("address", "ko-en", "en-ja"), provider.calls);
        var row = translations.resolve(1, "ja").text();
        assertEquals("テスト", row.name());
        assertEquals("NO_RESULT", row.addressStatus());
        assertFalse(queue.ready(true));
        assertEquals(1, count("SELECT COUNT(*) FROM facility_translation_queue WHERE state='REVIEW'"));
    }

    @Test void unsafeAddressOrNameNeverCreatesAPartialTranslation() {
        provider.badAddressLocale = "zh-tw";
        provider.badAddress = "<b>測試路 99</b>";
        assertEquals(REVIEW, runDue());
        assertTrue(translations.resolve(1, "zh-tw").fallbackToKorean());
        provider.badAddress = "測試路 99";
        for (String name : List.of("Name", "測試 11", "남은 한글")) {
            provider.invalid = name;
            jdbc.update("UPDATE facility_translation_queue SET state='WAITING' WHERE state='REVIEW'");
            assertEquals(REVIEW, runDue());
            assertTrue(translations.resolve(1, "zh-tw").fallbackToKorean());
            assertTrue(translations.resolve(1, "zh-hk").fallbackToKorean());
        }
    }

    @Test void changedDuringFirstCallCannotPublishOrLoseNewestEvent() {
        provider.onEnglish = () -> {
            jdbc.update("UPDATE toilet SET name='더 최근 시설'");
            translations.synchronizeKoreanSource(1);
        };
        assertEquals(RETRY, runDue());
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
        assertEquals(0, count("SELECT attempts FROM facility_translation_queue"));
        provider.onEnglish = () -> {};
        assertEquals(DONE, runDue());
    }

    @Test void hiddenDuringLookupStopsAllFurtherCalls() {
        provider.onEnglish = () -> jdbc.update("UPDATE toilet SET visibility_status='HIDDEN_TEMPORARY',visibility_version=1");
        assertEquals(RETRY, runDue());
        assertEquals(DONE, runDue());
        assertEquals(2, provider.calls.size());
        assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale<>'ko'"));
    }

    @Test void staleReviewedEnglishIsProtectedAndNotUsedAsInput() {
        var hash = translations.resolve(1, "ko").text().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(1,"en","Manual","Road 12",null,hash,"MANUAL"));
        jdbc.update("UPDATE toilet SET name='수정 시설'");
        translations.synchronizeKoreanSource(1);
        assertEquals(REVIEW, runDue());
        assertEquals(List.of("ko-zh-tw"), provider.calls);
        assertEquals(1, count("SELECT COUNT(*) FROM toilet_translation WHERE locale='en' AND name='Manual' AND manual_override"));
        assertTrue(translations.resolve(1,"en").fallbackToKorean());
    }

    @Test void reviewedHongKongTranslationSurvivesRefreshAndStaleSource() {
        var hash = translations.resolve(1, "ko").text().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(1,"zh-hk","已核准","原路 12",null,hash,"MANUAL"));
        assertEquals(DONE, runDue());
        assertEquals("已核准", translations.resolve(1, "zh-hk").text().name());
        jdbc.update("UPDATE toilet SET name='수정 시설'");
        translations.synchronizeKoreanSource(1);
        assertEquals(REVIEW, runDue());
        assertTrue(translations.resolve(1, "zh-hk").fallbackToKorean());
        assertEquals(1, count("""
                SELECT COUNT(*) FROM toilet_translation WHERE locale='zh-hk' AND manual_override
                  AND name='已核准' AND road_address='原路 12' AND version=1
                """));
    }

    @Test void manuallyReviewedTaiwanValueIsNeverAnAutomaticHongKongSource() {
        var hash = translations.resolve(1, "ko").text().sourceHash();
        translations.saveReviewedTranslation(new TranslationInput(1,"zh-tw","台灣譯名","測試路 12",null,hash,"MANUAL"));
        assertEquals(REVIEW, runDue());
        assertEquals(List.of("address", "ko-en", "en-ja", "en-zh-cn"), provider.calls);
        assertTrue(translations.resolve(1, "zh-hk").fallbackToKorean());
    }

    @Test void concurrentTaiwanEditInvalidatesLocalConversionBeforeCommit() {
        var hash = translations.resolve(1, "ko").text().sourceHash();
        translations.saveMachineTranslation(new TranslationInput(1,"zh-tw","公共廁所","測試路 12",null,hash,"GOOGLE_NMT_KO"));
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND");
        var source = queue.source(queue.claim(false).orElseThrow()).orElseThrow();
        var pivot = queue.current(source, "zh-tw").orElseThrow();
        var hk = FacilityTranslationRefresh.hongKong(source, pivot, null).orElseThrow();
        translations.saveReviewedTranslation(new TranslationInput(1,"zh-tw","更新譯名","測試路 12",null,hash,"MANUAL"));
        assertThrows(FacilityTranslationQueue.Superseded.class, () -> queue.save(source, hk, Optional.empty(), pivot));
        assertTrue(translations.resolve(1, "zh-hk").fallbackToKorean());
        assertEquals(0, count("SELECT total_calls FROM facility_translation_usage"));
        verifyNoInteractions(budget);
    }

    @Test void unsafeOrAlteredResultsStayOutOfPublicRows() {
        for (String invalid : List.of("남은 한글", "Name 7", "<b>Unsafe</b>", "line\nbreak", "x".repeat(256))) {
            jdbc.update("UPDATE toilet SET name=CONCAT(name,'가')");
            translations.synchronizeKoreanSource(1);
            provider.invalid = invalid;
            assertEquals(REVIEW, runDue());
            assertEquals(0, count("SELECT COUNT(*) FROM toilet_translation WHERE locale='zh-tw'"));
        }
    }
}
