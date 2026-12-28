package com.example.toiletapi.growth;

import com.example.toiletapi.auth.service.CurrentAdminAccess;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** Uses current account and role records, including when an old token still contains ADMIN. */
@Component
public class AdminGrowthAccess {
    private final JdbcTemplate jdbc;
    public AdminGrowthAccess(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public long requireAdmin(Jwt jwt) {
        return CurrentAdminAccess.requireAdmin(jdbc, jwt);
    }

    public CandidatePage candidates(long afterUserId, int size) {
        if (afterUserId < 0 || size < 1 || size > 50) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기준은 0 이상, 조회 수는 1~50이어야 합니다.");
        }
        var ids = jdbc.query("SELECT user_id FROM app_user WHERE status='ACTIVE' AND user_id>? ORDER BY user_id LIMIT ?",
                (rs,n) -> Long.toString(rs.getLong(1)), afterUserId, size + 1);
        boolean more = ids.size() > size;
        var page = List.copyOf(ids.subList(0, Math.min(ids.size(), size)));
        return new CandidatePage(page, more ? page.getLast() : null, more);
    }

    public record CandidatePage(List<String> userIds, String nextAfterUserId, boolean hasMore) { }
}
