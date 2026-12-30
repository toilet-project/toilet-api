package com.example.toiletapi.toilet.translation.refresh;

import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class FacilityRegionEvidenceMySqlTest {
    private JdbcTemplate jdbc;
    private TransactionTemplate tx;
    private ToiletTranslationRepository repository;

    @BeforeEach void setup() {
        var db = FacilityTranslationQueueMySqlTest.setupDatabase();
        jdbc = new JdbcTemplate(db);
        tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        repository = new ToiletTranslationRepository(new NamedParameterJdbcTemplate(db));
    }

    private Text koreanSource() {
        tx.executeWithoutResult(status -> new ToiletTranslationService(repository).synchronizeKoreanSource(1));
        return repository.find(1, "ko", false).orElseThrow();
    }

    private FacilityAddressPlan lockedPlan(Text ko) {
        return tx.execute(status -> FacilityRegionEvidence.plan(jdbc, ko, true));
    }

    @Test void pendingCoordinatesKeepTheEntranceUnderReviewAcrossSourceRefreshAndLockedRecheck() {
        jdbc.update("""
                INSERT INTO toilet (toilet_id, name, road_address, coordinate_source)
                VALUES (1, '원각사 입구', '전남광주통합특별시 동구 중앙로 197 (금남로4가)', 'COORDINATE_REVIEW')
                """);
        var ko = koreanSource();
        assertTrue(FacilityRegionEvidence.required(ko));
        var plan = FacilityRegionEvidence.plan(jdbc, ko, false);
        assertTrue(plan.detailReview());
        assertFalse(plan.blocked());
        assertTrue(plan.requiresConfirmation());
        assertEquals("전남광주통합특별시 동구 중앙로 197", plan.road());
        assertEquals("금남로4가", plan.locality());
        assertNull(plan.jibun());
        assertEquals(plan, lockedPlan(koreanSource()));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM toilet WHERE toilet_id=1 AND coordinate_source='COORDINATE_REVIEW'
                  AND latitude IS NULL AND longitude IS NULL
                """, Integer.class));

        jdbc.update("UPDATE toilet SET coordinate_source='VERIFIED', latitude=35.15, longitude=126.91 WHERE toilet_id=1");
        assertFalse(lockedPlan(ko).detailReview());
    }

    @Test void policeAliasNeedsTheRegisteredFacilityAndItsCurrentContactEvenWhenTheAddressDidNotChange() {
        jdbc.update("""
                INSERT INTO toilet (toilet_id, name, road_address, jibun_address, mng_no, phone_number)
                VALUES (1, '망미치안센터', '부산광역시 수영구 망미배산로30번길 34, 망미2치안센터 (망미동)',
                        '부산광역시 수영구 망미동 451-2 망미2치안센터', '202633800000100012', '051-761-0113')
                """);
        var ko = koreanSource();
        assertTrue(FacilityRegionEvidence.required(ko));
        var plan = FacilityRegionEvidence.plan(jdbc, ko, false);
        assertTrue(plan.requiresAliasEvidence());
        assertTrue(plan.requiresConfirmation());
        assertFalse(plan.blocked());
        assertFalse(plan.detailReview());
        assertEquals("부산광역시 수영구 망미배산로30번길 34", plan.road());
        assertEquals("부산광역시 수영구 망미동 451-2", plan.jibun());
        assertEquals(plan, lockedPlan(ko));

        jdbc.update("UPDATE toilet SET mng_no='202633800000100013' WHERE toilet_id=1");
        assertTrue(lockedPlan(ko).blocked());
        jdbc.update("UPDATE toilet SET mng_no='202633800000100012', phone_number='051-761-0114' WHERE toilet_id=1");
        assertTrue(lockedPlan(ko).blocked());
        jdbc.update("UPDATE toilet SET phone_number=NULL WHERE toilet_id=1");
        assertTrue(FacilityRegionEvidence.plan(jdbc, ko, false).blocked());
        jdbc.update("UPDATE toilet SET phone_number='0517610113' WHERE toilet_id=1");
        assertEquals(plan, lockedPlan(ko));
    }
}
