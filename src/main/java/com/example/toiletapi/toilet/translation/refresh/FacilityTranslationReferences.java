package com.example.toiletapi.toilet.translation.refresh;


import static com.example.toiletapi.toilet.translation.ToiletTranslationModels.*;
import static com.example.toiletapi.toilet.translation.ToiletTranslationRepository.SOURCE_HASH_SQL;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationRefresh.acceptable;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/** Index only results generated in full by this worker. Recheck the live public source on every use. */
final class FacilityTranslationReferences {
    private final JdbcTemplate jdbc;
    private final ToiletTranslationRepository repository;

    FacilityTranslationReferences(JdbcTemplate jdbc, ToiletTranslationRepository repository) {
        this.jdbc = jdbc;
        this.repository = repository;
    }

    void remember(TranslationInput result, Text pivot) {
        if (result.roadAddress() == null && result.jibunAddress() == null) return;
        if (pivot != null && pivot.manualOverride()) return;
        Text saved = repository.find(result.toiletId(), result.locale(), true).orElseThrow();
        jdbc.update("""
                INSERT INTO facility_translation_reference
                    (toilet_id,locale,source_hash,translation_version,pivot_version)
                VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE source_hash=VALUES(source_hash),
                    translation_version=VALUES(translation_version),pivot_version=VALUES(pivot_version)
                """, saved.toiletId(), saved.locale(), saved.sourceHash(), saved.version(),
                pivot == null ? null : pivot.version());
    }

    Optional<TranslationInput> match(Text korean, String locale, Text pivot) {
        if (pivot != null && pivot.manualOverride()) return Optional.empty();
        // No fuzzy address or name matching. Ignore ambiguous results, outdated rows and private facilities.
        var ids = jdbc.query("""
                SELECT r.toilet_id FROM facility_translation_reference r
                  JOIN toilet t ON t.toilet_id=r.toilet_id
                  JOIN toilet_translation tr ON tr.toilet_id=r.toilet_id AND tr.locale=r.locale
                  JOIN toilet_translation ko ON ko.toilet_id=r.toilet_id AND ko.locale='ko'
                  LEFT JOIN toilet_translation en ON en.toilet_id=r.toilet_id AND en.locale='en'
                  LEFT JOIN facility_translation_reference origin
                    ON origin.toilet_id=en.toilet_id AND origin.locale='en'
                 WHERE r.source_hash=? AND r.locale=? AND r.toilet_id<>?
                   AND t.visibility_status='VISIBLE' AND ko.source_hash=r.source_hash
                   AND tr.source_hash=r.source_hash AND tr.version=r.translation_version
                   AND tr.manual_override=FALSE AND tr.translation_status='MACHINE_TRANSLATED'
                   AND tr.address_translation_status='TRANSLATED'
                   AND ((r.locale IN ('en','zh-tw') AND r.pivot_version IS NULL)
                     OR (r.locale IN ('ja','zh-cn') AND r.pivot_version=en.version
                         AND en.source_hash=r.source_hash AND en.manual_override=FALSE
                         AND origin.source_hash=r.source_hash AND origin.translation_version=en.version))
                   AND r.source_hash=(%s)
                   AND CAST(t.name AS BINARY) <=> CAST(? AS BINARY)
                   AND CAST(t.road_address AS BINARY) <=> CAST(? AS BINARY)
                   AND CAST(t.jibun_address AS BINARY) <=> CAST(? AS BINARY)
                 LIMIT 2 FOR UPDATE
                """.formatted(SOURCE_HASH_SQL), (rs, n) -> rs.getLong(1), korean.sourceHash(), locale,
                korean.toiletId(), korean.name(), korean.roadAddress(), korean.jibunAddress());
        if (ids.size() != 1) return Optional.empty();
        long id = ids.getFirst();
        if (!sameText(korean, repository.find(id, "ko", true).orElseThrow())) return Optional.empty();
        if (pivot != null && !sameText(pivot, repository.find(id, "en", true).orElseThrow()))
            return Optional.empty();
        Text row = repository.find(id, locale, true).orElseThrow();
        Text base = pivot == null ? korean : pivot;
        if (!acceptable(base.name(), row.name(), 255)
                || (row.roadAddress() == null && row.jibunAddress() == null)
                || (row.roadAddress() != null && !acceptable(base.roadAddress(), row.roadAddress(), 500))
                || (row.jibunAddress() != null && !acceptable(base.jibunAddress(), row.jibunAddress(), 500)))
            return Optional.empty();
        return Optional.of(new TranslationInput(korean.toiletId(), locale, row.name(), row.roadAddress(),
                row.jibunAddress(), korean.sourceHash(), row.source(), row.addressSource()));
    }

    private static boolean sameText(Text a, Text b) {
        return Objects.equals(a.name(), b.name()) && Objects.equals(a.roadAddress(), b.roadAddress())
                && Objects.equals(a.jibunAddress(), b.jibunAddress());
    }
}
