package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityVerifiedParts.match;
import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FacilityVerifiedPartsTest {
    private static final String TRUNCATED = "민락국민체육센터 지하 1층A,\n민락국민체육센터 지하 1";
    private static final String ROAD = "경기도 의정부시 민락로 273, 민락국민체육센터 (민락동)";
    private static final String LOT = "경기도 의정부시 민락동 880 민락국민체육센터";
    private static final String RESERVOIR = "전북특별자치도 완주군 화산면 운제리 3 (운제리 753-2일원)";
    private static final String PIER = "전남광주통합특별시 신안군 증도면 병풍리 기점산착장 일원";
    private static final String TEMPLE = "전남광주통합특별시 동구 중앙로 197 (금남로4가)";

    private static Text source(String name, String road, String lot) {
        return new Text(1, "ko", name, road, lot, "a".repeat(64), "SOURCE", "SOURCE",
                "NO_RESULT", "UNAVAILABLE", false, 1, null, null, true);
    }

    @Test void unseenConflictsAreDetectedWithoutCopyingAnotherRegistrationsLabels() {
        var lot = source("호수공원", "", "충청북도 예시군 예시면 솔리 21 (솔리 82-1 일원)");
        var floor = source("문화체육센터 지하 2층A,\n문화체육센터 지하 2", "예시로 24", null);
        var pier = source("선착장 인근 시설", null, "전남광주통합특별시 예시군 예시면 예시리 본섬 선착장 일원");
        for (var item : List.of(lot, floor, pier)) {
            assertTrue(FacilitySourceReview.ambiguous(item));
            assertTrue(match(item).isEmpty());
        }
        assertFalse(FacilitySourceReview.ambiguous(source("호수공원", "", "예시군 예시면 솔리 21 (솔리 21 일원)")));
        assertFalse(FacilitySourceReview.ambiguous(source("문화체육센터 지하 2층B", "예시로 24", null)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"en", "ja", "zh-cn", "zh-tw", "zh-hk"})
    void verifiedFragmentsKeepOnlyTheSupportedNumbersAndPlaceNames(String locale) {
        var center = match(source(TRUNCATED, ROAD, LOT)).orElseThrow();
        var reservoir = match(source("경천저수지 공중화장실", "", RESERVOIR)).orElseThrow();
        var peter = match(source("12사도 베드로의 집", null, PIER)).orElseThrow();
        var entrance = match(source("원각사 입구", TEMPLE, "")).orElseThrow();
        for (var site : List.of(center, reservoir, peter, entrance)) {
            assertFalse(site.name(locale).isBlank());
            assertNotEquals(site.road(locale) == null, site.lot(locale) == null);
            assertFalse((site.name(locale) + site.road(locale) + site.lot(locale))
                    .matches("(?s).*[\\p{IsHangul}\\p{Cc}<>].*"));
        }
        assertEquals("202638200000100034", center.managementNumber());
        assertTrue(center.name(locale).contains("1"));
        assertFalse(center.name(locale).matches(".*\\b[AB]\\b.*|.*1[층階楼樓][AB].*"));
        assertTrue(center.road(locale).contains("273"));
        assertEquals("202647210000100002", reservoir.managementNumber());
        assertFalse(reservoir.lot(locale).matches(".*[0-9].*"));
        if (!locale.equals("en")) {
            assertTrue(reservoir.name(locale).startsWith("庚川"));
            assertTrue(reservoir.lot(locale).endsWith(locale.equals("zh-cn") ? "云梯里" : "雲梯里"));
        }
        assertEquals("202659100000100170", peter.managementNumber());
        assertTrue(peter.lot(locale).matches("Near .*|.*(?:附近|付近)"));
        assertFalse(peter.lot(locale).matches(".*[0-9].*"));
        for (var partial : List.of(center, reservoir, peter)) assertEquals("EN_ADDR_DETAIL", partial.reason());
        assertEquals("202258050000100016", entrance.managementNumber());
        assertTrue(entrance.road(locale).contains("197"));
        assertTrue(entrance.road(locale).contains("4"));
        assertNull(entrance.reason());
    }

    @Test void spellingChangesAreNarrowAndDoNotCaptureOtherFacilitiesOrCorrectedSources() {
        assertTrue(FacilityVerifiedParts.relevant(source(TRUNCATED.replace("\n", "\r\n"), ROAD, LOT)));
        assertTrue(match(source(TRUNCATED.replace('\n', ' '), ROAD, LOT)).isPresent());
        assertTrue(match(source(TRUNCATED + "층B", ROAD, LOT)).isEmpty());
        assertTrue(match(source("민락국민체육센터 지하 1층A", ROAD, LOT)).isEmpty());
        assertTrue(match(source(TRUNCATED, ROAD.replace("273", "274"), LOT)).isEmpty());
        assertTrue(match(source(TRUNCATED, ROAD, LOT.replace("880", "881"))).isEmpty());
        assertTrue(match(source("경천저수지 공중화장실", "", RESERVOIR.replace("753-2", "753-3"))).isEmpty());
        assertTrue(match(source("경천저수지 공중화장실", "", RESERVOIR.replace("완주군", "다른군"))).isEmpty());
        assertTrue(match(source("경천저수지 공중화장실", "확인로 12", RESERVOIR)).isEmpty());
        assertTrue(match(source("12사도 베드로의 집", "", PIER.replace("기점산착장", "대기점도 선착장"))).isPresent());
        assertTrue(match(source("12사도 베드로의 집", "", PIER.replace("기점산착장", "소기점도 선착장"))).isEmpty());
        assertTrue(match(source("12사도 베드로의 집", "", PIER.replace("기점산착장 일원", "산 170-2"))).isEmpty());
        assertTrue(match(source("대기점도 선착장", "", PIER)).isEmpty());
        assertTrue(match(source("원각사 공중화장실", TEMPLE, null)).isEmpty());
        assertTrue(match(source("원각사 입구", "중앙로 197 (금남로4가)", null)).isEmpty());
        assertTrue(match(source("원각사 입구", TEMPLE, "다른 필지")).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> match(source("원각사 입구", TEMPLE, null)).orElseThrow().name("ko"));
    }

    @Test void onlyUnmodifiedCurrentKoreanSourcesQualify() {
        assertFalse(FacilityVerifiedParts.relevant(null));
        for (String field : List.of("locale", "manual", "reviewed", "old", "status", "source")) {
            var row = new Text(1, field.equals("locale") ? "en" : "ko", "원각사 입구", TEMPLE, "", "a".repeat(64),
                    field.equals("status") ? "MACHINE_TRANSLATED" : "SOURCE",
                    field.equals("source") ? "MANUAL" : "SOURCE", "SOURCE", "SOURCE", field.equals("manual"),
                    1, null, field.equals("reviewed") ? LocalDateTime.of(2026, 1, 1, 0, 0) : null, !field.equals("old"));
            assertFalse(FacilityVerifiedParts.relevant(row), field);
        }
    }
}
