package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.ToiletTranslationRepository.SOURCE_HASH_SQL;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.officialPivot;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationRefresh.acceptable;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;

/** Recover only the English road of a shared building, never another facility's name or derived translations. */
final class FacilityAddressReferences {
    private final JdbcTemplate jdbc;
    private final ToiletTranslationRepository repository;

    FacilityAddressReferences(JdbcTemplate jdbc, ToiletTranslationRepository repository) {
        this.jdbc = jdbc;
        this.repository = repository;
    }

    // Called with the address plan's validated road inside the destination save transaction.
    Optional<String> match(Text ko, String normalizedRoad) {
        if (normalizedRoad == null || ko.roadAddress() == null
                || !(ko.roadAddress().startsWith(normalizedRoad + " (")
                || ko.roadAddress().startsWith(normalizedRoad + ", "))) return Optional.empty();
        var building = FacilityTranslationProvider.ROAD_PREFIX.matcher(normalizedRoad);
        if (!building.matches() || building.group(2) != null) return Optional.empty();
        String suffix = building.group(1).endsWith("길") ? "-gil" : "-(?:dae)?ro";

        // No address index. Discover a bounded set within the indexed district without locking
        // the district. Require corroboration and never choose a subset of a large group.
        var ids = jdbc.query("""
                SELECT t.toilet_id FROM toilet_region_assignment dest
                  STRAIGHT_JOIN toilet_region_assignment a ON a.sigungu_code=dest.sigungu_code
                  STRAIGHT_JOIN toilet t ON t.toilet_id=a.toilet_id
                  STRAIGHT_JOIN toilet_translation en ON en.toilet_id=t.toilet_id AND en.locale='en'
                 WHERE dest.toilet_id=? AND a.toilet_id<>dest.toilet_id
                   AND a.status='VERIFIED' AND dest.status='VERIFIED'
                   AND t.visibility_status='VISIBLE' AND t.region_revision=a.source_revision
                   AND CAST(t.road_address AS BINARY)=CAST(? AS BINARY)
                   AND CAST(t.jibun_address AS BINARY)<=>CAST(? AS BINARY)
                   AND en.address_translation_source='MOIS_JUSO_ORIGINAL'
                   AND en.address_translation_status='TRANSLATED'
                 LIMIT 9
                """, (rs, n) -> rs.getLong(1), ko.toiletId(), ko.roadAddress(), ko.jibunAddress());
        if (ids.size() < 2 || ids.size() > 8) return Optional.empty();

        String agreed = null;
        for (long id : ids.stream().sorted().toList()) {
            if (!lockSource(id, ko)) return Optional.empty();
            Text en = repository.find(id, "en", true).orElse(null);
            if (!officialPivot(en) || en.reviewedAt() != null || !"MACHINE_TRANSLATED".equals(en.status())
                    || en.jibunAddress() != null || !acceptable(normalizedRoad, en.roadAddress(), 500)
                    || !en.roadAddress().matches(building.group(3) + ",? [a-zA-Z0-9 .-]+" + suffix + ", [a-zA-Z, .-]+")
                    || (agreed != null && !agreed.equals(en.roadAddress()))) return Optional.empty();
            agreed = en.roadAddress();
        }
        return Optional.ofNullable(agreed);
    }

    // Only primary-key point reads hold locks through the destination write. A stale mirror,
    // changed region, hidden source or an address change invalidates the entire match.
    private boolean lockSource(long id, Text ko) {
        return !jdbc.query("""
                SELECT t.toilet_id FROM toilet t
                  JOIN toilet_region_assignment a ON a.toilet_id=t.toilet_id
                  JOIN toilet d ON d.toilet_id=?
                  JOIN toilet_region_assignment dest ON dest.toilet_id=d.toilet_id
                  JOIN toilet_translation k ON k.toilet_id=t.toilet_id AND k.locale='ko'
                 WHERE t.toilet_id=? AND t.visibility_status='VISIBLE'
                   AND a.status='VERIFIED' AND dest.status='VERIFIED' AND a.sigungu_code=dest.sigungu_code
                   AND t.region_revision=a.source_revision AND d.region_revision=dest.source_revision
                   AND k.source_hash=(%s) AND NOT k.manual_override AND k.reviewed_at IS NULL
                   AND CAST(t.name AS BINARY)=CAST(k.name AS BINARY)
                   AND CAST(t.road_address AS BINARY)=CAST(k.road_address AS BINARY)
                   AND CAST(t.jibun_address AS BINARY)<=>CAST(k.jibun_address AS BINARY)
                   AND CAST(t.road_address AS BINARY)=CAST(? AS BINARY)
                   AND CAST(t.jibun_address AS BINARY)<=>CAST(? AS BINARY)
                 FOR UPDATE
                """.formatted(SOURCE_HASH_SQL), (rs, n) -> rs.getLong(1), ko.toiletId(), id,
                ko.roadAddress(), ko.jibunAddress()).isEmpty();
    }
}
