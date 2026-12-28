package com.example.toiletapi.toilet.service;

import com.example.toiletapi.engagement.EngagementConfiguration;
import com.example.toiletapi.engagement.EngagementFailure;
import com.example.toiletapi.global.time.KoreanTime;
import com.example.toiletapi.review.ReviewConfiguration;
import com.example.toiletapi.toilet.dto.PopularToiletResponse;
import com.example.toiletapi.toilet.dto.PopularToiletResponse.Item;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.ToiletTranslationService.PublicMarker;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class PopularToiletService {
    private static final int MAX_DISTRICTS = 512;
    private static final int TTL_SECONDS = 60;
    private final LinkedHashMap<Key, Entry> aggregates = new LinkedHashMap<>(16, 0.75f, true);
    private final NamedParameterJdbcTemplate jdbc;
    private final ToiletTranslationService translations;
    private final Clock clock;
    private final EngagementConfiguration.Settings engagement;
    private final ReviewConfiguration.ReviewSettings reviews;

    public PopularToiletService(NamedParameterJdbcTemplate jdbc, ToiletTranslationService translations,
                                @Qualifier("engagementClock") Clock clock, EngagementConfiguration.Settings engagement,
                                ReviewConfiguration.ReviewSettings reviews) {
        this.jdbc = jdbc;
        this.translations = translations;
        this.clock = clock;
        this.engagement = engagement;
        this.reviews = reviews;
    }

    // Use the district indexes for candidates. The canonical view resolves valid
    // manual overrides and rejects stale or unverified automatic assignments.
    // Aggregate each fact separately so counts cannot multiply across joins.
    private static final String SQL = """
            WITH candidates AS (
                SELECT toilet_id FROM toilet_region_assignment WHERE sigungu_code=:code AND status='VERIFIED'
                UNION
                SELECT toilet_id FROM toilet_region_decision WHERE sigungu_code=:code
            ), district AS (
                SELECT DISTINCT t.toilet_id
                  FROM candidates c
                  JOIN current_toilet_region r ON r.toilet_id=c.toilet_id AND r.sigungu_code=:code
                  JOIN toilet t ON t.toilet_id=c.toilet_id
                 WHERE t.visibility_status='VISIBLE'
            ), top_views AS (
                SELECT d.toilet_id, SUM(v.views) AS total
                  FROM district d JOIN toilet_view_daily v ON v.toilet_id=d.toilet_id
                 WHERE :engagementEnabled AND v.view_date BETWEEN :fromDay AND :today
                 GROUP BY d.toilet_id
                HAVING SUM(v.views)>0
                 ORDER BY total DESC, d.toilet_id LIMIT 10
            ), top_reviews AS (
                SELECT d.toilet_id, COUNT(*) AS total, AVG((r.satisfaction+r.cleanliness)/2.0) AS score
                  FROM district d JOIN toilet_review r ON r.toilet_id=d.toilet_id
                 WHERE :reviewsEnabled
                 GROUP BY d.toilet_id
                 ORDER BY total DESC, score DESC, d.toilet_id LIMIT 10
            ), top_likes AS (
                SELECT d.toilet_id, COUNT(*) AS total
                  FROM district d JOIN toilet_like l ON l.toilet_id=d.toilet_id
                  JOIN app_user u ON u.user_id=l.user_id AND u.status='ACTIVE'
                 WHERE :engagementEnabled
                 GROUP BY d.toilet_id
                 ORDER BY total DESC, d.toilet_id LIMIT 10
            )
            SELECT 'views' AS metric, toilet_id, total, NULL AS score FROM top_views
            UNION ALL SELECT 'reviews', toilet_id, total, score FROM top_reviews
            UNION ALL SELECT 'likes', toilet_id, total, NULL FROM top_likes
            ORDER BY metric, total DESC, score DESC, toilet_id
            """;

    private record Row(String metric, long id, long count, Double rating) {}
    private record Key(String code, LocalDate date, boolean engagement, boolean reviews) {}
    private record Entry(Instant started, CompletableFuture<List<Row>> result) {
        boolean fresh(Instant now) {
            return !now.isBefore(started) && now.isBefore(started.plusSeconds(TTL_SECONDS));
        }
    }

    // Don't hold a database connection while waiting on another request's aggregate.
    // The second read deliberately sees current visibility, district and names.
    public PopularToiletResponse popular(String sigunguCode) {
        if (sigunguCode == null || !sigunguCode.matches("[0-9]{5}")) {
            throw new IllegalArgumentException("시군구 코드는 숫자 5자리여야 합니다.");
        }
        boolean enabled = engagementEnabled();
        boolean reviewing = reviews.enabled();
        if (!enabled && !reviewing) {
            return new PopularToiletResponse(List.of(), List.of(), List.of());
        }
        var rows = ranked(sigunguCode, enabled, reviewing);
        if (rows.isEmpty()) return new PopularToiletResponse(List.of(), List.of(), List.of());
        var ids = rows.stream().map(Row::id).distinct().toList();
        var names = translations.currentPublicMarkers(sigunguCode, ids);
        return new PopularToiletResponse(items(rows, names, "views"), items(rows, names, "reviews"), items(rows, names, "likes"));
    }

    private List<Row> ranked(String code, boolean enabled, boolean reviewing) {
        Key key;
        Entry entry;
        boolean load;
        synchronized (aggregates) {
            Instant now = clock.instant();
            key = new Key(code, LocalDate.ofInstant(now, KoreanTime.ZONE_ID), enabled, reviewing);
            entry = aggregates.get(key);
            load = entry == null || !entry.fresh(now);
            if (load) {
                entry = new Entry(now, new CompletableFuture<>());
                aggregates.put(key, entry);
                if (aggregates.size() > MAX_DISTRICTS) aggregates.pollFirstEntry();
            }
        }
        if (!load) return entry.result().join();
        try {
            List<Row> rows = aggregate(key);
            entry.result().complete(rows);
            return rows;
        } catch (RuntimeException | Error failure) {
            synchronized (aggregates) {
                aggregates.remove(key, entry);
            }
            entry.result().completeExceptionally(failure);
            throw failure;
        }
    }

    private List<Row> aggregate(Key key) {
        var params = Map.of("code", key.code(), "fromDay", key.date().minusDays(29), "today", key.date(),
                "engagementEnabled", key.engagement(), "reviewsEnabled", key.reviews());
        return jdbc.query(SQL, params, (rs, n) -> {
            var score = rs.getBigDecimal("score");
            return new Row(rs.getString("metric"), rs.getLong("toilet_id"),
                    rs.getLong("total"), score == null ? null : Math.round(score.doubleValue() * 10) / 10.0);
        });
    }

    private boolean engagementEnabled() {
        if (!engagement.enabled()) return false;
        try {
            engagement.requireEnabled();
            return true;
        } catch (EngagementFailure unavailable) {
            return false;
        }
    }

    private static List<Item> items(List<Row> rows, Map<Long, PublicMarker> names, String metric) {
        return rows.stream().filter(row -> row.metric().equals(metric) && names.containsKey(row.id()))
                .map(row -> {
                    var marker = names.get(row.id());
                    return new Item(row.id(), marker.name(), row.count(), row.rating(), marker.translations());
                })
                .toList();
    }
}
