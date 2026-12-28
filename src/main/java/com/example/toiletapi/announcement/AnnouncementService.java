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
import java.util.ArrayList;
import java.util.HashMap;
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
    private final AnnouncementCache<List<Summary>> recent;
    private final AnnouncementCache<Page> firstPage;

    public AnnouncementService(JdbcTemplate jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.recent = new AnnouncementCache<>(jdbc);
        this.firstPage = new AnnouncementCache<>(jdbc);
    }

    public record Summary(long id, String title, OffsetDateTime publishedAt, long viewCount) { }
    public record Page(List<Summary> items, int page, int size, long totalElements, long totalPages) { }
    public record Detail(long id, String title, OffsetDateTime publishedAt, long viewCount, String content,
                         AnnouncementImage image) { }
    public record AdminSummary(long id, String title, boolean visible, OffsetDateTime publishedAt,
                               OffsetDateTime updatedAt, long version, long viewCount) { }
    public record AdminDetail(long id, String title, boolean visible, OffsetDateTime publishedAt,
                              OffsetDateTime updatedAt, long version, long viewCount, String content,
                              AnnouncementImage image, Map<String, AnnouncementTranslation> translations) { }
    public record AdminPage(List<AdminSummary> items, int page, int size, long totalElements, long totalPages) { }

    private static final String SUMMARY = "SELECT a.announcement_id, COALESCE(t.title,a.title) AS title, published_at, view_count ";
    private static final String LOCALIZED = "FROM announcement a LEFT JOIN announcement_translation t "
            + "ON t.announcement_id = a.announcement_id AND t.locale = ? ";
    private static final String PUBLIC = "WHERE visible = TRUE AND published_at <= ?";
    private static final String NEWEST = " ORDER BY published_at DESC, a.announcement_id DESC";
    private static final String MOST_VIEWED = " ORDER BY view_count DESC, published_at DESC, a.announcement_id DESC";

    private static Summary summary(ResultSet rs, int row) throws SQLException {
        return new Summary(rs.getLong("announcement_id"), rs.getString("title"), time(rs, "published_at"),
                rs.getLong("view_count"));
    }

    @Transactional(readOnly = true)
    public List<Summary> recent() {
        return recent(20);
    }

    @Transactional(readOnly = true)
    public List<Summary> recent(int size) {
        return recent(size, "ko");
    }

    @Transactional(readOnly = true)
    public List<Summary> recent(int size, String locale) {
        return recent.get(size, locale, now -> List.copyOf(jdbc.query(SUMMARY + LOCALIZED + PUBLIC + NEWEST + " LIMIT ?",
                AnnouncementService::summary, locale, now, size)));
    }

    @Transactional(readOnly = true)
    public Page search(AnnouncementSearch query) {
        if (query.firstPage()) return firstPage.get(query.size(), query.locale(), now -> search(query, now));
        return search(query, KoreanTime.now());
    }

    private Page search(AnnouncementSearch query, LocalDateTime now) {
        String where = PUBLIC;
        List<Object> args = new ArrayList<>();
        args.add(query.locale());
        args.add(now);
        // DATETIME(6) stores Korean local time. Keep the date column available to the index.
        if (query.from() != null) {
            where += " AND published_at >= ?";
            args.add(query.from().atStartOfDay());
        }
        if (query.to() != null) {
            where += " AND published_at <= ?";
            args.add(query.to().atTime(23, 59, 59, 999_999_000));
        }
        if (!query.keyword().isEmpty()) {
            // LOCATE treats %, _ and backslashes as ordinary characters.
            where += " AND (LOCATE(LOWER(?), LOWER(COALESCE(t.title,a.title))) > 0"
                    + " OR LOCATE(LOWER(?), LOWER(COALESCE(t.content,a.content))) > 0)";
            args.add(query.keyword());
            args.add(query.keyword());
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) " + LOCALIZED + where, Long.class, args.toArray());
        long offset = (long) query.page() * query.size();
        long pages = Math.ceilDiv(total, query.size());
        if (offset >= total) return new Page(List.of(), query.page(), query.size(), total, pages);
        args.add(query.size());
        args.add(offset);
        String order = query.byViews() ? MOST_VIEWED : NEWEST;
        var items = jdbc.query(SUMMARY + LOCALIZED + where + order + " LIMIT ? OFFSET ?", AnnouncementService::summary, args.toArray());
        return new Page(List.copyOf(items), query.page(), query.size(), total, pages);
    }

    public Detail published(long id) {
        return published(id, "ko");
    }

    public Detail published(long id, String locale) {
        return jdbc.query("""
                SELECT COALESCE(t.title,a.title) AS title, published_at, view_count, COALESCE(t.content,a.content) AS content,
                       image_bytes, COALESCE(t.image_alt,a.image_alt) AS image_alt
                """ + LOCALIZED + PUBLIC + " AND a.announcement_id = ?",
                (rs, n) -> new Detail(id, rs.getString("title"), time(rs, "published_at"), rs.getLong("view_count"),
                        rs.getString("content"), image(rs)),
                locale, KoreanTime.now(), id).stream().findFirst().orElseThrow(AnnouncementService::notFound);
    }

    // Reads and editorial changes are independent. Only newest-first summaries can retain
    // a count until cache expiry. The detail and the views sort always read live counts.
    public void recordView(long id) {
        int changed = jdbc.update("UPDATE announcement SET view_count = view_count + 1 " + PUBLIC
                + " AND announcement_id = ?", KoreanTime.now(), id);
        if (changed != 1) throw notFound();
    }

    @Transactional(readOnly = true)
    public AdminPage page(Jwt jwt, int page, int size) {
        CurrentAdminAccess.requireAdmin(jdbc, jwt);
        if (page < 0 || size < 1 || size > 50) throw new IllegalArgumentException("페이지와 조회 개수를 확인해 주세요.");
        long count = jdbc.queryForObject("SELECT COUNT(*) FROM announcement", Long.class);
        var items = jdbc.query("""
                SELECT announcement_id, title, visible, published_at, updated_at, version, view_count FROM announcement
                ORDER BY updated_at DESC, announcement_id DESC LIMIT ? OFFSET ?
                """, (rs, n) -> new AdminSummary(rs.getLong("announcement_id"), rs.getString("title"),
                        rs.getBoolean("visible"), time(rs, "published_at"), time(rs, "updated_at"),
                        rs.getLong("version"), rs.getLong("view_count")), size, (long) page * size);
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
                    INSERT INTO announcement (title, content, visible, published_at, updated_at, image_bytes, image_alt)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, input.title());
            statement.setString(2, input.content());
            statement.setBoolean(3, input.visible());
            statement.setObject(4, input.visible() ? now : null);
            statement.setObject(5, now);
            statement.setBytes(6, input.image() == null ? null : input.image().bytes());
            statement.setString(7, input.image() == null ? null : input.image().alt());
            return statement;
        }, keys);
        long id = Objects.requireNonNull(keys.getKey()).longValue();
        insertTranslations(id, input.translations());
        advanceRevision();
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
        if (input.imageSpecified()) {
            var image = input.image();
            jdbc.update("UPDATE announcement SET image_bytes = ?, image_alt = ? WHERE announcement_id = ?",
                    image == null ? null : image.bytes(), image == null ? null : image.alt(), id);
        }
        if (input.translations() != null) {
            jdbc.update("DELETE FROM announcement_translation WHERE announcement_id = ?", id);
            insertTranslations(id, input.translations());
        }
        var saved = find(id);
        advanceRevision();
        audit.record(actor, AuditAction.ANNOUNCEMENT_UPDATED, "ANNOUNCEMENT", id,
                Map.of("visible", saved.visible(), "version", saved.version()));
        return saved;
    }

    // Same transaction as the post and audit. Other instances see the new revision only after commit.
    private void advanceRevision() {
        if (jdbc.update("UPDATE announcement_revision SET revision = revision + 1 WHERE singleton_id = 1") != 1) {
            throw new IllegalStateException("공지사항 변경 상태를 저장하지 못했습니다.");
        }
    }

    private void insertTranslations(long id, Map<String, AnnouncementTranslation> translations) {
        if (translations == null || translations.isEmpty()) return;
        jdbc.batchUpdate("""
                INSERT INTO announcement_translation (announcement_id, locale, title, content, image_alt)
                VALUES (?, ?, ?, ?, ?)
                """, translations.entrySet(), translations.size(), (statement, entry) -> {
            var text = entry.getValue();
            statement.setLong(1, id);
            statement.setString(2, entry.getKey());
            statement.setString(3, text.title());
            statement.setString(4, text.content());
            statement.setString(5, text.imageAlt());
        });
    }

    private AdminDetail find(long id) {
        var translations = new HashMap<String, AnnouncementTranslation>();
        jdbc.query("SELECT locale, title, content, image_alt FROM announcement_translation WHERE announcement_id = ?",
                rs -> {
                    translations.put(rs.getString("locale"), new AnnouncementTranslation(
                            rs.getString("title"), rs.getString("content"), rs.getString("image_alt")));
                }, id);
        return jdbc.query("""
                SELECT title, visible, published_at, updated_at, version, view_count, content, image_bytes, image_alt
                FROM announcement WHERE announcement_id = ?
                """, (rs, n) -> new AdminDetail(id, rs.getString("title"), rs.getBoolean("visible"),
                        time(rs, "published_at"), time(rs, "updated_at"), rs.getLong("version"), rs.getLong("view_count"),
                        rs.getString("content"), image(rs), Map.copyOf(translations)),
                id).stream().findFirst().orElseThrow(AnnouncementService::notFound);
    }

    private static AnnouncementImage image(ResultSet rs) throws SQLException {
        return AnnouncementImage.fromStorage(rs.getBytes("image_bytes"), rs.getString("image_alt"));
    }

    private static OffsetDateTime time(ResultSet rs, String column) throws SQLException {
        var value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.atZone(KoreanTime.ZONE_ID).toOffsetDateTime();
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "공지사항을 찾을 수 없습니다.");
    }
}
