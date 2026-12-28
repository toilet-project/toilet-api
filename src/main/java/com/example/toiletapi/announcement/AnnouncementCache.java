package com.example.toiletapi.announcement;

import com.example.toiletapi.global.time.KoreanTime;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Only public, unfiltered results. At most one entry per supported language and page size. */
final class AnnouncementCache<T> {
    private final JdbcTemplate jdbc;
    private record Key(int size, String locale) { }
    private final ConcurrentHashMap<Key, Entry<T>> entries = new ConcurrentHashMap<>();

    AnnouncementCache(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    T get(int size, String locale, Function<LocalDateTime, T> load) {
        if (size < 1 || size > 20) throw new IllegalArgumentException("조회 개수는 1~20이어야 합니다.");
        // A caller inside an admin transaction may see its own uncommitted write.
        if (!TransactionSynchronizationManager.isCurrentTransactionReadOnly()) return load.apply(KoreanTime.now());
        long revision = jdbc.queryForObject(
                "SELECT revision FROM announcement_revision WHERE singleton_id = 1", Long.class);
        var now = KoreanTime.now();
        return entries.compute(new Key(size, AnnouncementTranslation.locale(locale)), (key, previous) -> {
            if (previous != null && previous.revision() == revision
                    && !now.isBefore(previous.loadedAt()) && now.isBefore(previous.expiresAt())) {
                return previous;
            }
            // A posting becomes public on its own at published_at, without a write to bump the revision.
            var next = jdbc.queryForObject("""
                    SELECT MIN(published_at) FROM announcement
                    WHERE visible = TRUE AND published_at > ?
                    """, (rs, n) -> rs.getObject(1, LocalDateTime.class), now);
            var deadline = now.plusMinutes(10);
            var expires = next != null && next.isBefore(deadline) ? next : deadline;
            return new Entry<>(revision, now, expires, load.apply(now));
        }).value();
    }

    private record Entry<T>(long revision, LocalDateTime loadedAt, LocalDateTime expiresAt, T value) { }
}
