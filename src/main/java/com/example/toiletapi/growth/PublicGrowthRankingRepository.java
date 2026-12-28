package com.example.toiletapi.growth;

import com.geupddong.growth.GrowthLevelPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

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

    // The same live gate applies on misses, hits and the count for a participating viewer.
    private static final String ELIGIBLE = """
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
                  AND EXISTS (SELECT 1 FROM growth_policy_snapshot WHERE policy_version = :version)
            """;

    // Return the viewer outside the top 100 in the same read as a cold top list.
    private static final String RANKED = """
            WITH ranked AS (
                SELECT u.user_id, COALESCE(g.total_xp, 0) AS total_xp,
                       ROW_NUMBER() OVER (ORDER BY COALESCE(g.total_xp, 0) DESC, u.user_id ASC) AS rank_no
            """ + ELIGIBLE + """
            )
            SELECT r.user_id, r.total_xp, u.display_name, r.rank_no
            FROM ranked r JOIN app_user u ON u.user_id = r.user_id
            WHERE r.rank_no <= 100 OR r.user_id = :viewer
            ORDER BY r.rank_no
            """;
    private static final String LIVE = "SELECT u.user_id, u.display_name, COALESCE(g.total_xp, 0) AS total_xp " + ELIGIBLE;
    private static final String TOP = LIVE + " ORDER BY total_xp DESC, u.user_id ASC LIMIT 100";
    private static final String AHEAD = "SELECT COUNT(*) " + ELIGIBLE + """
              AND (g.total_xp > :xp OR (COALESCE(g.total_xp, 0) = :xp AND u.user_id < :viewer))
            """;
    private static final Map<String, String> POLICY = Map.of("version", GrowthService.POLICY_VERSION);

    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N} _-]{2,30}");

    public static String nickname(String displayName) {
        if (displayName == null || displayName.codePoints().anyMatch(Character::isISOControl)) return "사용자";
        String name = displayName.trim();
        if (name.length() > 30 || !NAME.matcher(name).matches()
                || name.codePoints().noneMatch(Character::isLetter)
                || name.codePoints().filter(Character::isDigit).count() >= 7) return "사용자";
        return name;
    }

    // The only shared data is a bounded list of candidate IDs. No names, XP, auth state or
    // personalized results survive the read. Check eligibility even on the first response.
    private record Candidates(List<Long> ids, Instant expiresAt) {}
    private record Member(long id, long xp, String name) {
        Item item(long rank, Long viewerId) {
            return new Item(rank, GrowthLevelPolicy.level(xp), nickname(name), viewerId != null && viewerId == id);
        }
    }
    private static final Comparator<Member> ORDER = Comparator.comparingLong(Member::xp).reversed()
            .thenComparingLong(Member::id);

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private volatile Candidates cached;

    public PublicGrowthRankingRepository(JdbcTemplate jdbc) { this(jdbc, Clock.systemUTC()); }

    PublicGrowthRankingRepository(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.clock = clock;
    }

    private List<Member> members(String sql, Map<String, ?> params) {
        return jdbc.query(sql, params, (rs, row) -> new Member(rs.getLong("user_id"),
                rs.getLong("total_xp"), rs.getString("display_name")));
    }

    private List<Member> current(Candidates candidates, Long viewerId) {
        if (candidates.ids().size() < Range.LOWER.last) {
            // Include new opt-ins immediately while the list is short.
            return members(LIVE + " LIMIT 101", POLICY);
        }
        var ids = new ArrayList<>(candidates.ids());
        if (viewerId != null && !ids.contains(viewerId)) ids.add(viewerId);
        return members(LIVE + " AND u.user_id IN (:ids)", Map.of("version", GrowthService.POLICY_VERSION, "ids", ids));
    }

    public Ranking read(Long viewerId, Range range) {
        Candidates candidates = cached;
        if (candidates == null || !clock.instant().isBefore(candidates.expiresAt())) {
            synchronized (this) {
                candidates = cached;
                if (candidates == null || !clock.instant().isBefore(candidates.expiresAt())) {
                    return refresh(viewerId, range);
                }
            }
        }

        var members = current(candidates, viewerId);
        members.sort(ORDER);
        if (!matches(candidates, members)) return refresh(viewerId, range);
        long rank = 0;
        if (viewerId != null) {
            for (int i = 0; i < members.size(); i++) {
                Member viewer = members.get(i);
                if (viewer.id() != viewerId) continue;
                rank = i + 1;
                if (members.size() >= Range.LOWER.last) {
                    // An uncached participant may have overtaken the viewer.
                    rank = 1 + jdbc.queryForObject(AHEAD, Map.of("version", GrowthService.POLICY_VERSION,
                            "xp", viewer.xp(), "viewer", viewerId), Long.class);
                    if (i < Range.LOWER.last && rank != i + 1) return refresh(viewerId, range);
                }
                break;
            }
        }
        return project(members, viewerId, rank, range);
    }

    private Ranking refresh(Long viewerId, Range range) {
        Instant started = clock.instant();
        List<Member> members = new ArrayList<>();
        long viewerRank = 0;
        if (viewerId == null) {
            members = members(TOP, POLICY);
        } else {
            var ranked = jdbc.query(RANKED, Map.of("version", GrowthService.POLICY_VERSION, "viewer", viewerId),
                    (rs, row) -> new Ranked(new Member(rs.getLong("user_id"), rs.getLong("total_xp"),
                            rs.getString("display_name")), rs.getLong("rank_no")));
            for (Ranked row : ranked) {
                members.add(row.member());
                if (row.member().id() == viewerId) viewerRank = row.rank();
            }
        }
        cached = new Candidates(members.stream().limit(Range.LOWER.last).map(Member::id).toList(), started.plusSeconds(60));
        return project(members, viewerId, viewerRank, range);
    }

    private record Ranked(Member member, long rank) {}

    private static Ranking project(List<Member> members, Long viewerId, long viewerRank, Range range) {
        List<Item> items = new ArrayList<>();
        Item me = null;
        for (int i = 0; i < members.size(); i++) {
            Member member = members.get(i);
            if (i >= range.first - 1 && i < range.last) items.add(member.item(i + 1, viewerId));
            else if (viewerId != null && member.id() == viewerId) me = member.item(viewerRank, viewerId);
        }
        return new Ranking(items, me);
    }

    private static boolean matches(Candidates candidates, List<Member> current) {
        if (Math.min(current.size(), Range.LOWER.last) != candidates.ids().size()) return false;
        for (int i = 0; i < candidates.ids().size(); i++) {
            if (current.get(i).id() != candidates.ids().get(i)) return false;
        }
        return true;
    }
}
