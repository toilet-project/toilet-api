package com.example.toiletapi.growth;

import com.geupddong.growth.GrowthLevelPolicy;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** Read-only public projection. Never return account identifiers, raw profile names or XP in a DTO. */
public final class PublicGrowthRankingRepository {
    public record Item(long rank, int level, String nickname, boolean isMe) {}
    public record Ranking(List<Item> items, Item me) {}

    // OAuth display names may contain real names. Only one letter of a plain name can leave SQL.
    private static final String NICKNAME = """
            CASE WHEN TRIM(display_name) REGEXP '^[가-힣A-Za-zぁ-んァ-ヺ一-龥]{2,30}$'
                 THEN CONCAT(LEFT(TRIM(display_name), 1), '**') ELSE '사용자' END AS nickname
            """;

    // Limit before applying the window. Ties spanning the cutoff retain their true 1,1,3 rank.
    static final String TOP = """
            SELECT RANK() OVER (ORDER BY total_xp DESC) AS position, total_xp, user_id = ? AS is_me,
            """ + NICKNAME + """
            FROM (
                SELECT u.user_id, u.display_name, COALESCE(g.total_xp, 0) AS total_xp
                FROM app_user u LEFT JOIN growth_account g ON g.user_id = u.user_id
                WHERE u.status = 'ACTIVE'
                  AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = ?)
                ORDER BY total_xp DESC, u.user_id ASC LIMIT 10
            ) leaders
            ORDER BY total_xp DESC, user_id ASC
            """;

    // Missing balances count as zero. Only positive balances can ever outrank the viewer.
    private static final String OWN = """
            SELECT 1 + (SELECT COUNT(*) FROM growth_account other
                        JOIN app_user member_account ON member_account.user_id = other.user_id
                        WHERE member_account.status = 'ACTIVE' AND other.total_xp > COALESCE(g.total_xp, 0)) AS position,
                   COALESCE(g.total_xp, 0) AS total_xp, TRUE AS is_me,
            """ + NICKNAME + """
            FROM app_user u LEFT JOIN growth_account g ON g.user_id = u.user_id
            WHERE u.user_id = ? AND u.status = 'ACTIVE'
              AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = ?)
            """;

    private static final RowMapper<Item> ITEM = (rs, row) -> new Item(rs.getLong("position"),
            GrowthLevelPolicy.level(rs.getLong("total_xp")), rs.getString("nickname"), rs.getBoolean("is_me"));

    private final JdbcTemplate jdbc;

    public PublicGrowthRankingRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public List<Item> top(Long viewerId) {
        return jdbc.query(TOP, ITEM, viewerId, GrowthService.POLICY_VERSION);
    }

    Item own(long viewerId) {
        return jdbc.query(OWN, ITEM, viewerId, GrowthService.POLICY_VERSION).stream().findFirst().orElse(null);
    }
}
