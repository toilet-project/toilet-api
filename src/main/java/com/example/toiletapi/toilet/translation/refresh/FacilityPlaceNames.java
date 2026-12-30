package com.example.toiletapi.toilet.translation.refresh;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Match a place only at a verified address or name boundary. */
final class FacilityPlaceNames {
    private static final Set<String> TARGETS = Set.of("ja", "zh-cn", "zh-tw", "zh-hk");
    private static final Pattern JIDO = Pattern.compile("^(?:(?:전남광주통합특별시|전라남도|전남) )?신안군 지도읍 ");
    private static final Pattern STREET = Pattern.compile("([가-힣0-9·.]+[로길]) (?:지하 ?)?("
            + FacilityTranslationProvider.NUMBER + ")(?=$|[ ,(])");
    private static final Pattern PARCEL = Pattern.compile("([가-힣]+리) (?:산 ?)?("
            + FacilityTranslationProvider.NUMBER + ")(?=$|번지|[ ,(])");
    private static final String EUP = "(?:智島|智岛|知島|知岛|智道|自道|芝島|慈道|紫道)邑";
    private static final Pattern DISTRICT = Pattern.compile("新安郡\\h*(" + EUP + ")\\h*");
    private static final Pattern MARKET = Pattern.compile(EUP + "(?=常[設设]市[場场]$)");
    private static final Pattern SPURIOUS_YEAR = Pattern.compile("^[0-9]{4}年");

    // 한국민족문화대백과사전 신안군, 지도읍 (E0033161). Match the observed spelling
    // only in its legal village slot. 裡 and 裏 elsewhere may be ordinary words.
    private record Village(String traditional, String simplified, Pattern spelling) {
        Village(String traditional, String simplified, String variants) {
            this(traditional, simplified, Pattern.compile("(?:" + variants + ")[里裡裏](?=$|[\\h0-9山,，])"));
        }
    }
    private static final Map<String, Village> VILLAGES = Map.of(
            "읍내리", new Village("邑內", "邑内", "邑?[內内]"),
            "봉리", new Village("鳳", "凤", "[鳳凤]"),
            "어의리", new Village("於義", "于义", "[於于]?[義义]"),
            "감정리", new Village("甘井", "甘井", "甘井"),
            "선도리", new Village("蟬島", "蝉岛", "[蟬蝉仙][島岛]"));

    private FacilityPlaceNames() {}

    static String name(Text ko, String locale, String value) {
        if (value == null || !ko.current() || !"지도읍 보건지소".equals(ko.name())
                || ko.roadAddress() == null || !JIDO.matcher(ko.roadAddress()).find()) return value;
        return switch (locale) {
            case "ja" -> "地島邑保健センター".equals(value) ? "智島邑保健センター" : value;
            case "zh-cn" -> "智道邑健康中心".equals(value) ? "智岛邑健康中心" : value;
            case "zh-tw", "zh-hk" -> "智道邑健康中心".equals(value) ? "智島邑健康中心" : value;
            default -> value;
        };
    }

    // An unknown shape within the scope returns null so that the caller can withhold publication.
    static String normalize(Text ko, String target, String translated, boolean road) {
        if (ko == null || !"ko".equals(ko.locale()) || translated == null || target == null) return translated;
        String lang = target.toLowerCase(Locale.ROOT);
        if (!TARGETS.contains(lang)) return translated;
        String original = road ? ko.roadAddress() : ko.jibunAddress();
        if (original == null) return translated;
        String clean = original.strip().replaceAll("\\h+", " ");
        var district = JIDO.matcher(clean);
        if (!district.find()) return translated;
        String local = clean.substring(district.end());
        var key = (road ? STREET : PARCEL).matcher(local);
        var prefix = DISTRICT.matcher(translated);
        if (!ko.current() || !key.lookingAt() || !prefix.find()
                || translated.indexOf("新安郡") != translated.lastIndexOf("新安郡")) return null;

        // A pivot address can omit the Korean building note. The building or lot number
        // must still match here and the caller verifies the entire provider number set.
        if (!Pattern.compile("(?<![0-9-])" + key.group(2) + "(?![0-9-])").matcher(translated).find())
            return null;
        boolean simple = lang.equals("zh-cn");
        if (!simple && !lang.equals("ja") && !FacilityTranslationRefresh.acceptable(clean, translated, 500))
            return null;
        String eup = simple ? "智岛邑" : "智島邑";
        String before = translated.substring(0, prefix.start(1));
        String rest = translated.substring(prefix.end());
        if (rest.isBlank()) return null;
        if (SPURIOUS_YEAR.matcher(before).find()) {
            if (!road || !local.equals("해제지도로 1953") || !before.startsWith("1953年 ")
                    || !rest.equals(lang.equals("ja") ? "海済地路" : "海濟島路")
                    || !FacilityTranslationRefresh.acceptable(clean, translated, 500)) return null;
            before = "1953, " + before.substring("1953年 ".length());
        }
        if (road) {
            // 읍내길 follows 지도읍. Both consecutive 읍 syllables are intentional.
            if (key.group(1).equals("읍내길") && !lang.equals("ja")) {
                var street = Pattern.compile("^(?:邑|阴)?[内內](?=路)").matcher(rest);
                if (!street.find()) return null;
                rest = (simple ? "邑内" : "邑內") + rest.substring(street.end());
            }
        } else {
            Village village = VILLAGES.get(key.group(1));
            if (village == null) return null;
            var spelling = village.spelling().matcher(rest);
            if (!spelling.lookingAt()) return null;
            rest = (simple ? village.simplified() : village.traditional()) + "里" + rest.substring(spelling.end());
        }
        if (clean.endsWith(" 지도읍 상설시장")) rest = MARKET.matcher(rest).replaceFirst(eup);
        String result = before + eup + translated.substring(prefix.end(1), prefix.end()) + rest;
        return result.length() <= 500 ? result : null;
    }
}
