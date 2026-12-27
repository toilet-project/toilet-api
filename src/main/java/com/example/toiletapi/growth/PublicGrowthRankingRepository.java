package com.example.toiletapi.growth;

import com.geupddong.growth.GrowthLevelPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/** Only explicitly enrolled members participate. No identifiers or XP are returned in the DTO. */
public final class PublicGrowthRankingRepository {
    public record Item(long rank, int level, String nickname, boolean isMe) {}
    public record Ranking(List<Item> items, Item me) {}

    public enum Range {
        TOP(1, 10), MIDDLE(11, 50), LOWER(51, 100);

        final int first, last;
        Range(int first, int last) { this.first = first; this.last = last; }

        public static Range parse(String value) {
            return switch (value) {
                case "1-10" -> TOP;
                case "11-50" -> MIDDLE;
                case "51-100" -> LOWER;
                default -> throw new IllegalArgumentException("랭킹 범위를 확인해 주세요.");
            };
        }
    }

    // Apply eligibility before ranking. Use the same snapshot for the range and the viewer,
    // including ties across a boundary, empty ranges and a viewer outside a very large tie.
    private static final String SQL = """
            WITH ranked AS (
                SELECT u.user_id, COALESCE(g.total_xp, 0) AS total_xp,
                       RANK() OVER (ORDER BY COALESCE(g.total_xp, 0) DESC) AS rank_no
                FROM app_user u
                JOIN user_policy_consent publication ON publication.user_id = u.user_id
                LEFT JOIN growth_account g ON g.user_id = u.user_id
                WHERE u.status = 'ACTIVE' AND u.ranking_enabled = TRUE
                  AND publication.withdrawn_at IS NULL AND publication.consent_source = 'RANKING_SETTINGS'
                  AND publication.policy_document_id = (
                      SELECT MAX(policy_document_id) FROM policy_document
                      WHERE policy_key = 'RANKING_PUBLICATION' AND active = TRUE AND required = FALSE
                        AND effective_at <= CURRENT_DATE HAVING COUNT(*) = 1
                  )
                  AND NOT EXISTS (
                      SELECT 1 FROM policy_document mandatory
                      WHERE mandatory.active = TRUE AND mandatory.required = TRUE
                        AND NOT EXISTS (
                            SELECT 1 FROM user_policy_consent agreement
                            WHERE agreement.user_id = u.user_id AND agreement.policy_document_id = mandatory.policy_document_id
                              AND agreement.withdrawn_at IS NULL
                        )
                  )
                  AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = ?)
            ), selected AS (
                SELECT * FROM ranked WHERE rank_no BETWEEN ? AND ?
                ORDER BY rank_no, user_id LIMIT 100
            )
            SELECT r.rank_no, r.total_xp, u.display_name, r.user_id = ? AS is_me, r.outside_range
            FROM (
                SELECT selected.*, FALSE AS outside_range FROM selected
                UNION ALL
                SELECT ranked.*, TRUE AS outside_range FROM ranked
                WHERE user_id = ? AND NOT EXISTS (SELECT 1 FROM selected WHERE user_id = ?)
            ) r
            JOIN app_user u ON u.user_id = r.user_id
            ORDER BY r.rank_no, r.user_id
            """;

    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} _-]{2,30}");

    public static String nickname(String displayName) {
        if (displayName == null || displayName.codePoints().anyMatch(Character::isISOControl)) return "사용자";
        String name = displayName.trim();
        if (name.length() > 30 || !NAME.matcher(name).matches()
                || name.codePoints().noneMatch(Character::isLetter)
                || name.codePoints().filter(Character::isDigit).count() >= 7) return "사용자";
        return name;
    }

    private final JdbcTemplate jdbc;

    public PublicGrowthRankingRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Ranking read(Long viewerId, Range range) {
        return jdbc.query(SQL, rs -> {
            List<Item> items = new ArrayList<>();
            Item me = null;
            while (rs.next()) {
                Item item = new Item(rs.getLong("rank_no"), GrowthLevelPolicy.level(rs.getLong("total_xp")),
                        nickname(rs.getString("display_name")), rs.getBoolean("is_me"));
                if (rs.getBoolean("outside_range")) me = item;
                else items.add(item);
            }
            return new Ranking(items, me);
        }, GrowthService.POLICY_VERSION, range.first, range.last, viewerId, viewerId, viewerId);
    }
}
