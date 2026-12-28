package com.example.toiletapi.toilet.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.toiletapi.engagement.EngagementConfiguration;
import com.example.toiletapi.global.exception.GlobalExceptionHandler;
import com.example.toiletapi.review.ReviewConfiguration;
import com.example.toiletapi.toilet.controller.PopularToiletController;
import com.example.toiletapi.toilet.dto.PopularToiletResponse.Item;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class PopularToiletServiceTest {
    private JdbcTemplate db;
    private PopularToiletService service;

    @BeforeEach
    void setUp() {
        db = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:popular-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("CREATE TABLE toilet(toilet_id BIGINT PRIMARY KEY, name VARCHAR, visibility_status VARCHAR)");
        db.execute("CREATE TABLE toilet_region_assignment(toilet_id BIGINT, sigungu_code CHAR(5), status VARCHAR)");
        db.execute("CREATE TABLE toilet_region_decision(toilet_id BIGINT, sigungu_code CHAR(5))");
        db.execute("CREATE TABLE current_toilet_region(toilet_id BIGINT PRIMARY KEY, sigungu_code CHAR(5))");
        db.execute("CREATE TABLE toilet_view_daily(toilet_id BIGINT, view_date DATE, views BIGINT)");
        db.execute("CREATE TABLE toilet_review(toilet_id BIGINT, satisfaction INT, cleanliness INT)");
        db.execute("CREATE TABLE toilet_like(toilet_id BIGINT, user_id BIGINT)");
        db.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY, status VARCHAR)");
        db.execute("CREATE TABLE toilet_translation(toilet_id BIGINT, locale VARCHAR, name VARCHAR, source_hash VARCHAR)");
        service = service(true, true);
    }

    private PopularToiletService service(boolean engagement, boolean reviews) {
        var named = new NamedParameterJdbcTemplate(db);
        var translations = new ToiletTranslationService(new ToiletTranslationRepository(named));
        var clock = Clock.fixed(Instant.parse("2026-11-30T15:00:00Z"), ZoneOffset.UTC);
        return new PopularToiletService(named, translations, clock,
                new EngagementConfiguration.Settings(engagement, "a".repeat(32), Set.of()),
                new ReviewConfiguration.ReviewSettings(reviews, 60, 10));
    }

    private void facility(long id) {
        db.update("INSERT INTO toilet VALUES(?,?,'VISIBLE')", id, "시설" + id);
        db.update("INSERT INTO toilet_region_assignment VALUES(?,'11110','VERIFIED')", id);
        db.update("INSERT INTO current_toilet_region VALUES(?,'11110')", id);
    }

    @Test
    void usesKoreanCalendarDaysAndCanonicalDistrictWithoutCountingAnOverrideTwice() {
        for (long i = 1; i <= 7; i++) {
            facility(i);
            db.update("INSERT INTO toilet_view_daily VALUES(?,'2026-12-01',?)", i, i);
        }
        db.update("INSERT INTO toilet_view_daily VALUES(1,'2026-11-01',90),(1,'2026-11-02',5),(1,'2026-12-02',90)");
        db.update("INSERT INTO toilet_region_decision VALUES(1,'11110'),(2,'11110'),(3,'22220')");
        db.update("UPDATE toilet_region_assignment SET sigungu_code='22220' WHERE toilet_id=2");
        db.update("UPDATE current_toilet_region SET sigungu_code='22220' WHERE toilet_id=3");
        db.update("DELETE FROM current_toilet_region WHERE toilet_id=4");
        db.update("UPDATE toilet SET visibility_status='HIDDEN' WHERE toilet_id=5");
        db.update("UPDATE toilet_region_assignment SET status='REVIEW' WHERE toilet_id=6");
        db.update("UPDATE toilet_view_daily SET views=0 WHERE toilet_id=7");
        db.update("INSERT INTO toilet_translation VALUES(1,'ko','시설1','new'),(1,'en','A','new'),(1,'ja','B','stale')");
        var result = service.popular("11110");
        assertEquals(List.of(new Item(1, "시설1", 6, null, Map.of("en", "A")),
                new Item(2, "시설2", 2, null, Map.of())), result.views());
        assertEquals(3, service.popular("22220").views().getFirst().id());
        assertTrue(service.popular("99999").views().isEmpty());
    }

    @Test
    void reviewsUseBothScoresForTiesAndLikesRespectActiveAccountsAndFeatureFlags() {
        for (int i = 1; i <= 4; i++) facility(i);
        db.update("UPDATE toilet SET visibility_status='HIDDEN' WHERE toilet_id=4");
        db.update("INSERT INTO app_user VALUES(1,'ACTIVE'),(2,'ACTIVE'),(3,'SUSPENDED')");
        db.update("INSERT INTO toilet_like VALUES(1,1),(1,2),(1,3),(2,3),(3,1),(4,2)");
        db.update("INSERT INTO toilet_review VALUES(1,5,1),(1,5,2),(2,4,4),(2,4,4),(3,5,5),(4,5,5)");
        var result = service.popular("11110");
        assertEquals(List.of(2L, 1L, 3L), result.reviews().stream().map(Item::id).toList());
        assertEquals(3.3, result.reviews().get(1).rating());
        assertEquals(2, result.reviews().get(1).count());
        assertEquals(List.of(new Item(1, "시설1", 2, null, Map.of()),
                new Item(3, "시설3", 1, null, Map.of())), result.likes());
        assertTrue(result.views().isEmpty());
        assertTrue(service(false, true).popular("11110").likes().isEmpty());
        assertTrue(service(true, false).popular("11110").reviews().isEmpty());
    }

    @Test
    void eachRankingIsBoundedAndTiesAreStable() {
        for (int i = 12; i >= 1; i--) {
            facility(i);
            db.update("INSERT INTO toilet_view_daily VALUES(?,'2026-12-01',4)", i);
            db.update("INSERT INTO toilet_review VALUES(?,1,1)", i);
            db.update("INSERT INTO app_user VALUES(?,'ACTIVE')", i);
            db.update("INSERT INTO toilet_like VALUES(?,?)", i, i);
        }
        var result = service.popular("11110");
        for (var ranking : List.of(result.views(), result.reviews(), result.likes())) {
            assertEquals(LongStream.rangeClosed(1, 10).boxed().toList(), ranking.stream().map(Item::id).toList());
        }
    }

    @Test
    void httpContractHasNoAuthorFieldsOrEmptyTranslationsAndRejectsInvalidScope() throws Exception {
        facility(1);
        db.update("INSERT INTO toilet_review VALUES(1,4,5)");
        var mvc = MockMvcBuilders.standaloneSetup(new PopularToiletController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        var path = "/api/v1/toilets/popular";
        mvc.perform(get(path).param("sigunguCode", "11110"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "private, no-store"))
                .andExpect(content().json("""
                        {"views":[],"reviews":[{"id":1,"name":"시설1","count":1,"rating":4.5}],"likes":[]}
                        """, org.springframework.test.json.JsonCompareMode.STRICT));
        mvc.perform(get(path)).andExpect(status().isBadRequest());
        for (String invalid : List.of("", "1111", "1111a", "11110 ", "111100", "11110,22220")) {
            mvc.perform(get(path).param("sigunguCode", invalid)).andExpect(status().isBadRequest());
        }
    }
}
