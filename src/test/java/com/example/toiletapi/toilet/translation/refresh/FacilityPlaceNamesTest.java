package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityPlaceNames.normalize;
import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FacilityPlaceNamesTest {
    private static final String KO = "전남광주통합특별시 신안군 지도읍 ";
    private static final String TW = "全羅南道光州綜合特別市新安郡";

    @Test void placeInNameNeedsAnExactFacilityAndDistrictMatch() {
        var ko = new Text(1, "ko", "지도읍 보건지소", KO + "지도증도로 9-1", null, "a".repeat(64),
                "SOURCE", "SOURCE", "SOURCE", "SOURCE", false, 1, null, null, true);
        assertEquals("智島邑保健センター", FacilityPlaceNames.name(ko, "ja", "地島邑保健センター"));
        assertEquals("智岛邑健康中心", FacilityPlaceNames.name(ko, "zh-cn", "智道邑健康中心"));
        assertEquals("智島邑健康中心", FacilityPlaceNames.name(ko, "zh-tw", "智道邑健康中心"));
        assertEquals("智道邑健康中心", FacilityPlaceNames.name(source(KO + "지도증도로 9-1", null), "zh-tw", "智道邑健康中心"));
    }

    private static Text source(String road, String lot) {
        return new Text(1, "ko", "예시A", road, lot, "a".repeat(64),
                "SOURCE", "SOURCE", "SOURCE", "SOURCE", false, 1, null, null, true);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "ja|해제지도로 82-9|慈道邑海済地路82-9|智島邑海済地路82-9",
            "ja|지도증도로 83|自道邑自道路83|智島邑自道路83",
            "ja|송도2길 12|芝島邑松島2街12|智島邑松島2街12",
            "ja|읍내길 39|紫道邑ウムネギル39|智島邑ウムネギル39",
            "zh-CN|읍내길 10-1|知岛邑阴内路 10-1|智岛邑邑内路 10-1",
            "zh-cn|해제지도로 52-2|知岛邑海济岛路 52-2|智岛邑海济岛路 52-2",
            "zh-cn|참도길 17|智岛邑昌道路17|智岛邑昌道路17",
            "zh-tw|읍내길 5-9|知島邑邑內路5-9|智島邑邑內路5-9",
            "zh-hk|읍내길 12-3, 지도읍 상설시장|智道邑內路12-3號智道邑常設市場|智島邑邑內路12-3號智島邑常設市場",
            "zh-tw|송도2길 26|智島邑松島2街26號|智島邑松島2街26號",
            "zh-tw|지도증도로 3-1|智島邑智島正道路3-1|智島邑智島正道路3-1",
            "zh-hk|매계길 67|知島邑梅溪路67|智島邑梅溪路67",
            "zh-hk|참도길 48-6|智道邑昌道路48-6號|智島邑昌道路48-6號",
            "zh-hk|해제지도로 38-5|知島邑海濟島路38-5|智島邑海濟島路38-5"
    })
    void preservesTheStreetNumbersAndMakesASecondPassANoOp(String lang, String road, String raw, String expected) {
        var ko = source(KO + road, null);
        String actual = normalize(ko, lang, TW + raw, true);
        assertEquals(TW + expected, actual);
        assertTrue(FacilityTranslationRefresh.acceptable(ko.roadAddress(), actual, 500));
        assertEquals(actual, normalize(ko, lang, actual, true));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "읍내리 5|智道邑邑內裡5號|智島邑邑內里5號",
            "읍내리 85-1|智道邑內裡85-1|智島邑邑內里85-1",
            "읍내리 74-3 지도읍 상설시장|智道邑內裡74-3號智道邑常設市場|智島邑邑內里74-3號智島邑常設市場",
            "봉리 2-3|智島邑鳳裡2-3|智島邑鳳里2-3",
            "선도리 27|知島邑仙島裡27|智島邑蟬島里27",
            "선도리 5-3|智島邑仙島裡5-3|智島邑蟬島里5-3",
            "어의리 20-1|智島邑義裡20-1|智島邑於義里20-1",
            "감정리 38|智道邑甘井裡38|智島邑甘井里38"
    })
    void usesOnlyTheKoreanVillageInTheParcelField(String lot, String raw, String expected) {
        var ko = source(null, KO + lot);
        for (String lang : List.of("zh-tw", "zh-hk")) {
            String spelling = lang.equals("zh-hk") ? raw.replace('裡', '裏') : raw;
            String actual = normalize(ko, lang, TW + spelling, false);
            assertEquals(TW + expected, actual);
            assertTrue(FacilityTranslationRefresh.acceptable(ko.jibunAddress(), actual, 500));
            assertEquals(actual, normalize(ko, lang, actual, false));
        }
    }

    @Test void numberMayPrecedeTheDistrictButOnlyTheConfirmedStreetCanLoseTheYearMarker() {
        var ko = source(KO + "해제지도로 1953", KO + "감정리 777-4");
        String road = "1953年 全南光州新安郡慈道邑海済地路";
        String correct = "1953, 全南光州新安郡智島邑海済地路";
        assertEquals(correct, normalize(ko, "ja", road, true));
        assertEquals(correct, normalize(ko, "ja", correct, true));
        for (String lang : List.of("zh-tw", "zh-hk")) {
            assertEquals("1953, " + TW + "智島邑海濟島路", normalize(ko, lang, "1953年 " + TW + "智島邑海濟島路", true));
        }
        assertNull(normalize(ko, "ja", road.replace("海済地路", "梅溪路"), true));
        assertNull(normalize(ko, "ja", road.replace("全南", "2 全南"), true));
        assertEquals("1953 全罗南道光州新安郡智岛邑海济岛路",
                normalize(ko, "zh-cn", "1953 全罗南道光州新安郡知岛邑海济岛路", true));
        assertEquals("777-4, 全羅南道光州綜合特區新安郡智島邑甘井里",
                normalize(ko, "zh-tw", "777-4, 全羅南道光州綜合特區新安郡智道邑甘井裡", false));
        assertNull(normalize(source(KO + "읍내길 1953", null), "ja", road, true));
    }

    @Test void unknownOrContradictoryDistrictsVillagesAndNumbersAreWithheld() {
        var ko = source(KO + "해제지도로 38-8", KO + "읍내리 39-5");
        assertNull(normalize(ko, "ja", "海南郡慈道邑海済地路38-8", true));
        assertNull(normalize(ko, "ja", TW + "正東邑海済地路38-8", true));
        assertNull(normalize(ko, "ja", TW + "慈道邑海済地路38-8" + TW, true));
        assertNull(normalize(ko, "zh-tw", TW + "知島邑海濟島路138-8", true));
        assertNull(normalize(ko, "zh-tw", TW + "知島邑海濟島路38-8號2樓", true));
        assertNull(normalize(ko, "zh-hk", TW + "智道邑甘井裏39-5", false));
        assertNull(normalize(ko, "zh-hk", TW + "智道邑邑內裏39-52", false));
        assertNull(normalize(ko, "zh-hk", TW + "智道邑邑內裏5-39", false));
    }

    @Test void neverChangesOtherCountiesEnglishOrUnrelatedFreeText() {
        String raw = TW + "智道邑海濟島路12號知島邑商店裏";
        for (String road : List.of("전남 신안군 증도면 해제지도로 12", "전남 다른군 지도읍 해제지도로 12",
                "다른시 다른구 예시로 12, 신안군 지도읍 상설시장")) {
            assertEquals(raw, normalize(source(road, null), "zh-hk", raw, true));
        }
        var ko = source(KO + "해제지도로 12", null);
        assertEquals(raw, normalize(ko, "en", raw, true));
        assertNull(normalize(ko, "ja", null, false));
        assertEquals(TW + "智島邑海濟島路12號知島邑商店裏", normalize(ko, "zh-hk", raw, true));
    }
}
