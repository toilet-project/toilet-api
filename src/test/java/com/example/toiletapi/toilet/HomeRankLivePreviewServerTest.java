package com.example.toiletapi.toilet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.toiletapi.growth.GrowthService;
import java.net.URI;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

class HomeRankLivePreviewServerTest {
    private static final URI RANKING = URI.create("/api/v1/growth/ranking");
    private static final URI POPULAR = URI.create("/api/v1/toilets/popular?sigunguCode=11110");
    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final List<String> KEY = List.of("b".repeat(64));

    private static HomeRankLivePreviewServer.Access access(int seconds) {
        return new HomeRankLivePreviewServer.Access(Map.of("HOME_PREVIEW_TOKEN", KEY.getFirst(),
                "HOME_PREVIEW_EXPIRES_AT", NOW.plusSeconds(seconds).toString(), "HOME_PREVIEW_PORT", "8230"), NOW);
    }

    @Test void onlyOneKeyAndTheTwoAnonymousGetContractsAreAcceptedBeforeExpiry() {
        var access = access(7200);
        assertThrows(IllegalArgumentException.class, () -> access(7201));
        assertThrows(IllegalArgumentException.class, () -> access(0));
        for (var uri : List.of(RANKING, POPULAR)) {
            assertEquals(200, access.status("GET", uri, KEY, NOW));
            assertEquals(401, access.status("GET", uri, null, NOW));
            assertEquals(401, access.status("GET", uri, List.of("c".repeat(64)), NOW));
            assertEquals(401, access.status("GET", uri, List.of(KEY.getFirst(), KEY.getFirst()), NOW));
            assertEquals(405, access.status("POST", uri, KEY, NOW));
            assertEquals(410, access.status("GET", uri, KEY, NOW.plusSeconds(7200)));
        }
        for (var invalid : List.of(RANKING + "?", RANKING + "?userId=4", RANKING + "?me=true",
                POPULAR + "&sigunguCode=11110", POPULAR + "&userId=8", POPULAR + "0",
                "/api/v1/toilets/popular", "/api/v1/toilets/popular?sigunguCode=11%31%310"))
            assertEquals(400, access.status("GET", URI.create(invalid), KEY, NOW));
        for (var invalid : List.of("https://example.test" + RANKING, RANKING + "/", "/api/v1/growth/%72anking",
                "/api/admin/v1/growth/ranking", "/api/v1/toilets/1", "/api/v1/toilets/map-cell"))
            assertEquals(404, access.status("GET", URI.create(invalid), KEY, NOW));
    }

    @Test void readerRejectsUnsafeParametersAndUnverifiedSessions() throws Exception {
        var env = new HashMap<>(Map.of("TOILET_READER_HOST", "localhost", "TOILET_READER_PORT", "3306",
                "TOILET_READER_DATABASE", "fixture", "TOILET_READER_USERNAME", "reader",
                "TOILET_READER_PASSWORD", "unused"));
        var config = HomeRankLivePreviewServer.reader(env);
        assertTrue(config.isReadOnly());
        assertEquals("false", config.getDataSourceProperties().getProperty("allowMultiQueries"));
        assertEquals("false", config.getDataSourceProperties().getProperty("allowLoadLocalInfile"));
        env.put("TOILET_READER_USERNAME", "root");
        assertThrows(IllegalArgumentException.class, () -> HomeRankLivePreviewServer.reader(env));
        env.put("TOILET_READER_USERNAME", "reader");
        env.put("TOILET_READER_DATABASE", "fixture?allowMultiQueries=true");
        assertThrows(IllegalArgumentException.class, () -> HomeRankLivePreviewServer.reader(env));

        var pool = mock(DataSource.class);
        var connection = connection(false);
        when(pool.getConnection()).thenReturn(connection);
        var reader = new HomeRankLivePreviewServer.Reader(pool);
        assertThrows(SQLException.class, reader::getConnection);
        verify(connection).close();
        assertThrows(SQLException.class, () -> reader.getConnection("other", "ignored"));
    }

