package com.example.toiletapi.toilet.translation.refresh;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Verify placement as well as digits. The caller still checks all numbers, script and length. */
final class FacilityNameGuard {
    private static final String HAN = "〇一二三四五六七八九";
    private static final String DIGITS = "0-9" + HAN + "十百千萬万兩两";
    private static final Pattern FLOOR = Pattern.compile("(?i)(?<![" + DIGITS + ".-])(?:"
            + "(?<![a-z])b(?:asement)?(?: +(?:floor|level))? *([0-9]{1,3})(?=(?:f|st|nd|rd|th)?(?:[^a-z0-9.]|$))"
            + "|\\b(?:floor|level) +([0-9]{1,3})(?![0-9.])"
            + "|(?:(지하|地下) *(?:第 *)?)?([0-9]{1,3}|[一二三四五六七八九]) *"
            + "(?:[층樓楼層层階]|f\\b|(?:(?:st|nd|rd|th) *)?(basement +)?floor\\b))");
    private static final Pattern ORDINAL = Pattern.compile("제 *([1-9])(?![0-9.-])");
    private static final Pattern FRACTION = Pattern.compile(
            "(?i)(?:(?:\\bb(?:asement)?|지하|地下) *[0-9]+\\.[0-9]+|[0-9]\\.[0-9]+ *[층階楼樓层層])");
    private static final Pattern HALF_BASEMENT = Pattern.compile(
            "(?i)(?:\\bBasement +([1-9][0-9]?\\.5)|(?:지하|地下) *([1-9][0-9]?\\.5) *[층階楼樓层層])$");
    private static final Pattern SECTION = Pattern.compile("(?:[fF])? *([AB])(?:座|區|区)?");
    private static final Pattern ANNEX = Pattern.compile("(?i)별관|\\bannexe?\\b|別館|别馆|別棟|别栋");

    private FacilityNameGuard() {}

    static String verified(String from, String target, String source, String translated) {
        if (source == null || translated == null) return null;
        // A fractional basement needs an explicit, identical level. Never round it to
        // the whole floor in the building's address or infer it from isolated digits.
        if (FRACTION.matcher(source).find() || FRACTION.matcher(translated).find()) {
            String level = halfBasement(source);
            if (level == null || !level.equals(halfBasement(translated))) return null;
        }
        if (ANNEX.matcher(source).find() && !ANNEX.matcher(translated).find()) return null;
        boolean cjk = "ja".equals(target) || "zh-tw".equals(target) || "zh-cn".equals(target);
        if ("ko".equals(from) && "zh-tw".equals(target)) {
            if ("gs칼텍스".equalsIgnoreCase(source) && !"GS Caltex".equals(translated)) return null;
            if ("에이디에너지(주)".equals(source) && !translated.matches("AD ?能源(?:股份)?有限公司")) return null;
            // Neither guessed Hanja nor a former business name can identify a new operator.
            if ("서일산업(주)장유주유소".equals(source)
                    && !translated.matches("Seoil ?(?:產業|實業)(?:股份)?有限公司 ?Jangyu ?加油站")) return null;
        }

        var original = FLOOR.matcher(source);
        var candidate = FLOOR.matcher(translated);
        boolean hasFloor = original.find();
        if (hasFloor != candidate.find()) return null;
        if (hasFloor) {
            int a = group(original);
            int b = group(candidate);
            String number = original.group(a);
            String output = candidate.group(b);
            if (basement(original) != basement(candidate)
                    || !section(source, original).equals(section(translated, candidate))) return null;
            if (!number.equals(output)) {
                int digit = HAN.indexOf(output);
                if (!cjk || digit < 1 || !number.equals(Integer.toString(digit))) return null;
                translated = translated.substring(0, candidate.start(b)) + number + translated.substring(candidate.end(b));
            }
            if (original.find() || candidate.find()) return null;
        }

        var ordinal = ORDINAL.matcher(source);
        if (cjk && "ko".equals(from) && ordinal.find()) {
            String digit = ordinal.group(1);
            if (!ordinal.find()) translated = translated.replaceFirst(
                    "第" + HAN.charAt(Integer.parseInt(digit)) + "(?![" + DIGITS + "])", "第" + digit);
        }
        return translated;
    }

    private static String halfBasement(String name) {
        var match = HALF_BASEMENT.matcher(name);
        if (!match.find() || FRACTION.matcher(name.substring(0, match.start())).find()
                || FLOOR.matcher(name).find()) return null;
        return match.group(1) != null ? match.group(1) : match.group(2);
    }

    private static String section(String name, Matcher floor) {
        // The basement prefix pattern ends at the number in e.g. "Basement 1F A".
        var tail = SECTION.matcher(name.substring(floor.end()));
        return tail.matches() ? tail.group(1) : "";
    }

    private static int group(Matcher floor) {
        if (floor.group(1) != null) return 1; // B3 or Basement Level 3
        return floor.group(2) != null ? 2 : 4; // Floor 3 or a suffixed floor
    }

    private static boolean basement(Matcher floor) {
        return floor.group(1) != null || floor.group(3) != null || floor.group(5) != null;
    }
}
