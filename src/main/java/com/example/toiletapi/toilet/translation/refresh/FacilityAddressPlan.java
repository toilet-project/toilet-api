package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationProvider.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.regex.Pattern;

/** Search keys only. The Korean source, including all annotations, remains the translation identity. */
record FacilityAddressPlan(String road, String jibun, boolean blocked, String locality, Scope scope) {
    enum Scope { STANDARD, ADDRESS_ONLY, ALIAS }

    FacilityAddressPlan(String road, String jibun, boolean blocked, String locality) {
        this(road, jibun, blocked, locality, Scope.STANDARD);
    }

    boolean detailReview() {
        return scope == Scope.ADDRESS_ONLY;
    }

    boolean requiresAliasEvidence() {
        return scope == Scope.ALIAS;
    }

    static FacilityAddressPlan baseOnly(String road, String jibun, String locality) {
        return new FacilityAddressPlan(road, jibun, false, locality, Scope.ADDRESS_ONLY);
    }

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
    private static final Pattern LETTERED_FLOOR = Pattern.compile("([가-힣]{2,40}) (?:지하|지상)? ?[1-9][0-9]?층 ?[AB]");

    // These annotations cannot be inferred from the name. Pin each reviewed source to its
    // own road number, parcel and notes. The official record must still confirm both keys.
    private record ReviewedSite(String region, String street, String locality, String number, String note,
                                boolean repeated, Scope scope) {
        FacilityAddressPlan plan(String rawRoad, String rawLot) {
            String road = region + " " + street;
            String lot = region + " " + locality + " " + number;
            if (!(road + ", " + note + " (" + locality + ")").equals(rawRoad)
                    || !(repeated ? lot + " " + note : lot).equals(rawLot)) return BLOCKED;
            return new FacilityAddressPlan(road, lot, false, locality, scope);
        }
    }

    private static ReviewedSite reviewedSite(String name) {
        return switch (name) {
            case "망미치안센터" -> new ReviewedSite("부산광역시 수영구", "망미배산로30번길 34", "망미동", "451-2",
                    "망미2치안센터", true, Scope.ALIAS);
            case "민락국민체육센터 지하 1층A", "민락국민체육센터 지하 1층B" ->
                    new ReviewedSite("경기도 의정부시", "민락로 273", "민락동", "880", "민락국민체육센터", true, Scope.STANDARD);
            case "구갈레스피아(어린이놀이터) 공중화장실" -> new ReviewedSite("경기도 용인시 기흥구", "중부대로 640-1",
                    "구갈동", "33-3", "구갈레스피아(생태연못) 입구 공중화장실", true, Scope.ADDRESS_ONLY);
            case "구갈레스피아(생태연못) 입구 공중화장실" -> new ReviewedSite("경기도 용인시 기흥구", "중부대로 640-2",
                    "구갈동", "33-3", "구갈레스피아(생태연못) 입구 공중화장실", true, Scope.ADDRESS_ONLY);
            case "북항친수공원 지하주차장 지하1.5층" -> new ReviewedSite("부산광역시 동구", "이순신대로 164", "초량동",
                    "1259", "관리동 지하1층", true, Scope.ADDRESS_ONLY);
            case "북항친수공원 지하주차장 지상1층" -> new ReviewedSite("부산광역시 동구", "이순신대로 164", "초량동",
                    "1259", "관리동 1층", false, Scope.ADDRESS_ONLY);
            default -> null;
        };
    }

    static FacilityAddressPlan of(String name, String road, String jibun) {
        if (name == null || name.matches("(?s).*\\p{Cc}.*")) return BLOCKED;
        road = normalize(road);
        jibun = normalize(jibun);
        var reviewed = reviewedSite(name);
        if (reviewed != null) return reviewed.plan(road, jibun);
        // A letter belongs to the floor only if the complete building name recurs in both addresses.
        var lettered = LETTERED_FLOOR.matcher(name);
        boolean section = lettered.matches();
        if (name.matches(".*[0-9]층 ?[A-Za-z].*") && (!section || road == null || jibun == null)) return BLOCKED;
        if (road == null) {
            if (jibun != null && !PARCEL.matcher(jibun).matches()
                    && !jibun.matches("[가-힣0-9]+[동리가] " + NUMBER)) return BLOCKED;
            return new FacilityAddressPlan(null, jibun, false, null);
        }

        // Only propose a rural main/sub-lot. The provider must still verify legal ri,
        // mountain flag and both lot parts on a single official record.
        var rural = RURAL_LOT.matcher(road);
        if (!section && rural.matches() && road.matches(".*[읍면] [가-힣]+리 .*")) {
            String parcel = searchAddress(rural.replaceFirst("$1-$2"), false);
            if (jibun != null && !sameParcel(parcel, jibun)) return BLOCKED;
            return new FacilityAddressPlan(null, parcel, false, null);
        }

        var original = section ? BLOCKED : new FacilityAddressPlan(road, jibun, false, null);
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
        if (section && (!paired || !lettered.group(1).equals(building))) return BLOCKED;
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
