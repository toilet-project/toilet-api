package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.ToiletTranslationModels.*;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Reconcile the N100 public-data mirror without ever reserving a translation or address lookup. */
final class FacilitySourceReview {
    private static final List<String> LANGUAGES = List.of("en", "ja", "zh-cn", "zh-tw", "zh-hk");
    private static final String PARTIAL = "LOCAL_PARTIAL_V1";
    private static final String VERIFIED = "LOCAL_VERIFIED_V1";
    private static final Pattern TWO_LOTS = Pattern.compile(
            "(?:^|\\s)([가-힣]+[리동])\\s+(산?\\s*\\d+(?:-\\d+)?)\\s*\\(\\s*\\1\\s+(산?\\s*\\d+(?:-\\d+)?)\\s*일원\\s*\\)$");
    private static final Pattern LANDING = Pattern.compile("[가-힣]+리\\s+[^0-9()]{1,50}(?:선착장|산착장)\\s*일원$");
    private static final Pattern TRUNCATED = Pattern.compile(
            "^(.{2,70} 지하 ?[0-9]{1,2})층\\s*[A-Z]\\s*,\\s*\\1$");

    private final FacilityTranslationQueue queue;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final ToiletTranslationRepository repository;
    private final ToiletTranslationService translations;

    FacilitySourceReview(FacilityTranslationQueue queue, JdbcTemplate jdbc, TransactionTemplate tx,
                         ToiletTranslationRepository repository, ToiletTranslationService translations) {
        this.queue = queue;
        this.jdbc = jdbc;
        this.tx = tx;
        this.repository = repository;
        this.translations = translations;
    }

    static boolean local(Text row) {
        return PARTIAL.equals(row.addressSource()) || VERIFIED.equals(row.addressSource());
    }

    // Unseen records get the same protection, never another facility's approved display text.
    static boolean ambiguous(Text ko) {
        return ambiguous(ko.name(), ko.roadAddress(), ko.jibunAddress());
    }

    private static boolean ambiguous(String name, String road, String parcel) {
        if (name != null && TRUNCATED.matcher(name.strip()).matches()) return true;
        if (parcel == null || road != null && !road.isBlank()) return false;
        String lot = parcel.strip();
        var two = TWO_LOTS.matcher(lot);
        return LANDING.matcher(lot).find()
                || two.find() && !two.group(2).replace(" ", "").equals(two.group(3).replace(" ", ""));
    }

    private record Pending(Job job, String state, String reason) {}

    int recheck() {
        var pending = jdbc.query("""
                SELECT q.toilet_id,q.token,q.attempts,q.previous_hash,q.name_unchanged,q.address_unchanged,
                       q.state,q.last_error,t.name,t.road_address,t.jibun_address,t.mng_no
                  FROM facility_translation_queue q JOIN toilet t ON t.toilet_id=q.toilet_id
                 WHERE t.data_source='PUBLIC_DATA' AND t.visibility_status='VISIBLE'
                   AND (q.state='REVIEW' OR (q.state='WAITING' AND q.due_at<=UTC_TIMESTAMP(6)))
                   AND (q.last_error IS NULL OR q.last_error IN ('REVIEW','EN_ADDR_DETAIL','AUTO_ADDR_V2'))
                 ORDER BY q.toilet_id
                """, (rs,n) -> {
                    if (!FacilityVerifiedParts.registered(rs.getString(12))
                            && !ambiguous(rs.getString(9), rs.getString(10), rs.getString(11))) return null;
                    return new Pending(new Job(rs.getLong(1), rs.getString(2), rs.getInt(3),
                            rs.getString(4), rs.getBoolean(5), rs.getBoolean(6)), rs.getString(7), rs.getString(8));
                });
        int changed = 0;
        for (Pending item : pending) {
            if (item == null) continue;
            var ko = repository.find(item.job().id(), "ko", false).orElse(null);
            if (ko == null || ko.manualOverride() || ko.reviewedAt() != null
                    || (!FacilityVerifiedParts.relevant(ko) && !ambiguous(ko))) continue;
            try {
                var source = queue.source(item.job()).orElse(null);
                if (source == null || !source.korean().equals(ko)) continue;
                var parts = FacilityVerifiedParts.match(ko).orElse(null);
                if (Boolean.TRUE.equals(tx.execute(status -> {
                    queue.verify(source, true);
                    if (parts == null) {
                        // Leave the registration unresolved until the name or parcel is corrected.
                        return ambiguous(ko) && hold(item, "EN_ADDR_DETAIL");
                    }
                    int written = write(source, parts);
                    if (written < 0) return false;
                    if (parts.reason() == null) {
                        queue.finish(item.job(), Outcome.DONE);
                        return true;
                    }
                    return hold(item, parts.reason()) || written > 0;
                }))) changed++;
            } catch (Superseded stale) {
                // A newer canonical update owns this registration now.
            }
        }
        return changed;
    }

    private boolean hold(Pending item, String reason) {
        if ("REVIEW".equals(item.state()) && reason.equals(item.reason())) return false;
        return jdbc.update("""
                UPDATE facility_translation_queue SET state='REVIEW',last_error=?
                 WHERE toilet_id=? AND token=? AND state=?
                """, reason, item.job().id(), item.job().token(), item.state()) == 1;
    }

    boolean apply(Source source, FacilityVerifiedParts parts) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            queue.verify(source, true);
            return write(source, parts) >= 0;
        }));
    }

    // -1 means protected. Lock all languages before writing the first one.
    private int write(Source source, FacilityVerifiedParts parts) {
        Text ko = source.korean();
        if (FacilityVerifiedParts.match(ko).filter(parts::equals).isEmpty()) return -1;
        var ids = jdbc.queryForList("""
                SELECT toilet_id FROM toilet
                 WHERE toilet_id=? AND data_source='PUBLIC_DATA' AND mng_no=?
                   AND (? OR (coordinate_source='ADMIN_CONFIRMED'
                        AND latitude=35.1508500 AND longitude=126.9159100))
                 FOR UPDATE
                """, Long.class, ko.toiletId(), parts.managementNumber(), parts.reason() != null);
        if (ids.size() != 1 || repository.find(ko.toiletId(), "ko", true).filter(ko::equals).isEmpty()) return -1;
        String method = parts.reason() == null ? VERIFIED : PARTIAL;
        var writes = new ArrayList<TranslationInput>();
        for (String locale : LANGUAGES) {
            var old = repository.find(ko.toiletId(), locale, true).orElse(null);
            var input = new TranslationInput(ko.toiletId(), locale, parts.name(locale), parts.road(locale),
                    parts.lot(locale), ko.sourceHash(), method, method);
            if (old != null) {
                if (old.manualOverride() || old.reviewedAt() != null || !"MACHINE_TRANSLATED".equals(old.status()))
                    return -1;
                if (old.current() && "MOIS_JUSO_ORIGINAL".equals(old.addressSource())) return -1;
                if (old.current() && method.equals(old.source()) && method.equals(old.addressSource())
                        && Objects.equals(input.name(), old.name())
                        && Objects.equals(input.roadAddress(), old.roadAddress())
                        && Objects.equals(input.jibunAddress(), old.jibunAddress())) continue;
            }
            writes.add(input);
        }
        for (var input : writes)
            if (!translations.saveMachineTranslation(input)) throw new Superseded();
        return writes.size();
    }
}
