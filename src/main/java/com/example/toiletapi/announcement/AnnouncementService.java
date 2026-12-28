package com.example.toiletapi.announcement;

import com.example.toiletapi.auth.model.AuditAction;
import com.example.toiletapi.auth.service.AuditLogService;
import com.example.toiletapi.auth.service.CurrentAdminAccess;
import com.example.toiletapi.global.time.KoreanTime;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AnnouncementService {
    private final JdbcTemplate jdbc;
    private final AuditLogService audit;

    public AnnouncementService(JdbcTemplate jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    public record Summary(long id, String title, OffsetDateTime publishedAt) { }
    public record Detail(long id, String title, OffsetDateTime publishedAt, String content) { }
    public record AdminSummary(long id, String title, boolean visible, OffsetDateTime publishedAt,
                               OffsetDateTime updatedAt, long version) { }
    public record AdminDetail(long id, String title, boolean visible, OffsetDateTime publishedAt,
                              OffsetDateTime updatedAt, long version, String content) { }
    public record AdminPage(List<AdminSummary> items, int page, int size, long totalElements, long totalPages) { }

    public List<Summary> recent() {
        return jdbc.query("""
                SELECT announcement_id, title, published_at FROM announcement
                WHERE visible = TRUE AND published_at IS NOT NULL
                ORDER BY published_at DESC, announcement_id DESC LIMIT 20
                """, (rs, n) -> new Summary(rs.getLong("announcement_id"), rs.getString("title"), time(rs, "published_at")));
    }

    public Detail published(long id) {
        return jdbc.query("""
                SELECT announcement_id, title, published_at, content FROM announcement
                WHERE announcement_id = ? AND visible = TRUE AND published_at IS NOT NULL
                """, (rs, n) -> new Detail(id, rs.getString("title"), time(rs, "published_at"),
                        rs.getString("content")), id).stream().findFirst().orElseThrow(AnnouncementService::notFound);
    }

    @Transactional(readOnly = true)
    public AdminPage page(Jwt jwt, int page, int size) {
        CurrentAdminAccess.requireAdmin(jdbc, jwt);
        if (page < 0 || size < 1 || size > 50) throw new IllegalArgumentException("페이지와 조회 개수를 확인해 주세요.");
        long count = jdbc.queryForObject("SELECT COUNT(*) FROM announcement", Long.class);
        var items = jdbc.query("""
                SELECT announcement_id, title, visible, published_at, updated_at, version FROM announcement
                ORDER BY updated_at DESC, announcement_id DESC LIMIT ? OFFSET ?
                """, (rs, n) -> new AdminSummary(rs.getLong("announcement_id"), rs.getString("title"),
                        rs.getBoolean("visible"), time(rs, "published_at"), time(rs, "updated_at"),
                        rs.getLong("version")), size, (long) page * size);
        return new AdminPage(items, page, size, count, Math.ceilDiv(count, size));
    }

    @Transactional(readOnly = true)
    public AdminDetail detail(Jwt jwt, long id) {
        CurrentAdminAccess.requireAdmin(jdbc, jwt);
        return find(id);
    }

    @Transactional
    public AdminDetail create(Jwt jwt, AnnouncementInput input) {
        long actor = CurrentAdminAccess.requireAdminForMutation(jdbc, jwt);
        var now = KoreanTime.now();
        var keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO announcement (title, content, visible, published_at, updated_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, input.title());
            statement.setString(2, input.content());
            statement.setBoolean(3, input.visible());
            statement.setObject(4, input.visible() ? now : null);
            statement.setObject(5, now);
            return statement;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey()).longValue();
        audit.record(actor, AuditAction.ANNOUNCEMENT_CREATED, "ANNOUNCEMENT", id, Map.of("visible", input.visible()));
        return find(id);
    }

    @Transactional
    public AdminDetail update(Jwt jwt, long id, AnnouncementInput input) {
        long actor = CurrentAdminAccess.requireAdminForMutation(jdbc, jwt);
        var now = KoreanTime.now();
        // Keep the first publication date when editing or restoring a hidden notice.
        int changed = jdbc.update("""
                UPDATE announcement SET title = ?, content = ?, visible = ?,
                    published_at = COALESCE(published_at, ?), updated_at = ?, version = version + 1
                WHERE announcement_id = ? AND version = ?
                """, input.title(), input.content(), input.visible(), input.visible() ? now : null, now, id, input.version());
        if (changed == 0) {
            find(id);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "다른 관리자가 수정한 공지입니다. 새로 확인해 주세요.");
        }
        var saved = find(id);
        audit.record(actor, AuditAction.ANNOUNCEMENT_UPDATED, "ANNOUNCEMENT", id,
                Map.of("visible", saved.visible(), "version", saved.version()));
        return saved;
    }

    private AdminDetail find(long id) {
        return jdbc.query("""
                SELECT title, visible, published_at, updated_at, version, content FROM announcement WHERE announcement_id = ?
                """, (rs, n) -> new AdminDetail(id, rs.getString("title"), rs.getBoolean("visible"),
                        time(rs, "published_at"), time(rs, "updated_at"), rs.getLong("version"), rs.getString("content")),
                id).stream().findFirst().orElseThrow(AnnouncementService::notFound);
    }

    private static OffsetDateTime time(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.atZone(KoreanTime.ZONE_ID).toOffsetDateTime();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
    }
}
