package com.example.toiletapi.announcement;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.toiletapi.auth.config.OAuthLoginSuccessHandler;
import com.example.toiletapi.auth.config.SecurityConfig;
import com.example.toiletapi.auth.model.AuditAction;
import com.example.toiletapi.auth.service.AuditLogService;
import com.example.toiletapi.global.config.CorsConfig;
import com.example.toiletapi.global.time.KoreanTime;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

@WebMvcTest(value = {AnnouncementController.class, AdminAnnouncementController.class}, properties = {
        "spring.security.oauth2.client.registration.google.client-id=test-google-client",
        "spring.security.oauth2.client.registration.google.client-secret=test-google-secret",
        "spring.security.oauth2.client.registration.kakao.client-id=test-kakao-client",
        "spring.security.oauth2.client.registration.kakao.client-secret=test-kakao-secret"
})
@Import({SecurityConfig.class, CorsConfig.class, AnnouncementService.class, AnnouncementTest.Storage.class})
class AnnouncementTest {
    private static final String PUBLIC = "/api/v1/announcements";
    private static final String SEARCH = PUBLIC + "/search";
    private static final String ADMIN = "/api/admin/v1/announcements";
    private static final String ORIGIN = "https://admin.geupddong.com";
    private static final String DRAFT = """
            {"title":"  공지  ","content":"첫 줄\\r\\n다음 줄","visible":false}
            """;
    private static final String PUBLISH = """
            {"title":"공지","content":"공개 본문","visible":true,"version":0}
            """;
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired AnnouncementService service;
    @Autowired DataSourceTransactionManager transactions;
    @MockitoBean AuditLogService audit;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean OAuthLoginSuccessHandler loginSuccess;

