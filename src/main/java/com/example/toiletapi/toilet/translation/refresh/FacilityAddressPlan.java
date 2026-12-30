package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationProvider.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Search keys only. The Korean source, including all annotations, remains the translation identity. */
record FacilityAddressPlan(String road, String jibun, boolean blocked, String locality) {
    private static final FacilityAddressPlan BLOCKED = new FacilityAddressPlan(null, null, true, null);
    private static final String DISTRICT = "([가-힣][가-힣0-9]{0,15}[동리가])";
    private static final Pattern COMBINED = Pattern.compile(" ?\\(" + DISTRICT + "(?:, ?([^()]{1,80}))?\\)");
    private static final Pattern COMMA = Pattern.compile(", ?(.{1,80}?)(?: ?\\(" + DISTRICT + "\\))?");
    private static final Pattern LOT_NOTE = Pattern.compile("(?<lot>" + PARCEL + ")(?: (?<note>.{1,80}))?");
    private static final Pattern RURAL_LOT = Pattern.compile(
            "(" + REGION + "[가-힣]+리 (?:산 ?)?[1-9][0-9]{0,4}) ?번지 ?([1-9][0-9]{0,4}) ?호");
    private static final Pattern PARKING = Pattern.compile("주차장 지하 ?([1-9][0-9]?)층");
    private static final Pattern COMMUNITY = Pattern.compile("([가-힣]+[1-9][0-9]?동) ?(?:주민센터|공공복합청사|행정복지센터)");
    private static final Pattern PARK = Pattern.compile("([1-9][0-9]?)공원\\(([가-힣]+구)\\)");

