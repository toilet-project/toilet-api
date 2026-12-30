package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationRefresh.acceptable;
import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationRefresh.chineseAddressIssue;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.util.regex.Pattern;

/** A Latin proper name may survive localization when both translation paths agree on its identifier. */
final class FacilityHongKongAlias {
    private static final Pattern KOREAN = Pattern.compile("[가-힣]{2,16} ?([0-9]{1,4}|[A-Z])");
    private static final Pattern LATIN = Pattern.compile("[A-Z][a-z]{1,24}(?: [A-Z][a-z]{1,24}){0,3}( ?[0-9]{1,4}| [A-Z])");
    private static final String DIRECT = "GOOGLE_NMT_KO";
    private static final String PIVOT = "GOOGLE_NMT_EN_PIVOT";

    private FacilityHongKongAlias() {}

    static boolean accepts(Text ko, Text tw, Text en, Text cn) {
        if (ko == null || !"ko".equals(ko.locale()) || !ko.current() || ko.manualOverride()
                || ko.reviewedAt() != null || !"SOURCE".equals(ko.status()) || !"SOURCE".equals(ko.source())
                || ko.sourceHash() == null || ko.sourceHash().isBlank() || ko.name() == null
                || ko.name().contains("화장실") || ko.name().contains("변소")
                || !trusted(ko, tw, "zh-tw", DIRECT, DIRECT)
                || !trusted(ko, en, "en", DIRECT, "MOIS_JUSO_ORIGINAL")
                || !trusted(ko, cn, "zh-cn", PIVOT, PIVOT)
                || !acceptable(ko.name(), tw.name(), 255) || !tw.name().equals(en.name())
                || !tw.name().equals(cn.name())) return false;

        var original = KOREAN.matcher(ko.name());
        var romanized = LATIN.matcher(tw.name());
        boolean brand = "gs칼텍스".equalsIgnoreCase(ko.name()) && "GS Caltex".equals(tw.name());
        return (brand || original.matches() && romanized.matches() && original.group(1).equals(romanized.group(1).trim()))
                && chineseAddressIssue(ko.roadAddress(), tw.roadAddress()) == null
                && chineseAddressIssue(ko.jibunAddress(), tw.jibunAddress()) == null;
    }

    private static boolean trusted(Text ko, Text row, String locale, String source, String addressSource) {
        return row != null && locale.equals(row.locale()) && ko.toiletId() == row.toiletId()
                && row.current() && !row.manualOverride() && row.reviewedAt() == null
                && ko.sourceHash().equals(row.sourceHash()) && "MACHINE_TRANSLATED".equals(row.status())
                && source.equals(row.source()) && "TRANSLATED".equals(row.addressStatus())
                && addressSource.equals(row.addressSource())
                && ((row.roadAddress() != null && !row.roadAddress().isBlank())
                    || (row.jibunAddress() != null && !row.jibunAddress().isBlank()));
    }
}
