package com.example.toiletapi.toilet.translation.refresh;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.util.Locale;
import java.util.Optional;

/**
 * Local display text for independently verified portions of a record.
 * The caller must also match the registration number and current source under lock.
 * Never seed address lookup or translation references with a partial description.
 */
record FacilityVerifiedParts(String managementNumber, String reason, Labels names, Labels roads, Labels lots) {
    private static final String DETAIL = "EN_ADDR_DETAIL";

    private record Labels(String en, String ja, String cn, String tw, String hk) {
        String get(String locale) {
            return switch (locale.toLowerCase(Locale.ROOT)) {
                case "en" -> en;
                case "ja" -> ja;
                case "zh-cn" -> cn;
                case "zh-tw" -> tw;
                case "zh-hk" -> hk;
                default -> throw new IllegalArgumentException("Unsupported facility locale");
            };
        }
    }

    // The source repeats a building and cuts off mid-floor. Do not infer a room letter.
    private static final FacilityVerifiedParts MILLAK = new FacilityVerifiedParts("202638200000100034", DETAIL,
            new Labels("Millak National Sports Center, Basement Level 1", "ミルラク国民体育センター 地下1階",
                    "民乐国民体育中心地下1层", "民樂國民體育中心地下1樓", "民樂國民體育中心地庫1樓"),
            new Labels("273, Millak-ro, Uijeongbu-si, Gyeonggi-do", "京畿道ウィジョンブ市ミルラク路273",
                    "京畿道议政府市民乐路273号", "京畿道議政府市民樂路273號", "京畿道議政府市民樂路273號"), null);

    // Two real parcels. Only the legal village is common to both.
    // KTO 2012 multilingual signage p.155, Korean Culture Encyclopedia E0017528 and E0039000.
    private static final FacilityVerifiedParts RESERVOIR = new FacilityVerifiedParts("202647210000100002", DETAIL,
            new Labels("Gyeongcheon Reservoir Public Restroom", "庚川貯水池公衆トイレ",
                    "庚川水库公共卫生间", "庚川水庫公廁", "庚川水庫公眾洗手間"), null,
            new Labels("Unje-ri, Hwasan-myeon, Wanju-gun, Jeonbuk", "全北 完州郡 華山面 雲梯里",
                    "全北完州郡华山面云梯里", "全北完州郡華山面雲梯里", "全北完州郡華山面雲梯里"));

    // The pilgrimage site is near the landing. The pier toilet has a separate registration.
    private static final FacilityVerifiedParts PETER = new FacilityVerifiedParts("202659100000100170", DETAIL,
            new Labels("House of Peter (12 Apostles)", "十二使徒のペトロの家", "十二使徒彼得之家",
                    "十二使徒彼得之家", "十二使徒彼得之家"), null,
            new Labels("Near Daegijeomdo Ferry Landing, Byeongpung-ri, Jeungdo-myeon, Sinan-gun, Jeonnam-Gwangju",
                    "全南・光州 新安郡 曽島面 屏風里 テギジョムド船着場付近",
                    "全南·光州新安郡曾岛面屏风里 Daegijeomdo 码头附近",
                    "全南·光州新安郡曾島面屏風里 Daegijeomdo 碼頭附近",
                    "全南·光州新安郡曾島面屏風里 Daegijeomdo 碼頭附近"));

    // Shared public resource DJ27Q0938580. This is an address, not a surveyed doorway.
    private static final FacilityVerifiedParts ENTRANCE = new FacilityVerifiedParts("202258050000100016", null,
            new Labels("Wongaksa Temple Entrance", "円覚寺入口", "圆觉寺入口", "圓覺寺入口", "圓覺寺入口"),
            new Labels("197 Jungang-ro, Dong-gu, Jeonnam-Gwangju (Geumnamno 4-ga)",
                    "全南光州統合特別市東区中央路197（錦南路4街）",
                    "全南光州统合特别市东区中央路197号（锦南路4街）",
                    "全南光州統合特別市東區中央路197號（錦南路4街）",
                    "全南光州統合特別市東區中央路197號（錦南路4街）"), null);

    String name(String locale) { return names.get(locale); }
    String road(String locale) { return roads == null ? null : roads.get(locale); }
    String lot(String locale) { return lots == null ? null : lots.get(locale); }

    static boolean relevant(Text ko) { return match(ko).isPresent(); }

    static boolean registered(String number) {
        return MILLAK.managementNumber.equals(number) || RESERVOIR.managementNumber.equals(number)
                || PETER.managementNumber.equals(number) || ENTRANCE.managementNumber.equals(number);
    }

    static Optional<FacilityVerifiedParts> match(Text ko) {
        if (ko == null || !ko.current() || !"ko".equals(ko.locale()) || ko.manualOverride()
                || ko.reviewedAt() != null || !"SOURCE".equals(ko.status()) || !"SOURCE".equals(ko.source()))
            return Optional.empty();
        String road = clean(ko.roadAddress());
        String lot = clean(ko.jibunAddress());
        return switch (clean(ko.name())) {
            case "민락국민체육센터 지하 1층A,\n민락국민체육센터 지하 1",
                 "민락국민체육센터 지하 1층A, 민락국민체육센터 지하 1" ->
                    road.equals("경기도 의정부시 민락로 273, 민락국민체육센터 (민락동)")
                            && lot.equals("경기도 의정부시 민락동 880 민락국민체육센터")
                            ? Optional.of(MILLAK) : Optional.empty();
            case "경천저수지 공중화장실" ->
                    road.isEmpty() && lot.matches("전북특별자치도 완주군 화산면 운제리 3 ?\\(운제리 753-2 ?일원\\)")
                            ? Optional.of(RESERVOIR) : Optional.empty();
            case "12사도 베드로의 집" ->
                    road.isEmpty() && lot.matches("전남광주통합특별시 신안군 증도면 병풍리 (?:기점산착장|(?:대기점도|기점) ?선착장) 일원")
                            ? Optional.of(PETER) : Optional.empty();
            case "원각사 입구" ->
                    lot.isEmpty() && road.equals("전남광주통합특별시 동구 중앙로 197 (금남로4가)")
                            ? Optional.of(ENTRANCE) : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static String clean(String value) {
        return value == null ? "" : value.strip().replace("\r\n", "\n").replaceAll("\\h+", " ");
    }
}
