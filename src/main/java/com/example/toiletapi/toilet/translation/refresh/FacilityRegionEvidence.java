package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationProvider.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;

/** Qualify only the lookup key. Never edit an address or infer the missing region from a street name. */
final class FacilityRegionEvidence {
    private static final Pattern SHORT_ROAD = Pattern.compile(
            "([가-힣0-9·.]+[로길] (?:지하 ?)?" + NUMBER + ") ?\\(([가-힣0-9]+[동리가])(?:, [가-힣 ]+)?\\)");
    private static final FacilityAddressPlan BLOCKED = new FacilityAddressPlan(null, null, true, null);
    private FacilityRegionEvidence() {}

    private static boolean entrance(Text ko) {
        return "원각사 입구".equals(ko.name())
                && "전남광주통합특별시 동구 중앙로 197 (금남로4가)".equals(ko.roadAddress())
                && (ko.jibunAddress() == null || ko.jibunAddress().isBlank());
    }

    static boolean required(Text ko) {
        return entrance(ko) || "망미치안센터".equals(ko.name())
                || ko.roadAddress() != null && SHORT_ROAD.matcher(ko.roadAddress()).matches()
                || ko.roadAddress() == null && ko.jibunAddress() != null && ko.jibunAddress().startsWith("대전 ");
    }

    static FacilityAddressPlan plan(JdbcTemplate jdbc, Text ko, boolean lock) {
        var base = FacilityAddressPlan.of(ko.name(), ko.roadAddress(), ko.jibunAddress());
        if (!required(ko)) return base;
        String suffix = lock ? " FOR SHARE" : "";
        if ("망미치안센터".equals(ko.name())) {
            // The former building label alone is not proof. Require the same public
            // facility registration and matching public police station contact as well.
            if (!base.requiresAliasEvidence()) return BLOCKED;
            return jdbc.queryForList("""
                    SELECT toilet_id FROM toilet WHERE toilet_id=? AND mng_no='202633800000100012'
                      AND REGEXP_REPLACE(phone_number,'[^0-9]','')='0517610113'
                    """ + suffix, Long.class, ko.toiletId()).size() == 1 ? base : BLOCKED;
        }
        if (entrance(ko)) {
            boolean pending = !jdbc.queryForList("""
                    SELECT toilet_id FROM toilet WHERE toilet_id=? AND coordinate_source='COORDINATE_REVIEW'
                      AND latitude IS NULL AND longitude IS NULL
                    """ + suffix, Long.class, ko.toiletId()).isEmpty();
            return pending ? FacilityAddressPlan.baseOnly("전남광주통합특별시 동구 중앙로 197", null, "금남로4가") : base;
        }
        if (ko.roadAddress() == null) return nearbyDistrict(jdbc, ko, base) ? base : BLOCKED;
        var shortRoad = SHORT_ROAD.matcher(ko.roadAddress());
        if (!shortRoad.matches() || ko.jibunAddress() != null) return BLOCKED;
        var keys = jdbc.query("""
                SELECT CONCAT(h.result_json->>'$.evidence.reverseAddress.roadSidoName',' ',
                              h.result_json->>'$.evidence.reverseAddress.roadSigunguName',' '),
                       h.result_json->>'$.evidence.reverseAddress.roadAddress',
                       h.result_json->>'$.evidence.reverseAddress.jibunAddress'
                  FROM toilet t JOIN toilet_region_assignment a ON a.toilet_id=t.toilet_id
                  JOIN toilet_region_assessment_history h ON h.assessment_id=a.assessment_id AND h.toilet_id=t.toilet_id
                 WHERE t.toilet_id=? AND t.region_revision=a.source_revision AND a.source_hash=h.source_hash
                   AND t.latitude=a.evaluated_latitude AND t.longitude=a.evaluated_longitude
                   AND a.status='VERIFIED' AND h.status='VERIFIED' AND h.reason='STRUCTURED_ADDRESS_CORROBORATED'
                   AND h.result_json->>'$.evidence.addresses[0].lookup.totalCount'='1'
                   AND h.result_json->>'$.evidence.reverseAddress.roadAddress'=h.result_json->>'$.evidence.addresses[0].lookup.roadAddress'
                   AND h.result_json->>'$.evidence.reverseAddress.jibunAddress'=h.result_json->>'$.evidence.addresses[0].lookup.jibunAddress'
                """ + (lock ? " FOR SHARE" : ""), (rs,n) -> {
            String prefix = rs.getString(1), road = rs.getString(2), lot = rs.getString(3);
            if (prefix == null || road == null || lot == null || !lot.startsWith(prefix + shortRoad.group(2) + " ")
                    || !searchAddress(road, true).equals(searchAddress(prefix + shortRoad.group(1), true)))
                return BLOCKED;
            var result = FacilityAddressPlan.of(ko.name(), prefix + ko.roadAddress(), lot);
            return result.requiresConfirmation() && result.jibun() != null ? result : BLOCKED;
        }, ko.toiletId());
        return keys.size() == 1 ? keys.getFirst() : BLOCKED;
    }

    // Sanity check only. A nearby address never supplies the actual lot or translation.
    private static boolean nearbyDistrict(JdbcTemplate jdbc, Text ko, FacilityAddressPlan base) {
        if (base.blocked() || base.jibun() == null || !base.jibun().startsWith("대전광역시 ")) return false;
        var lot = PARCEL.matcher(base.jibun());
        if (!lot.matches()) return false;
        String district = lot.group(1) + lot.group(2) + " %";
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM toilet t JOIN toilet b ON b.toilet_id<>t.toilet_id
                  JOIN toilet_region_assignment a ON a.toilet_id=b.toilet_id AND a.source_revision=b.region_revision
                  WHERE t.toilet_id=? AND a.status='VERIFIED' AND b.visibility_status='VISIBLE'
                    AND a.evaluated_latitude=b.latitude AND a.evaluated_longitude=b.longitude
                    AND (b.jibun_address LIKE ? OR b.jibun_address LIKE ?)
                    AND ABS(t.latitude-b.latitude)<0.01 AND ABS(t.longitude-b.longitude)<0.01
                    AND ST_Distance_Sphere(POINT(t.longitude,t.latitude),POINT(b.longitude,b.latitude))<=800)
                """, Boolean.class, ko.toiletId(), district, district.replace("대전광역시 ", "대전 ")));
    }
}
