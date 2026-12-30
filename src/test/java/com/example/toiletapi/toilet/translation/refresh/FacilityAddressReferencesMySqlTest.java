package com.example.toiletapi.toilet.translation.refresh;

import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import com.example.toiletapi.toilet.translation.ToiletTranslationModels.TranslationInput;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class FacilityAddressReferencesMySqlTest {
    private static final String ROAD = "가상도 예시시 샘플로124번길 52";
    private static final String FULL = ROAD + " (예시동, 예시도서관)";
    private static final String ENGLISH = "52 Sample-ro 124beon-gil, Yesi-si, Gasang-do";
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private FacilityAddressReferences references;
    private ToiletTranslationRepository repository;
    private ToiletTranslationService translations;
    private Text ko;

    @BeforeEach void setup() {
        var db = FacilityTranslationQueueMySqlTest.setupDatabase();
        jdbc = new JdbcTemplate(db);
        tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        repository = new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db));
        references = new FacilityAddressReferences(jdbc, repository);
        translations = new ToiletTranslationService(repository);
        for (int id = 1; id <= 3; id++) {
            jdbc.update("INSERT INTO toilet(toilet_id,name,road_address) VALUES(?,?,?)", id, "예시도서관 " + id, FULL);
            jdbc.update("""
                    INSERT INTO toilet_region_assignment(toilet_id,sigungu_code,status,source_revision)
                    VALUES(?,'11000','VERIFIED',1)
                    """, id);
            translations.synchronizeKoreanSource(id);
            String hash = repository.currentSourceHash(id, false);
            assertTrue(translations.saveMachineTranslation(new TranslationInput(id, "en", "Library " + id,
                    id == 1 ? null : ENGLISH, null, hash, "GOOGLE_NMT_KO",
                    id == 1 ? "MOIS_JUSO_NO_RESULT" : "MOIS_JUSO_ORIGINAL")));
        }
        ko = repository.find(1, "ko", false).orElseThrow();
    }

    private Optional<String> match() {
        return tx.execute(status -> references.match(ko, ROAD));
    }

    @Test void agreesAcrossDistinctFacilitiesAndNeverUsesTheOthersNamesOrQuota() {
        assertEquals(Optional.of(ENGLISH), match());
        jdbc.update("UPDATE facility_translation_queue SET due_at=UTC_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE toilet_id=1");
        var queue = new FacilityTranslationQueue(jdbc, tx, repository, translations,
                new FacilityTranslationSettings("test", "test", 100, 200));
        var worker = new FacilityTranslationRefresh(queue, null, null);
        assertEquals(FacilityTranslationQueue.Outcome.WAITING, worker.runOne(false).orElseThrow());
        Text en = repository.find(1, "en", false).orElseThrow();
        assertEquals("Library 1", en.name());
        assertEquals(ENGLISH, en.roadAddress());
        assertTrue(FacilityTranslationQueue.officialPivot(en));
        assertEquals(0, jdbc.queryForObject("SELECT total_calls FROM facility_translation_usage", Integer.class));
    }

    @Test void rejectsConflictsAndSwappedRoadAndBuildingNumbersEvenWhenDigitsMatch() {
        jdbc.update("UPDATE toilet_translation SET road_address=? WHERE toilet_id=3 AND locale='en'",
                "52 Other-ro 124beon-gil, Yesi-si, Gasang-do");
        assertTrue(match().isEmpty());
        jdbc.update("UPDATE toilet_translation SET road_address=? WHERE locale='en' AND toilet_id<>1",
                "124 Sample-ro 52beon-gil, Yesi-si, Gasang-do");
        assertTrue(match().isEmpty());
    }

    @Test void aDistrictNumberInTheAnnotationMustMatchButIsNotABuildingNumber() {
        String base = "가상도 예시시 모의로 360";
        String address = base + " (예시동, 샘플3동 공공복합청사)";
        String official = "360 Moi-ro, Yesi-si, Gasang-do";
        jdbc.update("UPDATE toilet SET name='샘플3동 행정복지센터' WHERE toilet_id=1");
        jdbc.update("UPDATE toilet SET road_address=?", address);
        for (int id = 1; id <= 3; id++) {
            translations.synchronizeKoreanSource(id);
            if (id == 1) continue;
            assertTrue(translations.saveMachineTranslation(new TranslationInput(id, "en", "Example " + id,
                    official, null, repository.currentSourceHash(id, false), "FULL_GOOGLE_NMT_JUSO", "MOIS_JUSO_ORIGINAL")));
        }
        ko = repository.find(1, "ko", false).orElseThrow();
        var plan = FacilityAddressPlan.of(ko.name(), ko.roadAddress(), ko.jibunAddress());
        assertEquals(base, plan.road());
        assertEquals(Optional.of(official), tx.execute(status -> references.match(ko, plan.road())));
        jdbc.update("UPDATE toilet SET road_address=? WHERE toilet_id=3", address.replace("3동", "2동"));
        translations.synchronizeKoreanSource(3);
        assertTrue(tx.execute(status -> references.match(ko, plan.road())).isEmpty());
    }

    @Test void rejectsStaleUnverifiedHiddenReviewedOrNonidenticalSources() {
        for (String change : java.util.List.of(
                "UPDATE toilet SET visibility_status='HIDDEN_PRIVATE' WHERE toilet_id=3",
                "UPDATE toilet SET name='다른 시설' WHERE toilet_id=3",
                "UPDATE toilet SET region_revision=2 WHERE toilet_id=1",
                "UPDATE toilet_region_assignment SET status='UNKNOWN' WHERE toilet_id=2",
                "UPDATE toilet_region_assignment SET sigungu_code='12000' WHERE toilet_id=2",
                "UPDATE toilet SET jibun_address='예시동 3' WHERE toilet_id=3",
                "UPDATE toilet_translation SET name='다른 원문' WHERE toilet_id=2 AND locale='ko'",
                "UPDATE toilet_translation SET manual_override=TRUE WHERE toilet_id=2 AND locale='en'",
                "UPDATE toilet_translation SET reviewed_at=NOW() WHERE toilet_id=2 AND locale='en'",
                "UPDATE toilet_translation SET source_hash=REPEAT('0',64) WHERE toilet_id=2 AND locale='en'",
                "UPDATE toilet_translation SET address_translation_source='OTHER' WHERE toilet_id=2 AND locale='en'")) {
            tx.executeWithoutResult(status -> {
                assertEquals(1, jdbc.update(change));
                assertTrue(references.match(ko, ROAD).isEmpty(), change);
                status.setRollbackOnly();
            });
        }
    }
}
