package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityAddressPlan.of;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class FacilityAddressPlanTest {
    private static final String BASE = "가상시 동구 예시로3번길 15-1";
    private static final String LOT = "가상시 동구 예시동2가 산 13-2";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void preservesLegacyQueriesButExpandsUnambiguousMetropolitanAndRuralParcels() {
        assertEquals("가상시 예시로 지하12", of("역", "가상시 예시로 지하12", null).road());
        assertFalse(of("역", BASE, LOT).requiresConfirmation());
        var ordinary = of("주유소", BASE + " (가상동)", "가상시 동구 가상동 12 번지1 호");
        assertFalse(ordinary.blocked());
        assertEquals(BASE + " (가상동)", ordinary.road());
        assertEquals("대전광역시 서구 예시동 123", of("역", null, "대전 서구 예시동 123").jibun());
        var rural = of("정류장", "가상도 가상군 예시면 솔리 206번지 21호", null);
        assertNull(rural.road());
        assertFalse(rural.blocked());
        assertEquals("가상도 가상군 예시면 솔리 206-21", rural.jibun());
        assertTrue(of("정류장", "가상도 가상군 예시면 솔리 206번지 21호", "가상도 가상군 예시면 솔리 206-1").blocked());
        assertTrue(of("정류장", "가상시 예시동 12번지 3호", null).blocked());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "시립도서관|시립도서관겸의회청", "예시2동 행정복지센터 3층|예시2동주민센터",
            "주차관리과 별관|시청별관", "예시3동 행정복지센터|예시3동 공공복합청사"
    })
    void protectsAdministrativeNumbersAndDistinguishesALibraryFromAWing(String name, String note) {
        var plan = of(name, BASE + " (솔동, " + note + ")", null);
        assertEquals(BASE, plan.road());
        assertTrue(plan.requiresConfirmation());
        var official = JSON.createObjectNode().put("korAddr", BASE + " (솔동)");
        assertTrue(plan.matchesOfficial(official));
        assertFalse(plan.matchesOfficial(official.put("korAddr", BASE + " (다른동)")));
        assertFalse(plan.matchesOfficial(official.put("korAddr", BASE)));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "공원 지하주차장 지하2층|주차장 지하2층", "예시4치안센터|예시4치안센터",
            "공원 제2화장실|2공원(동구)", "예시시장2주차장|예시시장 제2주차장",
            "센터|공공도서관", "병원|예시병원", "KOTRA|무역공사(코트라)"
    })
    void requiresTheSameLegalDistrictAndExactMountainLotAfterRemovingRepeatedNotes(String name, String note) {
        var plan = of(name, BASE + ", " + note + " (예시동2가)", LOT + " " + note);
        assertEquals(BASE, plan.road());
        assertEquals("가상시 동구 예시동2가 산13-2", plan.jibun());
        assertTrue(plan.requiresConfirmation());
        var row = JSON.createObjectNode().put("korAddr", BASE + " (예시동2가)")
                .put("mtYn", "1").put("lnbrMnnm", "13").put("lnbrSlno", "2");
        assertTrue(plan.matchesOfficial(row));
        for (String field : List.of("mtYn", "lnbrMnnm", "lnbrSlno"))
            assertFalse(plan.matchesOfficial(row.deepCopy().put(field, "0")));
        assertFalse(plan.matchesOfficial(row.deepCopy().put("korAddr", BASE + " (예시동3가)")));
        assertFalse(plan.matchesOfficial(row.deepCopy().put("korAddr", BASE + "0 (예시동2가)")));
        assertFalse(plan.matchesOfficial(row.deepCopy().put("korAddr", BASE.replace("15-1", "지하15-1") + " (예시동2가)")));
        assertTrue(of(name, BASE + ", " + note + " (예시동3가)", LOT + " " + note).blocked());
    }

    @Test void rechecksBothTheBasementAndTheLotEvenForAnUnannotatedVerifiedDistrict() {
        var plan = of("상가", "가상시 동구 가상로 지하 56 (가상로1가)", "가상시 동구 가상로1가 41");
        assertEquals("가상시 동구 가상로 지하56", plan.road());
        assertTrue(plan.requiresConfirmation());
        var row = JSON.createObjectNode().put("korAddr", "가상시 동구 가상로 지하56 (가상로1가)")
                .put("mtYn", "0").put("lnbrMnnm", "41").put("lnbrSlno", "0");
        assertTrue(plan.matchesOfficial(row));
        assertFalse(plan.matchesOfficial(row.put("korAddr", "가상시 동구 가상로 56 (가상로1가)")));
        assertTrue(of("상가", "가상로 지하 56 (가상로1가)", null).blocked());
    }

    @ParameterizedTest
    @ValueSource(strings = {"주차장 지하2층", "관리동 지하1층", "공원(생태연못) 입구", "센터 별관",
            "센터 서관", "센터 A동", "센터 1동", "센터 101호", "센터 후문", "예시2치안센터", "센터 2층", "공공공사(후문)"})
    void neverStripsConflictingOrUnprovenLocationDetails(String note) {
        String road = BASE + ", " + note + " (예시동2가)";
        assertTrue(of("공원 지하주차장 지하1.5층", road, LOT + " " + note).blocked());
    }

    @Test void repeatedLotAndParkNumberMustMatchTheirIndependentSource() {
        String lot = "가상시 동구 가상동1009";
        assertTrue(of("박물관", BASE + " (가상동,1009)", lot).requiresConfirmation());
        assertTrue(of("박물관", BASE + " (가상동,1008)", lot).blocked());
        assertTrue(of("공원 제1화장실", BASE + ", 1공원 (가상동)", lot).requiresConfirmation());
        assertTrue(of("공원 제2화장실", BASE + ", 1공원 (가상동)", lot).blocked());
        assertTrue(of("공원 제1화장실", BASE + ", 1공원 (가상동)", null).blocked());
        assertTrue(of("주차장 지상1층", BASE + ", 관리동 1층 (가상동)", lot).blocked());
    }

    @Test void leavesDuplicateNameFragmentsAndAmbiguousLocationsForReview() {
        assertTrue(of("체육센터 지하 1층A,\n체육센터 지하 1", BASE, LOT).blocked());
        assertTrue(of("체육센터 지하 1층A", BASE, LOT).blocked());
        assertTrue(of("예시치안센터", BASE + ", 예시2치안센터 (예시동2가)", LOT + " 예시2치안센터").blocked());
        assertTrue(of("사찰", "중앙로 197 (중앙로4가)", null).blocked());
        assertTrue(of("시설", null, LOT + " (예시동2가 753-2일원)").blocked());
        assertTrue(of("시설12", null, "가상도 가상군 예시면 솔리 선착장 일원").blocked());
        assertTrue(of("시설", BASE + ", 도서관 (예시동2가)", LOT + " 다른건물").blocked());
    }
}