    private static Connection connection(boolean readOnly) throws Exception {
        var connection = mock(Connection.class);
        when(connection.getAutoCommit()).thenReturn(true);
        when(connection.isReadOnly()).thenReturn(true);
        var statement = mock(Statement.class);
        when(connection.createStatement()).thenReturn(statement);
        var result = mock(ResultSet.class);
        when(statement.executeQuery("SELECT @@session.transaction_read_only")).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getInt(1)).thenReturn(readOnly ? 1 : 0);
        return connection;
    }

    @Test void guardRejectsRawSqlAndAdditionalOrModifiedSqlEvenOnAReadOnlySession() throws Exception {
        var pool = mock(DataSource.class);
        var raw = connection(true);
        when(pool.getConnection()).thenReturn(raw);
        try (var reader = new HomeRankLivePreviewServer.Reader(pool).getConnection()) {
            assertThrows(SQLException.class, reader::createStatement);
            assertThrows(SQLException.class, () -> reader.setReadOnly(false));
            assertThrows(SQLException.class, () -> reader.unwrap(Connection.class));
            for (String sql : List.of("DELETE FROM toilet", "SELECT * FROM app_user",
                    "SELECT user_id FROM app_user WHERE user_id=?", "SELECT * FROM toilet WHERE toilet_id=?",
                    "SET SESSION TRANSACTION READ WRITE", "SELECT 1; SELECT 2"))
                assertThrows(SQLException.class, () -> reader.prepareStatement(sql));
            verify(raw, never()).prepareStatement(anyString());
        }
    }

    @Test void repositoriesExecuteThroughPinnedStatementsAndEmitOnlyPublicResults() throws Exception {
        var fixture = new DriverManagerDataSource("jdbc:h2:mem:home_" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(fixture);
        db.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY,status VARCHAR,display_name VARCHAR)");
        db.execute("CREATE TABLE growth_account(user_id BIGINT PRIMARY KEY,total_xp BIGINT)");
        db.execute("CREATE TABLE growth_policy_snapshot(policy_version VARCHAR)");
        db.execute("CREATE TABLE policy_document(policy_key VARCHAR)");
        db.update("INSERT INTO growth_policy_snapshot VALUES(?)", GrowthService.POLICY_VERSION);
        db.update("INSERT INTO app_user VALUES(9003,'ACTIVE','강민수'),(9001,'ACTIVE','김민수'),(9002,'SUSPENDED','이민수')");
        db.update("INSERT INTO growth_account VALUES(9003,80),(9001,80),(9002,95)");
        db.execute("CREATE TABLE toilet(toilet_id BIGINT PRIMARY KEY,name VARCHAR,visibility_status VARCHAR)");
        db.execute("CREATE TABLE toilet_region_assignment(toilet_id BIGINT,sigungu_code CHAR(5),status VARCHAR)");
        db.execute("CREATE TABLE toilet_region_decision(toilet_id BIGINT,sigungu_code CHAR(5))");
        db.execute("CREATE TABLE current_toilet_region(toilet_id BIGINT PRIMARY KEY,sigungu_code CHAR(5))");
        db.execute("CREATE TABLE toilet_view_daily(toilet_id BIGINT,view_date DATE,views BIGINT)");
        db.execute("CREATE TABLE toilet_review(toilet_id BIGINT,satisfaction INT,cleanliness INT)");
        db.execute("CREATE TABLE toilet_like(toilet_id BIGINT,user_id BIGINT)");
        db.execute("CREATE TABLE toilet_translation(toilet_id BIGINT,locale VARCHAR,name VARCHAR,source_hash VARCHAR)");
        for (long id = 1; id <= 2; id++) {
            db.update("INSERT INTO toilet VALUES(?,'공원','VISIBLE')", id);
            db.update("INSERT INTO toilet_region_assignment VALUES(?,'11110','VERIFIED')", id);
            db.update("INSERT INTO current_toilet_region VALUES(?,'11110')", id);
            db.update("INSERT INTO toilet_review VALUES(?,5,4)", id);
        }
        db.update("INSERT INTO toilet_translation VALUES(1,'ko','공원','a'),(1,'en','Park','a')");

        // Simulate only the native MySQL session proof. All three real parameterized
        // repository statements then run through the preview guards against H2.
        var pool = mock(DataSource.class);
        try (var local = fixture.getConnection()) {
            when(pool.getConnection()).thenAnswer(invocation -> {
                var checked = connection(true);
                when(checked.getMetaData()).thenReturn(local.getMetaData());
                when(checked.prepareStatement(anyString())).thenAnswer(call -> {
                    String sql = call.getArgument(0);
                    assertFalse(HomeRankLivePreviewServer.permits(sql + " FOR UPDATE"));
                    assertFalse(HomeRankLivePreviewServer.permits(sql + "; SELECT 1"));
                    return local.prepareStatement(sql);
                });
                return checked;
            });
            var reads = new HomeRankLivePreviewServer.PublicReads(new HomeRankLivePreviewServer.Reader(pool));
            var json = JsonMapper.builder().build();
            var ranking = json.readTree(reads.read(RANKING));
            assertEquals(json.readTree("""
                    {"items":[{"rank":1,"level":3,"nickname":"김**","isMe":false},
                              {"rank":2,"level":3,"nickname":"강**","isMe":false}],"me":null}
                    """), ranking);
            var popular = json.readTree(reads.read(POPULAR));
            assertEquals(2, popular.get("reviews").size());
            assertEquals("Park", popular.at("/reviews/0/translations/en").asString());
            assertEquals(0, popular.get("likes").size());
            assertEquals(0, popular.get("views").size());
            db.update("INSERT INTO policy_document VALUES('RANKING_PUBLICATION')");
            assertEquals(0, json.readTree(reads.read(RANKING)).get("items").size());
            verify(pool, times(4)).getConnection();
            db.update("UPDATE toilet SET visibility_status='HIDDEN' WHERE toilet_id=1");
            var refreshed = json.readTree(reads.read(POPULAR));
            assertEquals(1, refreshed.get("reviews").size());
            assertEquals(2, refreshed.at("/reviews/0/id").asInt());
            // Cache hit reuses counts but makes one guarded read of visible public names.
            verify(pool, times(5)).getConnection();
        }
    }
}