    static FacilityAddressPlan of(String name, String road, String jibun) {
        if (name == null || name.matches("(?s).*(?:\\p{Cc}|[0-9]층[A-Za-z]).*")) return BLOCKED;
        road = normalize(road);
        jibun = normalize(jibun);
        if (road == null) {
            if (jibun != null && !PARCEL.matcher(jibun).matches()
                    && !jibun.matches("[가-힣0-9]+[동리가] " + NUMBER)) return BLOCKED;
            return new FacilityAddressPlan(null, jibun, false, null);
        }

        // Only propose a rural main/sub-lot. The provider must still verify legal ri,
        // mountain flag and both lot parts on a single official record.
        var rural = RURAL_LOT.matcher(road);
        if (rural.matches() && road.matches(".*[읍면] [가-힣]+리 .*")) {
            String parcel = searchAddress(rural.replaceFirst("$1-$2"), false);
            if (jibun != null && !sameParcel(parcel, jibun)) return BLOCKED;
            return new FacilityAddressPlan(null, parcel, false, null);
        }

        var original = new FacilityAddressPlan(road, jibun, false, null);
        var prefix = ROAD_PREFIX.matcher(road);
        if (!prefix.find()) {
            if (sameParcel(road, jibun)) return original;
            return hasLocationDetail(road) || road.contains("(") ? BLOCKED : original;
        }
        String note = road.substring(prefix.end());
        if (note.isEmpty()) return original;
        var combined = COMBINED.matcher(note);
        var comma = COMMA.matcher(note);
        String district;
        String building;
        if (combined.matches()) {
            district = combined.group(1);
            building = combined.group(2);
            // A plain legal dong without digits already works in the original provider.
            // Do not reinterpret an independent jibun annotation as a building name.
            if (building == null && !district.matches(".*[0-9].*")
                    && (jibun == null || !PARCEL.matcher(jibun).matches())) return original;
        } else if (comma.matches()) {
            district = comma.group(2);
            building = comma.group(1);
        } else {
            return hasLocationDetail(road) ? BLOCKED : original;
        }

        String lot = null;
        boolean paired = false;
        if (jibun != null) {
            var parcel = LOT_NOTE.matcher(jibun);
            if (!parcel.matches()) return hasLocationDetail(road) ? BLOCKED : original;
            var parts = PARCEL.matcher(parcel.group("lot"));
            if (!parts.matches() || !road.startsWith(parts.group(1))
                    || district != null && !district.equals(parts.group(2))) return BLOCKED;
            paired = parcel.group("note") != null;
            if (paired && !parcel.group("note").equals(building)) return BLOCKED;
            // Some roads repeat the legal dong and its lot in parentheses. Only a
            // byte-for-byte match with a separate, non-mountain parcel is evidence.
            if (!paired && combined.matches() && building != null && parts.group(3) == null
                    && building.equals(parts.group(4))) building = null;
            if (!paired && building != null && building.matches("[1-9][0-9]?공원")
                    && name.replace(" ", "").endsWith("공원제" + building.substring(0, building.length()-2) + "화장실"))
                building = null;
            district = parts.group(2);
            lot = searchAddress(parcel.group("lot"), false);
        }
        if (building != null && !safeBuilding(name, building, road, paired))
            return hasLocationDetail(road) ? BLOCKED : original;
        if (district == null) return hasLocationDetail(road) ? BLOCKED : original;
        return new FacilityAddressPlan(searchAddress(prefix.group(), true), lot, false, district);
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) return null;
        return value.strip().replaceAll("\\s+", " ")
                .replaceFirst("^대전 (?=(?:동구|중구|서구|유성구|대덕구) )", "대전광역시 ");
    }

    private static boolean safeBuilding(String name, String building, String road, boolean paired) {
        String compact = name.replace(" ", "");
        var parking = PARKING.matcher(building);
        if (parking.matches()) return paired && compact.endsWith(building.replace(" ", ""));
        var community = COMMUNITY.matcher(building);
        if (community.matches()) return compact.startsWith(community.group(1));
        var park = PARK.matcher(building);
        if (park.matches()) return paired && road.contains(" " + park.group(2) + " ")
                && compact.endsWith("공원제" + park.group(1) + "화장실");
        if (building.matches("[가-힣]+별관")) return compact.endsWith("별관")
                && !LOCATION_DETAIL.matcher(building.substring(0, building.length() - 2)).find();
        if (building.matches("[가-힣]+[1-9][0-9]?치안센터")) return paired && compact.equals(building);
        if (building.matches("[가-힣]+ 제[1-9][0-9]?주차장"))
            return paired && compact.equals(building.replace(" 제", ""));
        if (building.matches("[가-힣]+공사\\([가-힣]+\\)")) return paired && !LOCATION_DETAIL.matcher(building).find();
        // 서관 is a wing, 도서관 is a library. Keep other location words under the normal guard.
        return building.matches("[가-힣A-Za-z· ㈜]+")
                && !LOCATION_DETAIL.matcher(building.replace("도서관", "도서실")).find();
    }

    boolean requiresConfirmation() {
        return locality != null;
    }

    // For a shortened road query, compare the Korean locality as well as the building.
    // A unique match in another dong or at a different lot must not be accepted.
    boolean matchesOfficial(JsonNode row) {
        if (!requiresConfirmation()) return false;
        String korean = searchAddress(row.path("korAddr").asText(), true);
        var prefix = ROAD_PREFIX.matcher(korean);
        if (!prefix.find() || !road.equals(prefix.group())) return false;
        String suffix = korean.substring(prefix.end());
        String field = locality.endsWith("리") ? "liNm" : "emdNm";
        if (suffix.isEmpty()) {
            if (!locality.equals(row.path(field).asText())) return false;
        } else {
            var note = COMBINED.matcher(suffix);
            if (!note.matches() || !locality.equals(note.group(1))) return false;
        }
        if (jibun == null) return true;
        var parcel = PARCEL.matcher(jibun);
        return parcel.matches() && row.path("mtYn").asText().equals(parcel.group(3) == null ? "0" : "1")
                && matchesNumber(row, "lnbr", parcel.group(4));
    }
}