    @TestConfiguration
    @EnableTransactionManagement
    static class Storage {
        @Bean JdbcTemplate jdbcTemplate() {
            var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource("db/migration/V47__home_announcements.sql"),
                    new ClassPathResource("db/migration/V50__announcement_revision.sql"),
                    new ClassPathResource("db/migration/V51__announcement_image_and_views.sql"),
                    new ClassPathResource("db/migration/V53__announcement_translations.sql")).execute(db);
            var jdbc = new JdbcTemplate(db);
            jdbc.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY,status VARCHAR(30),auth_version BIGINT)");
            jdbc.execute("CREATE TABLE user_role(user_id BIGINT,role VARCHAR(30))");
            return jdbc;
        }

        @Bean DataSourceTransactionManager transactionManager(JdbcTemplate jdbc) {
            return new DataSourceTransactionManager(jdbc.getDataSource());
        }
    }

    private void resetNotices() {
        jdbc.update("DELETE FROM announcement");
        jdbc.execute("ALTER TABLE announcement ALTER COLUMN announcement_id RESTART WITH 1");
    }

    @BeforeEach void setup() {
        resetNotices();
        jdbc.update("UPDATE announcement_revision SET revision = revision + 1");
        jdbc.update("DELETE FROM app_user");
        jdbc.update("DELETE FROM user_role");
        jdbc.update("INSERT INTO app_user VALUES (1,'ACTIVE',2)");
        jdbc.update("INSERT INTO user_role VALUES (1,'ADMIN')");
        for (String role : List.of("USER", "ADMIN")) {
            when(decoder.decode(role)).thenReturn(Jwt.withTokenValue(role).header("alg", "HS256").subject("1")
                    .claim("roles", List.of(role)).claim("auth_version", 2).issuedAt(Instant.now())
                    .expiresAt(Instant.now().plusSeconds(60)).build());
        }
    }

    @Test void draftPublicationCorrectionAndHidingAreReflectedWithoutLeakingPrivateFields() throws Exception {
        var cookie = new Cookie("geupddong_access", "ADMIN");
        mvc.perform(post(ADMIN).cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(DRAFT))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(1)).andExpect(jsonPath("$.title").value("공지"))
                .andExpect(jsonPath("$.content").value("첫 줄\n다음 줄")).andExpect(jsonPath("$.visible").value(false))
                .andExpect(jsonPath("$.publishedAt").isEmpty()).andExpect(jsonPath("$.version").value(0));
        verify(audit).record(1L, AuditAction.ANNOUNCEMENT_CREATED, "ANNOUNCEMENT", 1L, Map.of("visible", false));
        mvc.perform(get(PUBLIC)).andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isNotFound());
        mvc.perform(get(ADMIN).cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].visible").value(false))
                .andExpect(jsonPath("$.items[0].content").doesNotExist()).andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
        mvc.perform(get(ADMIN + "/1").cookie(cookie)).andExpect(status().isOk()).andExpect(jsonPath("$.content").exists());
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(PUBLISH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.visible").value(true));
        mvc.perform(get(PUBLIC)).andExpect(status().isOk()).andExpect(jsonPath("$[0].title").value("공지"))
                .andExpect(jsonPath("$[0].content").doesNotExist()).andExpect(jsonPath("$[0].version").doesNotExist())
                .andExpect(jsonPath("$[0].publishedAt", org.hamcrest.Matchers.endsWith("+09:00")));
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isOk()).andExpect(jsonPath("$.content").value("공개 본문"))
                .andExpect(jsonPath("$.visible").doesNotExist()).andExpect(jsonPath("$.updatedAt").doesNotExist())
                .andExpect(jsonPath("$.version").doesNotExist()).andExpect(header().string("Cache-Control", "no-store"));
        var published = service.published(1).publishedAt();
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json").content(PUBLISH))
                .andExpect(status().isConflict());
        mvc.perform(put(ADMIN + "/2").header("Authorization", "Bearer ADMIN").contentType("application/json").content(PUBLISH))
                .andExpect(status().isNotFound());
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json")
                .content(PUBLISH.replace("true", "false").replace("0", "1"))).andExpect(status().isOk());
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isNotFound());
        mvc.perform(get(PUBLIC)).andExpect(content().json("[]"));
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json")
                .content(PUBLISH.replace("0", "2").replace("공개", "새"))).andExpect(status().isOk());
        assertEquals(published, service.published(1).publishedAt());
        assertEquals("새 본문", service.published(1).content());
        verify(audit).record(1L, AuditAction.ANNOUNCEMENT_UPDATED, "ANNOUNCEMENT", 1L, Map.of("visible", true, "version", 3L));
    }

    @Test void onlyCurrentAdministratorsCanManageAndOnlyAdminOriginCanWriteWithCookies() throws Exception {
        mvc.perform(get(ADMIN)).andExpect(status().isUnauthorized());
        mvc.perform(get(ADMIN + "/1").header("Authorization", "Bearer USER")).andExpect(status().isForbidden());
        mvc.perform(post(ADMIN).header("Authorization", "Bearer USER").contentType("application/json").content(DRAFT))
                .andExpect(status().isForbidden());
        var cookie = new Cookie("geupddong_access", "ADMIN");
        mvc.perform(post(ADMIN).cookie(cookie).contentType("application/json").content(DRAFT)).andExpect(status().isForbidden());
        for (String origin : List.of("https://geupddong.com", "https://preview.geupddong.com")) {
            mvc.perform(post(ADMIN).cookie(cookie).header("Origin", origin).contentType("application/json").content(DRAFT))
                    .andExpect(status().isForbidden());
        }
        jdbc.update("DELETE FROM user_role");
        mvc.perform(get(ADMIN).cookie(cookie)).andExpect(status().isForbidden());
        mvc.perform(post(ADMIN).cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(DRAFT))
                .andExpect(status().isForbidden());
        jdbc.update("UPDATE app_user SET auth_version = 3");
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(PUBLISH))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(audit);
    }

    @Test void publicListIsBoundedSortedByFirstPublicationAndAdminPagesIncludeDrafts() throws Exception {
        var now = LocalDateTime.of(2026, 1, 2, 12, 0);
        for (int i = 1; i <= 23; i++) {
            jdbc.update("INSERT INTO announcement (title, content, visible, published_at, updated_at) VALUES (?,?,?,?,?)",
                    "공지 " + i, "내용", i != 23, i == 1 ? now.plusDays(1) : now, now);
        }
        var rows = service.recent();
        assertEquals(20, rows.size());
        mvc.perform(get(PUBLIC).param("size", "4")).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4)).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(PUBLIC)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(20));
        for (String size : List.of("", "-1", "0", "21", "1.5")) {
            mvc.perform(get(PUBLIC).param("size", size)).andExpect(status().isBadRequest());
        }
        mvc.perform(get(PUBLIC).param("size", "4", "5")).andExpect(status().isBadRequest());
        mvc.perform(get(PUBLIC).param("q", "제목")).andExpect(status().isBadRequest());
        assertEquals(1, rows.getFirst().id());
        assertEquals(22, rows.get(1).id());
        mvc.perform(get(SEARCH)).andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0)).andExpect(jsonPath("$.size").value(8))
                .andExpect(jsonPath("$.totalPages").value(3)).andExpect(jsonPath("$.totalElements").value(22))
                .andExpect(jsonPath("$.items.length()").value(8)).andExpect(jsonPath("$.items[0].id").value(1))
                .andExpect(jsonPath("$.items[1].id").value(22)).andExpect(jsonPath("$.items[0].content").doesNotExist())
                .andExpect(jsonPath("$.items[0].version").doesNotExist()).andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get(SEARCH).param("page", "01").param("size", "20")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.items[0].id").value(3))
                .andExpect(jsonPath("$.items[1].id").value(2)).andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(get(SEARCH).param("page", "2147483647").param("size", "20")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty()).andExpect(jsonPath("$.totalElements").value(22));
        mvc.perform(get(ADMIN + "?size=10&page=2").header("Authorization", "Bearer ADMIN")).andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(3)).andExpect(jsonPath("$.items[0].id").value(3))
                .andExpect(jsonPath("$.totalPages").value(3)).andExpect(jsonPath("$.totalElements").value(23));
        mvc.perform(get(ADMIN + "?size=51").header("Authorization", "Bearer ADMIN")).andExpect(status().isBadRequest());
    }

    @Test void futureAnnouncementsRemainPrivateUntilPublicationEvenWithAFutureDateFilter() throws Exception {
        var future = KoreanTime.now().plusDays(1);
        jdbc.update("INSERT INTO announcement (title, content, visible, published_at, updated_at) VALUES (?,?,?,?,?)",
                "예정 공지", "내용", true, future, KoreanTime.now());
        mvc.perform(get(PUBLIC)).andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get(SEARCH).param("to", "9999-12-31")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0)).andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isNotFound());
        mvc.perform(get(ADMIN + "/1").header("Authorization", "Bearer ADMIN")).andExpect(status().isOk());
    }

    @Test void searchFiltersBothTextFieldsLiterallyAndIncludesTheFullKoreanCalendarDay() throws Exception {
        var start = LocalDateTime.of(2025, 12, 28, 0, 0);
        var end = start.plusDays(1).minusNanos(1000);
        for (var time : List.of(start.minusNanos(1000), start, end, start.plusDays(1))) {
            jdbc.update("INSERT INTO announcement (title, content, visible, published_at, updated_at) VALUES (?,?,?,?,?)",
                    time.equals(start) ? "Home 100%" : "공지", time.equals(end) ? "HoMe_설명\\경로" : "Home",
                    true, time, time);
        }
        jdbc.update("INSERT INTO announcement (title, content, visible, published_at, updated_at) VALUES (?,?,?,?,?)",
                "Home 비공개", "HoMe_설명", false, start, start);
        mvc.perform(get(SEARCH).param("q", "\uFEFF hOme\u00a0").param("from", "2025-12-28").param("to", "2025-12-28"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].id").value(3)).andExpect(jsonPath("$.items[1].id").value(2));
        mvc.perform(get(SEARCH).param("q", "%")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].id").value(2));
        for (String term : List.of("_", "\\", "설명")) {
            mvc.perform(get(SEARCH).param("q", term)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].id").value(3));
        }
        mvc.perform(get(SEARCH).param("q", "  ").param("from", "2025-12-29")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].id").value(4));
        mvc.perform(get(SEARCH).param("to", "2025-12-27")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].id").value(1));
        mvc.perform(get(SEARCH).param("from", "1000-01-01").param("to", "9999-12-31")).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(4));
        mvc.perform(get(SEARCH).param("q", "공개")).andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0)).andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test void searchRejectsAmbiguousOrOutOfBoundsParameters() throws Exception {
        for (String key : List.of("q", "page", "size", "from", "to")) {
            mvc.perform(get(SEARCH).param(key, "1", "1")).andExpect(status().isBadRequest());
        }
        for (String number : List.of("-1", "1.0", "", "2147483648")) {
            mvc.perform(get(SEARCH).param("page", number)).andExpect(status().isBadRequest());
        }
        for (String date : List.of("", "0999-01-01", "2026-02-29", "2026-7-2", "2026-01-01T00:00:00")) {
            mvc.perform(get(SEARCH).param("from", date)).andExpect(status().isBadRequest());
        }
        mvc.perform(get(SEARCH).param("to", "2025-01-01").param("from", "2025-01-02")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("size", "0")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("size", "21")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("visible", "false")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("q", "두\n줄")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("q", "가".repeat(101))).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("q", "  " + "가".repeat(100) + " ")).andExpect(status().isOk());
    }

    @Test void migrationOnlyRetitlesTheUneditedSeedAndKeepsItsContentAndPublication() {
        var launch = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V48__home_launch_announcement.sql"));
        var update = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V49__retitle_home_launch_announcement.sql"));
        var db = jdbc.getDataSource();
        // H2 rounds CURRENT_TIMESTAMP(6) independently of the JVM clock. Freeze public
        // reads beyond the seed instant so a sub-millisecond rounding gap cannot hide it.
        try (var time = mockStatic(KoreanTime.class)) {
            var now = LocalDateTime.now(java.time.ZoneId.of("Asia/Seoul")).plusMinutes(1);
            time.when(KoreanTime::now).thenReturn(now);
            verifyLaunchMigration(launch, update, db);
        }
    }

    private void verifyLaunchMigration(ResourceDatabasePopulator launch, ResourceDatabasePopulator update,
                                       javax.sql.DataSource db) {
        launch.execute(db);
        launch.execute(db);
        var original = service.published(1);
        var duplicate = service.published(2);
        update.execute(db);
        var changed = service.published(1);
        assertEquals("[업데이트]26.12.28 신규 기능 추가", changed.title());
        assertEquals(original.content(), changed.content());
        assertEquals(original.publishedAt(), changed.publishedAt());
        assertEquals(duplicate, service.published(2));
        assertEquals(1, service.detail(decoder.decode("ADMIN"), 1).version());

        for (String edit : List.of("version=2", "title='편집한 제목'", "content='편집한 내용'")) {
            resetNotices();
            launch.execute(db);
            jdbc.update("UPDATE announcement SET " + edit);
            var edited = service.published(1);
            update.execute(db);
            assertEquals(edited, service.published(1));
        }
    }

    @Test void homeGuideMigrationPreservesAdminEditsAndOriginalPublication() {
        var launch = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V48__home_launch_announcement.sql"),
                new ClassPathResource("db/migration/V49__retitle_home_launch_announcement.sql"));
        var guide = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V52__home_launch_guide.sql"));
        var db = jdbc.getDataSource();
        var admin = decoder.decode("ADMIN");
        launch.execute(db);
        var original = service.detail(admin, 1);
        var revision = jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class);
        guide.execute(db);
        var updated = service.detail(admin, 1);
        assertEquals(original.publishedAt(), updated.publishedAt());
        assertEquals("[업데이트]26.12.28 급똥 홈이 생겼어요", updated.title());
        assertEquals(2, updated.version());
        assertTrue(updated.content().contains("](/notices/home-20261228/nearest.png)"));
        assertEquals(revision + 1, jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class));
        guide.execute(db);
        assertEquals(updated, service.detail(admin, 1));
        for (String edit : List.of("version=2", "visible=FALSE", "title='편집한 제목'", "content='편집한 내용'")) {
            resetNotices();
            launch.execute(db);
            jdbc.update("UPDATE announcement SET " + edit);
            var edited = service.detail(admin, 1);
            guide.execute(db);
            assertEquals(edited, service.detail(admin, 1));
        }
    }

    @Test void localizedGuideUpdatesOnlyTheUntouchedVersionAndPreservesExistingTranslations() {
        var launch = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V48__home_launch_announcement.sql"),
                new ClassPathResource("db/migration/V49__retitle_home_launch_announcement.sql"),
                new ClassPathResource("db/migration/V52__home_launch_guide.sql"));
        var localize = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V54__localized_home_guide.sql"));
        var db = jdbc.getDataSource();
        var admin = decoder.decode("ADMIN");
        launch.execute(db);
        var original = service.detail(admin, 1);
        assertEquals(2, original.version());
        localize.execute(db);
        var localized = service.detail(admin, 1);
        assertEquals(3, localized.version());
        assertEquals("[업데이트]26.12.28 신규 기능 추가", localized.title());
        assertEquals("[Update] Dec 28, 2026 · New features", localized.translations().get("en").title());
        assertEquals(original.publishedAt(), localized.publishedAt());
        assertTrue(localized.content().contains("휴대폰에서는"));
        assertEquals(AnnouncementTranslation.LANGUAGES, localized.translations().keySet());
        for (var entry : localized.translations().entrySet()) {
            var visible = service.published(1, entry.getKey());
            assertEquals(entry.getValue().title(), visible.title());
            assertEquals(entry.getValue().content(), visible.content());
            assertNotEquals(localized.title(), visible.title());
        }
        localize.execute(db);
        assertEquals(localized, service.detail(admin, 1));
        for (String edit : List.of("UPDATE announcement SET version=3", "UPDATE announcement SET visible=FALSE",
                "UPDATE announcement SET title='편집한 제목'", "UPDATE announcement SET content='편집한 내용'",
                "INSERT INTO announcement_translation (announcement_id,locale,title,content) VALUES(1,'en','Edited','Body')")) {
            resetNotices();
            launch.execute(db);
            jdbc.update(edit);
            var edited = service.detail(admin, 1);
            localize.execute(db);
            assertEquals(edited, service.detail(admin, 1));
        }
    }

    @Test void homeGuideUsesTheDecember29KoreanPublicationDateInAllLanguages() {
        var seed = new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V48__home_launch_announcement.sql"),
                new ClassPathResource("db/migration/V49__retitle_home_launch_announcement.sql"),
                new ClassPathResource("db/migration/V52__home_launch_guide.sql"),
                new ClassPathResource("db/migration/V54__localized_home_guide.sql"));
        var date = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V55__date_home_launch_notice.sql"));
        var db = jdbc.getDataSource();
        var admin = decoder.decode("ADMIN");
        seed.execute(db);
        jdbc.update("UPDATE announcement SET view_count=23");
        var original = service.detail(admin, 1);
        var revision = jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class);
        date.execute(db);
        var changed = service.detail(admin, 1);
        assertEquals("[업데이트]26.12.29 신규 기능 추가", changed.title());
        assertEquals(Instant.parse("2026-12-28T15:00:00Z"), changed.publishedAt().toInstant());
        assertEquals(original.content(), changed.content());
        assertEquals(23, changed.viewCount());
        assertEquals(4, changed.version());
        assertEquals(AnnouncementTranslation.LANGUAGES, changed.translations().keySet());
        changed.translations().forEach((locale, translation) -> {
            var prior = original.translations().get(locale);
            assertEquals(prior.title().replace("28", "29"), translation.title());
            assertEquals(prior.content(), translation.content());
        });
        date.execute(db);
        assertEquals(changed, service.detail(admin, 1));
        assertEquals(revision + 1, jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class));

        for (String edit : List.of("UPDATE announcement SET version=4", "UPDATE announcement SET visible=FALSE",
                "UPDATE announcement SET title='편집한 제목'", "UPDATE announcement SET content='편집한 내용'",
                "UPDATE announcement_translation SET title='Edited' WHERE locale='en'",
                "DELETE FROM announcement_translation WHERE locale='zh-HK'")) {
            resetNotices();
            seed.execute(db);
            jdbc.update(edit);
            var edited = service.detail(admin, 1);
            date.execute(db);
            assertEquals(edited, service.detail(admin, 1));
        }
    }

    @Test void invalidInputsCannotPublishOrOverwrite() throws Exception {
        for (String body : List.of("", DRAFT.replace("공지", " "), DRAFT.replace("공지", "이름\\n두 줄"),
                DRAFT.replace("공지", "가".repeat(101)), DRAFT.replace("첫 줄", "가".repeat(5001)),
                DRAFT.replace("false", "1"), DRAFT.replace("false", "\"true\""), DRAFT.replace("false", "false,\"visible\":true"),
                DRAFT + DRAFT, PUBLISH)) {
            mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        for (String body : List.of(DRAFT, PUBLISH.replace("0", "0.5"), PUBLISH.replace("0", "-1"))) {
            mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json").content(body))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json").content("x".repeat(33000)))
                .andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(audit);
    }

    private static String withImage(String json, String image) {
        return json.strip().replaceFirst("\\}$", java.util.regex.Matcher.quoteReplacement(",\"image\":" + image + "}"));
    }

    private static String image(String format, int width, int height) throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        var source = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        assertTrue(javax.imageio.ImageIO.write(source, format, bytes));
        bytes.write("<script>tail</script>".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return "{\"src\":\"data:image/" + format + ";base64," + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray())
                + "\",\"alt\":\"  지도 예시  \"}";
    }

    @Test void onlyDetailsIncludeTheSanitizedImageAndOlderEditorsPreserveIt() throws Exception {
        String png = image("png", 5, 3);
        var cookie = new Cookie("geupddong_access", "ADMIN");
        mvc.perform(post(ADMIN).cookie(cookie).header("Origin", ORIGIN).contentType("application/json")
                        .content(withImage(DRAFT, png)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.image.alt").value("지도 예시"));
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isNotFound());
        var file = jdbc.queryForObject("SELECT image_bytes FROM announcement", byte[].class);
        assertEquals(5, javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(file)).getWidth());
        assertFalse(new String(file, java.nio.charset.StandardCharsets.ISO_8859_1).contains("<script>"));
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(PUBLISH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.image.alt").value("지도 예시"));
        mvc.perform(get(PUBLIC + "/1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.image.src").value("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(file)))
                .andExpect(jsonPath("$.image.alt").value("지도 예시"));
        mvc.perform(get(PUBLIC)).andExpect(jsonPath("$[0].image").doesNotHaveJsonPath());
        mvc.perform(get(SEARCH)).andExpect(jsonPath("$.items[0].image").doesNotHaveJsonPath());
        mvc.perform(get(ADMIN).cookie(cookie)).andExpect(jsonPath("$.items[0].image").doesNotHaveJsonPath());
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json")
                        .content(withImage(PUBLISH, "null"))).andExpect(status().isConflict());
        assertNotNull(service.published(1).image());
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json")
                        .content(withImage(PUBLISH.replace("0", "1"), image("jpeg", 3, 4))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.image.src", org.hamcrest.Matchers.startsWith("data:image/jpeg;base64,")));
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json")
                        .content(withImage(PUBLISH.replace("0", "2"), "null"))).andExpect(status().isOk());
        assertNull(service.published(1).image());
        assertNull(jdbc.queryForObject("SELECT image_alt FROM announcement", String.class));
    }

    @Test void invalidImagesNeverBecomePublic() throws Exception {
        String png = image("png", 1, 1);
        for (String invalid : List.of(png.replace("지도 예시", " "), png.replace("지도 예시", "가".repeat(101)),
                png.replace("png", "jpeg"), png.replace("png", "svg+xml"), image("png", 2401, 1),
                png.replace("data:image/", "https://"), png.replace("src", "url"), "[]", "true",
                "{\"src\":\"data:image/png;base64,AAAA\",\"alt\":\"설명\"}")) {
            mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json")
                            .content(withImage(DRAFT, invalid))).andExpect(status().isBadRequest());
        }
        String padded = "{\"src\":\"data:image/png;base64," + "A".repeat(700000) + "\",\"alt\":\"설명\"}";
        mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json")
                        .content(withImage(DRAFT, padded))).andExpect(status().isPayloadTooLarge());
        verifyNoInteractions(audit);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder view(long id, UUID receipt) {
        return post(PUBLIC + "/" + id + "/views").header("Origin", "https://geupddong.com")
                .header("User-Agent", "Mozilla/5.0").contentType("application/json")
                .content("{\"sessionId\":\"" + receipt + "\"}");
    }

    @Test void viewsCountPublishedNoticesOnceAndSortWithinSearchFilters() throws Exception {
        var now = KoreanTime.now().minusMinutes(1);
        for (int i = 1; i <= 4; i++) {
            jdbc.update("INSERT INTO announcement (title,content,visible,published_at,updated_at) VALUES (?,?,?,?,?)",
                    "공지 " + i, "본문", i != 3, i == 4 ? now.plusDays(1) : now, now);
        }
        var admin = decoder.decode("ADMIN");
        var date = now.toLocalDate().toString();
        mvc.perform(get(SEARCH)).andExpect(jsonPath("$.items[0].id").value(2));
        mvc.perform(get(SEARCH).param("sort", "views")).andExpect(jsonPath("$.items[0].id").value(2));
        mvc.perform(get(PUBLIC + "/1")).andExpect(jsonPath("$.viewCount").value(0));
        mvc.perform(get(PUBLIC + "/1")).andExpect(jsonPath("$.viewCount").value(0));
        var receipt = UUID.randomUUID();
        for (int i = 0; i < 2; i++) {
            mvc.perform(view(1, receipt)).andExpect(status().isNoContent())
                    .andExpect(header().string("Cache-Control", "no-store"));
        }
        for (int id : List.of(3, 4, 5)) mvc.perform(view(id, UUID.randomUUID())).andExpect(status().isNotFound());
        assertEquals(1, service.published(1).viewCount());
        assertEquals(0, service.detail(admin, 1).version());
        assertEquals(1, service.detail(admin, 1).viewCount());
        mvc.perform(get(SEARCH).param("sort", "views")).andExpect(jsonPath("$.items[0].id").value(1))
                .andExpect(jsonPath("$.items[0].viewCount").value(1)).andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get(SEARCH).param("sort", "views").param("q", "본문").param("from", date).param("to", date)
                        .param("size", "1").param("page", "1"))
                .andExpect(jsonPath("$.items[0].id").value(2)).andExpect(jsonPath("$.items[0].viewCount").value(0));
        mvc.perform(get(SEARCH)).andExpect(jsonPath("$.items[0].id").value(2));
        mvc.perform(get(SEARCH).param("sort", "desc")).andExpect(status().isBadRequest());
        mvc.perform(get(SEARCH).param("sort", "views", "views")).andExpect(status().isBadRequest());
        verifyNoInteractions(audit);
    }

    @Test void viewsRejectOtherOriginsAndOversizedEventsAndIgnoreRobots() throws Exception {
        String path = PUBLIC + "/1/views";
        mvc.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isForbidden());
        mvc.perform(post(path).header("Origin", ORIGIN).contentType("application/json").content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(post(path).header("Origin", "https://geupddong.com").header("User-Agent", "Googlebot")
                .contentType("application/json").content("{}")).andExpect(status().isNoContent());
        mvc.perform(view(1, UUID.randomUUID()).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(view(1, UUID.randomUUID()).content("x".repeat(1025))).andExpect(status().isPayloadTooLarge());
        var views = new AnnouncementViews();
        var receipt = UUID.randomUUID();
        assertTrue(views.claim(receipt, 0));
        assertFalse(views.claim(receipt, 1));
        assertTrue(views.claim(receipt, 1_800_000));
        for (int i = 1; i < 1000; i++) assertTrue(views.claim(UUID.randomUUID(), 1_800_000));
        var blocked = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> views.claim(UUID.randomUUID(), 1_800_001));
        assertEquals(429, blocked.getStatusCode().value());
    }

    private static final String EN_JA = """
            {"en":{"title":"  What's new  ","content":"First line\\r\\nDetails", "imageAlt":"Nearby toilets"},
             "ja":{"title":"お知らせ","content":"使い方"}}
            """;

    private static String translated(String body, String translations) {
        String json = body.strip();
        return json.substring(0, json.length() - 1) + ",\"translations\":" + translations + "}";
    }

    @Test void localizedNoticesFallbackOnlyWhenMissingAndNeverExposeOtherLanguages() throws Exception {
        var cookie = new Cookie("geupddong_access", "ADMIN");
        String draft = translated(withImage(DRAFT, image("png", 1, 1)), EN_JA);
        mvc.perform(post(ADMIN).cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(draft))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translations.en.title").value("What's new"))
                .andExpect(jsonPath("$.translations.en.content").value("First line\nDetails"))
                .andExpect(jsonPath("$.translations.en.imageAlt").value("Nearby toilets"))
                .andExpect(jsonPath("$.translations.ja.imageAlt").doesNotHaveJsonPath());
        mvc.perform(get(PUBLIC + "/1").param("locale", "en")).andExpect(status().isNotFound());
        mvc.perform(get(PUBLIC).param("locale", "ja")).andExpect(content().json("[]"));
        mvc.perform(get(SEARCH).param("locale", "en").param("q", "details")).andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(put(ADMIN + "/1").cookie(cookie).header("Origin", ORIGIN).contentType("application/json").content(PUBLISH))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translations.ja.title").value("お知らせ"));
        mvc.perform(get(ADMIN + "/1").cookie(cookie)).andExpect(jsonPath("$.translations.en.title").value("What's new"));
        mvc.perform(get(ADMIN).cookie(cookie)).andExpect(jsonPath("$.items[0].translations").doesNotHaveJsonPath());
        mvc.perform(get(PUBLIC + "/1").param("locale", "en"))
                .andExpect(jsonPath("$.title").value("What's new")).andExpect(jsonPath("$.content").value("First line\nDetails"))
                .andExpect(jsonPath("$.image.alt").value("Nearby toilets"))
                .andExpect(jsonPath("$.translations").doesNotHaveJsonPath());
        mvc.perform(get(PUBLIC + "/1").param("locale", "ja"))
                .andExpect(jsonPath("$.title").value("お知らせ")).andExpect(jsonPath("$.image.alt").value("지도 예시"));
        for (String language : List.of("ko", "zh-CN", "zh-TW", "zh-HK")) {
            mvc.perform(get(PUBLIC + "/1").param("locale", language))
                    .andExpect(jsonPath("$.title").value("공지")).andExpect(jsonPath("$.content").value("공개 본문"))
                    .andExpect(jsonPath("$.image.alt").value("지도 예시"));
        }
        mvc.perform(get(SEARCH).param("locale", "en").param("q", "DETAILS").param("sort", "views"))
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].title").value("What's new"));
        mvc.perform(get(SEARCH).param("locale", "en").param("q", "공개 본문"))
                .andExpect(jsonPath("$.totalElements").value(0));
        mvc.perform(get(SEARCH).param("locale", "zh-CN").param("q", "공개 본문"))
                .andExpect(jsonPath("$.totalElements").value(1)).andExpect(jsonPath("$.items[0].title").value("공지"));
    }

    @Test void translatedCacheEntriesAreIsolatedAndSuccessfulUpdatesReplaceOnlySubmittedTranslations() throws Exception {
        String regionTitles = """
                {"zh-CN":{"title":"新功能","content":"简体"},
                 "zh-TW":{"title":"最新消息","content":"繁體"},
                 "zh-HK":{"title":"新消息","content":"香港"}}
                """;
        String saved = translated(DRAFT.replace("false", "true"), regionTitles);
        mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json").content(saved))
                .andExpect(status().isOk());
        var titles = Map.of("ko", "공지", "en", "공지", "ja", "공지", "zh-CN", "新功能", "zh-TW", "最新消息", "zh-HK", "新消息");
        for (var entry : titles.entrySet()) {
            mvc.perform(get(PUBLIC).param("locale", entry.getKey()).param("size", "4"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$[0].title").value(entry.getValue()))
                    .andExpect(jsonPath("$[0].translations").doesNotHaveJsonPath());
            mvc.perform(get(SEARCH).param("locale", entry.getKey()))
                    .andExpect(jsonPath("$.totalElements").value(1))
                    .andExpect(jsonPath("$.items[0].title").value(entry.getValue()));
        }
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json")
                        .content(translated(PUBLISH, EN_JA)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translations.zh-CN").doesNotHaveJsonPath());
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json")
                        .content(translated(PUBLISH, "{}"))).andExpect(status().isConflict());
        mvc.perform(get(PUBLIC).param("locale", "en").param("size", "4")).andExpect(jsonPath("$[0].title").value("What's new"));
        mvc.perform(get(SEARCH).param("locale", "ja")).andExpect(jsonPath("$.items[0].title").value("お知らせ"));
        mvc.perform(get(SEARCH).param("locale", "zh-HK")).andExpect(jsonPath("$.items[0].title").value("공지"));
        mvc.perform(put(ADMIN + "/1").header("Authorization", "Bearer ADMIN").contentType("application/json")
                        .content(translated(PUBLISH.replace("0", "1"), "{}")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.translations").isEmpty());
        mvc.perform(get(SEARCH).param("locale", "ja")).andExpect(jsonPath("$.items[0].title").value("공지"));
    }

    @Test void rejectIncompleteTranslationPairsUnsupportedLanguagesAndRepeatedLocaleSelectors() throws Exception {
        for (String translations : List.of("[]", "null", "{\"en\":null}", "{\"en\":{\"title\":\"hello\"}}",
                EN_JA.replace("First line\\r\\nDetails", " "), EN_JA.replace("What's new", "가".repeat(101)),
                EN_JA.replace("Nearby toilets", " "), EN_JA.replace("imageAlt", "photo"),
                EN_JA.replace("\"en\"", "\"ja\""), EN_JA.replace("\"en\"", "\"ko\""),
                EN_JA.replace("\"ja\"", "\"fr\""))) {
            mvc.perform(post(ADMIN).header("Authorization", "Bearer ADMIN").contentType("application/json")
                    .content(translated(DRAFT, translations))).andExpect(status().isBadRequest());
        }
        for (String path : List.of(PUBLIC, SEARCH, PUBLIC + "/1")) {
            mvc.perform(get(path).param("locale", "")).andExpect(status().isBadRequest());
            mvc.perform(get(path).param("locale", "fr")).andExpect(status().isBadRequest());
            mvc.perform(get(path).param("locale", "en", "ja")).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(audit);
    }

    @Test void publicCacheIsInvalidatedAcrossInstancesOnCommittedEditsAndVisibilityChanges() {
        var second = new AnnouncementService(jdbc, audit);
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var admin = decoder.decode("ADMIN");
        var first = new AnnouncementSearch(0, 8, "", null, null);
        assertTrue(service.recent(4).isEmpty());
        assertEquals(0, read.execute(status -> second.search(first)).totalElements());
        var post = service.create(admin, new AnnouncementInput("안내", "본문", true, null));
        assertEquals("안내", service.recent(4).getFirst().title());
        var result = read.execute(status -> second.search(first));
        assertEquals("안내", result.items().getFirst().title());
        assertSame(result, read.execute(status -> second.search(first)));
        assertThrows(UnsupportedOperationException.class, () -> result.items().clear());
        var edited = service.update(admin, post.id(), new AnnouncementInput("수정", "본문", true, post.version()));
        assertEquals("수정", service.recent(4).getFirst().title());
        assertEquals("수정", read.execute(status -> second.search(first)).items().getFirst().title());
        var hidden = service.update(admin, post.id(), new AnnouncementInput("수정", "본문", false, edited.version()));
        assertTrue(service.recent(4).isEmpty());
        assertEquals(0, read.execute(status -> second.search(first)).totalElements());
        service.update(admin, post.id(), new AnnouncementInput("복원", "본문", true, hidden.version()));
        assertEquals("복원", service.recent(4).getFirst().title());
        assertEquals(1, read.execute(status -> second.search(first)).totalElements());
    }

    @Test void publicCacheExpiresAtNextPublicationOrTenMinutesAndSkipsFilters() {
        var start = LocalDateTime.of(2026, 1, 1, 10, 0);
        var first = new AnnouncementSearch(0, 8, "", null, null);
        var filtered = new AnnouncementSearch(0, 8, "공개", null, null);
        jdbc.update("INSERT INTO announcement (title, content, visible, published_at, updated_at) VALUES (?,?,?,?,?)",
                "공개", "본문", true, start.plusMinutes(1), start);
        try (var time = mockStatic(KoreanTime.class)) {
            time.when(KoreanTime::now).thenReturn(start);
            assertTrue(service.recent(4).isEmpty());
            assertEquals(0, service.search(first).totalElements());
            time.when(KoreanTime::now).thenReturn(start.plusMinutes(1));
            var page = service.search(first);
            var home = service.recent(4);
            assertEquals(1, page.totalElements());
            assertEquals(1, home.size());
            time.when(KoreanTime::now).thenReturn(start.plusMinutes(10));
            assertSame(page, service.search(first));
            assertSame(home, service.recent(4));
            assertNotSame(service.search(filtered), service.search(filtered));
            assertNotSame(service.published(1), service.published(1));
            time.when(KoreanTime::now).thenReturn(start.plusMinutes(11));
            assertNotSame(page, service.search(first));
            assertNotSame(home, service.recent(4));
        }
    }

    @Test void uncommittedReadCannotPollutePublicCacheOrInvalidateItOnRollback() {
        var first = new AnnouncementSearch(0, 8, "", null, null);
        var empty = service.search(first);
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            service.create(decoder.decode("ADMIN"), new AnnouncementInput("임시", "내용", true, null));
            assertEquals(1, service.search(first).totalElements());
            assertEquals(1, service.recent(4).size());
            status.setRollbackOnly();
        });
        assertSame(empty, service.search(first));
        assertTrue(service.recent(4).isEmpty());
    }

    @Test void auditFailureRollsBackWrite() {
        var revision = jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class);
        doThrow(new IllegalStateException("audit unavailable")).when(audit).record(anyLong(), any(), any(), anyLong(), anyMap());
        assertThrows(IllegalStateException.class, () -> service.create(decoder.decode("ADMIN"),
                new AnnouncementInput("신규", "내용", true, null)));
        assertTrue(service.recent().isEmpty());
        assertEquals(revision, jdbc.queryForObject("SELECT revision FROM announcement_revision", Long.class));
    }
}
