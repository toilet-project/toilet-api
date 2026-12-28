package com.example.toiletapi.toilet;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import org.springframework.data.jpa.repository.Query;
import org.junit.jupiter.api.Test;

class MapLivePreviewServerTest {
    private static final String BASE = "/api/v1/toilets/";
    private static final String BOUNDS = "southLat=37.5&northLat=37.6&westLng=127&eastLng=127.15";
    private static final String TOKEN = "b".repeat(64);
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private static MapLivePreviewServer.Access access(int seconds) {
        return new MapLivePreviewServer.Access(Map.of("MAP_PREVIEW_TOKEN", TOKEN, "MAP_PREVIEW_PORT", "8203",
                "MAP_PREVIEW_EXPIRES_AT", NOW.plusSeconds(seconds).toString()), NOW);
    }

    @Test void gatewayRequiresOneKeyAnExactPathGetAndBoundedLifetime() {
        var access = access(7200);
        var uri = URI.create(BASE + "map-cell-points?" + BOUNDS);
        var key = List.of(TOKEN);
        assertEquals(200, access.status("GET", uri, key, NOW));
        assertEquals(401, access.status("GET", uri, null, NOW));
        assertEquals(401, access.status("GET", uri, List.of(TOKEN, TOKEN), NOW));
        assertEquals(401, access.status("GET", uri, List.of("a".repeat(64)), NOW));
        assertEquals(410, access.status("GET", uri, key, NOW.plusSeconds(7200)));
        assertEquals(405, access.status("POST", uri, key, NOW));
        for (String denied : List.of("/__ready", BASE + "12", BASE + "map-cell/", BASE + "%6dap-cell",
                "https://example.com" + BASE + "map-cell", BASE + "map-filter-points", BASE + "map-cluster-points"))
            assertEquals(404, access.status("GET", URI.create(denied), key, NOW));
        assertThrows(IllegalArgumentException.class, () -> access(7201));
        assertThrows(IllegalArgumentException.class, () -> access(0));
    }

    @Test void allowOnlyTheThreePublicReadContracts() {
        for (String valid : List.of("map-cell?batch=true&" + BOUNDS, "map-cell-points?" + BOUNDS,
                "reviews/summaries?ids=1%2C2", "reviews/summaries?ids=1,2,3")) {
            var uri = URI.create(BASE + valid);
            assertEquals(200, access(30).status("GET", uri, List.of(TOKEN), NOW));
            assertNotNull(MapLivePreviewServer.parse(uri));
        }
        for (String invalid : List.of("map-cell?" + BOUNDS, "map-cell?batch=false&" + BOUNDS,
                "map-cell-points?" + BOUNDS + "&batch=true", "map-cell-points?" + BOUNDS + "&eastLng=129",
                "map-cell?batch=true&" + BOUNDS + "&likedIds=1", "reviews/summaries?ids=1&ids=2",
                "reviews/summaries?ids=0", "reviews/summaries?ids=" + "1,".repeat(20) + "2",
                "reviews/summaries?ids=1&memberId=2", "map-cell-points?" + BOUNDS.replace("37.5", "37e50")))
            assertThrows(IllegalArgumentException.class, () -> MapLivePreviewServer.parse(URI.create(BASE + invalid)));
    }

    @Test void readerConfigurationRestrictsJdbcSettingsWithoutOpeningConnections() {
        var env = new HashMap<>(Map.of("TOILET_READER_HOST", "localhost", "TOILET_READER_PORT", "3306",
                "TOILET_READER_DATABASE", "fixture", "TOILET_READER_USERNAME", "reader",
                "TOILET_READER_PASSWORD", "unused"));
        var config = MapLivePreviewServer.reader(env);
        assertTrue(config.isReadOnly());
        assertEquals(4, config.getMaximumPoolSize());
        assertEquals("false", config.getDataSourceProperties().getProperty("allowMultiQueries"));
        assertEquals("true", config.getDataSourceProperties().getProperty("readOnlyPropagatesToServer"));
        env.put("TOILET_READER_USERNAME", "root");
        assertThrows(IllegalArgumentException.class, () -> MapLivePreviewServer.reader(env));
        env.put("TOILET_READER_USERNAME", "reader");
        env.put("TOILET_READER_DATABASE", "fixture?allowMultiQueries=true");
        assertThrows(IllegalArgumentException.class, () -> MapLivePreviewServer.reader(env));
    }

    @Test void sqlGuardAcceptsOnlyBoundedSelectsFromTheMarkerRepository() {
        for (var method : ToiletRepository.class.getMethods()) {
            Query query = method.getAnnotation(Query.class);
            if (query == null) continue;
            var sql = query.value().replaceAll(":[a-zA-Z]+", "?");
            assertEquals(List.of("findMapCellPoints", "findMarkerRowsByBounds").contains(method.getName()),
                    MapLivePreviewServer.permits(sql), method.getName());
            assertFalse(MapLivePreviewServer.permits(sql + "; DELETE FROM toilet"));
        }
        assertFalse(MapLivePreviewServer.permits("SELECT * FROM toilet"));
        assertFalse(MapLivePreviewServer.permits("UPDATE toilet SET name = ?"));
        assertFalse(MapLivePreviewServer.permits("SET SESSION TRANSACTION READ WRITE"));
    }
}
