package com.example.toiletapi.auth.service;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.server.ResponseStatusException;

/** Recheck the current account and role even if the JWT still contains ADMIN. */
public final class CurrentAdminAccess {
    private CurrentAdminAccess() { }

    public static long requireAdmin(JdbcTemplate jdbc, Jwt jwt) {
        return check(jdbc, jwt, false);
    }

    /** In a write transaction, serialize with suspension and role revocation. */
    public static long requireAdminForMutation(JdbcTemplate jdbc, Jwt jwt) {
        return check(jdbc, jwt, true);
    }

    private static long check(JdbcTemplate jdbc, Jwt jwt, boolean lock) {
        final long userId, version;
        try {
            userId = Long.parseLong(jwt.getSubject());
            Number claim = jwt.getClaim("auth_version");
            version = claim == null ? 0 : claim.longValue();
            if (userId <= 0 || version < 0) throw new IllegalArgumentException();
        } catch (RuntimeException invalid) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인을 다시 확인해 주세요.");
        }
        String suffix = lock ? " FOR UPDATE" : "";
        var accounts = jdbc.query("SELECT status,auth_version FROM app_user WHERE user_id=?" + suffix,
                (rs, n) -> new Account(rs.getString(1), rs.getLong(2)), userId);
        if (accounts.size() != 1 || !"ACTIVE".equals(accounts.getFirst().status())
                || accounts.getFirst().version() != version) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "사용할 수 없는 로그인 세션입니다.");
        }
        var roles = jdbc.query("SELECT role FROM user_role WHERE user_id=? AND role='ADMIN'" + suffix,
                (rs, n) -> rs.getString(1), userId);
        if (roles.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자 권한이 필요합니다.");
        return userId;
    }

    private record Account(String status, long version) { }
}
