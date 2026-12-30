package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityTranslationRefresh.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import com.example.toiletapi.toilet.translation.ToiletTranslationModels.TranslationInput;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Job;
import com.example.toiletapi.toilet.translation.refresh.FacilityTranslationQueue.Source;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FacilityTranslationRefreshTest {
    private static final String HASH = "a".repeat(64);
    private static final String NMT = "GOOGLE_NMT_KO";
    private static final String LOCAL = "LOCAL_HK_FROM_TW_V1";
    private static final String LLM = "GOOGLE_LLM_KO";

    private static Source source(boolean nameUnchanged, boolean addressUnchanged) {
        var job = new Job(1, "token", 0, "previous", nameUnchanged, addressUnchanged);
        var ko = new Text(1, "ko", "역 공중화장실", "예시3길 12-34", "예시동 8", HASH, "SOURCE",
                "SOURCE", "SOURCE", "SOURCE", false, 2, null, null, true);
        return new Source(job, ko, 0);
    }

    private static Text taiwan(String name, String road, String source) {
        return new Text(1, "zh-tw", name, road, "測試洞 8", HASH, "MACHINE_TRANSLATED",
                source, "TRANSLATED", source, false, 1, null, null, true);
    }

    @Test void lotNumbersKeepTheirOrderAndGroupingEvenWhenTheStreetMoves() {
        String original = "예시3길 12-34";
        assertTrue(acceptable(original, "12-34, Yesi 3-gil", 500));
        assertTrue(acceptable(original, "測試３街 １２－３４", 500));
        for (String input : List.of("34-12, Yesi 3-gil", "12 34, Yesi 3-gil", "12, Yesi 3-34",
                "12-34-3, Yesi", "12-34, Yesi 3-gil 3", "12-34, Yesi"))
            assertFalse(acceptable(original, input, 500), input);
    }

    @Test void hongKongLocalizesTheFacilityNameWithoutReplacingStreetNames() {
        var result = hongKong(source(false, false), taiwan("捷運站公共廁所", "公車站臺3街 12-34", NMT), null)
                .orElseThrow();
        assertEquals("zh-hk", result.locale());
        assertEquals("地鐵站公眾洗手間", result.name());
        assertEquals("公車站台3街 12-34", result.roadAddress());
        assertEquals("測試洞 8", result.jibunAddress());
        assertEquals(LOCAL, result.source());
        assertEquals(LOCAL, result.addressSource());
        assertEquals(HASH, result.expectedSourceHash());
    }

    @Test void untrustedIncompleteOrDamagedTranslationsAreNotPublished() {
        var source = source(false, false);
        assertTrue(hongKong(source, null, null).isEmpty());
        for (String name : List.of("Name", "地鐵站", "한글公共廁所", "<b>公共廁所</b>", "公廁".repeat(60)))
            assertTrue(hongKong(source, taiwan(name, "測試3街 12-34", NMT), null).isEmpty(), name);
        for (String road : List.of("", "Road 3 12-34", "測試3街 34-12", "測試3街 12 34", "한글3街 12-34"))
            assertTrue(hongKong(source, taiwan("公廁", road, NMT), null).isEmpty(), road);
        assertTrue(hongKong(source, taiwan("公廁", "測試3街 12-34", "LEGACY"), null).isEmpty());
        var stale = new Text(1, "zh-tw", "公廁", "測試3街 12-34", "測試洞 8", "previous",
                "MACHINE_TRANSLATED", NMT, "TRANSLATED", NMT, false, 1, null, null, false);
        assertTrue(hongKong(source, stale, null).isEmpty());
    }

    @Test void addressOnlyRecheckRequiresAnUntouchedNameFromTheRightTranslationPath() {
        var pending = new Text(1, "zh-tw", "測試公共廁所", null, null, HASH, "MACHINE_TRANSLATED",
                NMT, "NO_RESULT", FacilityTranslationQueue.REJECTED_ADDRESS, false, 1, null, null, true);
        assertTrue(FacilityTranslationQueue.missingAddress(pending));
        assertTrue(hongKong(source(false, false), pending, null).isEmpty());
        for (String other : List.of("UNAVAILABLE", "MANUAL", "MOIS_JUSO_NO_RESULT", NMT)) {
            var unrelated = new Text(1, "zh-tw", pending.name(), null, null, HASH, "MACHINE_TRANSLATED",
                    NMT, "NO_RESULT", other, false, 1, null, null, true);
            assertFalse(FacilityTranslationQueue.missingAddress(unrelated));
        }
        var reviewed = new Text(1, "zh-tw", pending.name(), null, null, HASH, "MACHINE_TRANSLATED",
                NMT, "NO_RESULT", pending.addressSource(), false, 1, null, LocalDateTime.now(), true);
        assertFalse(FacilityTranslationQueue.missingAddress(reviewed));
        var stale = new Text(1, "zh-tw", pending.name(), null, null, HASH, "MACHINE_TRANSLATED",
                NMT, "NO_RESULT", pending.addressSource(), false, 1, null, null, false);
        assertFalse(FacilityTranslationQueue.missingAddress(stale));
    }

    @Test void onlyAnIsolatedAddressNumberMismatchCanLeaveANameWithoutAnotherRequest() {
        var source = source(false, false);
        var fields = List.of("역 공중화장실", "예시3길 12-34", "예시동 8");
        var safeNameOnly = List.of("公廁", "測試3街 34-12", "測試洞 8");
        for (var response : List.of(safeNameOnly, List.of("公廁", "測試3街 34-12"),
                List.of("公廁", "測試3街 34-12", "<bad>"), List.of("公廁 6", "測試3街 34-12", "測試洞 8"),
                List.of("Name", "測試3街 34-12", "測試洞 8"))) {
            var queue = mock(FacilityTranslationQueue.class);
            var provider = mock(FacilityTranslationProvider.class);
            var budget = mock(TranslationCharacterBudget.class);
            when(queue.claim(true)).thenReturn(Optional.of(source.job()));
            when(queue.source(source.job())).thenReturn(Optional.of(source));
            for (String language : List.of("en", "ja", "zh-cn")) {
                var complete = new Text(1, language, "Name", "Road 3 12-34", null, HASH, "MACHINE_TRANSLATED",
                        NMT, "TRANSLATED", NMT, false, 1, null, null, true);
                when(queue.current(source, language)).thenReturn(Optional.of(complete));
            }
            when(provider.translate("ko", "zh-tw", fields)).thenReturn(response);
            var worker = new FacilityTranslationRefresh(queue, provider, budget);
            assertEquals(FacilityTranslationQueue.Outcome.REVIEW, worker.runOne(true).orElseThrow());
            String reason = response.size() != fields.size() ? "TW_OUTPUT_FIELD_COUNT"
                    : response.getFirst().equals("公廁 6") ? "TW_NAME_NUMBERS" : "TW_ADDR_NUMBERS";
            verify(queue).finish(source.job(), FacilityTranslationQueue.Outcome.REVIEW, reason);
            verify(provider).translate("ko", "zh-tw", fields);
            verifyNoMoreInteractions(provider);
            if (response.equals(safeNameOnly)) {
                var expected = new TranslationInput(1, "zh-tw", "公廁", null, null, HASH, NMT,
                        FacilityTranslationQueue.REJECTED_ADDRESS);
                verify(queue).save(source, expected, Optional.empty(), null);
            } else {
                verify(queue, never()).save(any(), any(), any(), any());
            }
            verify(queue, never()).save(any(), any(), any(), any(), anyBoolean());
        }
    }

    @Test void aFailedRoadLookupDoesNotDiscardDetailedLocationOrReplaceExistingNames() {
        for (String road : List.of("가상시 예시로 12 지하 2층", "가상시 예시로 12 후문", "가상시 예시로 지하12")) {
            var job = source(false, false).job();
            var ko = new Text(1, "ko", "예시", road, "가상시 예시동 3", HASH, "SOURCE",
                    "SOURCE", "SOURCE", "SOURCE", false, 1, null, null, true);
            var source = new Source(job, ko, 0);
            var queue = mock(FacilityTranslationQueue.class);
            var provider = mock(FacilityTranslationProvider.class);
            var budget = mock(TranslationCharacterBudget.class);
            when(queue.claim(true)).thenReturn(Optional.of(job));
            when(queue.source(job)).thenReturn(Optional.of(source));
            for (String language : List.of("en", "ja", "zh-cn")) {
                boolean en = language.equals("en");
                var row = new Text(1, language, "Name", null, null, HASH, "MACHINE_TRANSLATED",
                        en ? NMT : "GOOGLE_NMT_EN_PIVOT", "NO_RESULT", en ? "MOIS_JUSO_NO_RESULT" : "UNAVAILABLE",
                        false, 1, null, null, true);
                when(queue.current(source, language)).thenReturn(Optional.of(row));
            }
            for (String language : List.of("zh-tw", "zh-hk")) {
                var row = new Text(1, language, "測試", "測試路 12", null, HASH, "MACHINE_TRANSLATED",
                        NMT, "TRANSLATED", NMT, false, 1, null, null, true);
                when(queue.current(source, language)).thenReturn(Optional.of(row));
            }
            boolean basement = road.endsWith("지하12");
            if (basement) when(provider.lookupAddress(road, true)).thenReturn(
                    FacilityTranslationProvider.AddressLookup.failure(FacilityTranslationProvider.AddressIssue.NUMBER));
            var worker = new FacilityTranslationRefresh(queue, provider, budget);
            assertEquals(FacilityTranslationQueue.Outcome.REVIEW, worker.runOne(true).orElseThrow());
            verify(queue).finish(job, FacilityTranslationQueue.Outcome.REVIEW,
                    basement ? "EN_ADDR_NUMBER" : "EN_ADDR_DETAIL");
            if (basement) {
                verify(queue).reserve(source);
                verify(provider).lookupAddress(road, true);
            } else verify(queue, never()).reserve(source);
            verifyNoMoreInteractions(provider);
            verifyNoInteractions(budget);
            verify(queue, never()).save(any(), any(), any(), any());
            verify(queue, never()).save(any(), any(), any(), any(), anyBoolean());
        }
    }

    @Test void anEmptyRoadAllowsRecheckOnlyWhenNoIndependentDefectExists() {
        for (String expected : List.of("EN_ADDR_EMPTY", "EN_ADDR_AMBIGUOUS", "EN_ADDR_UNKNOWN",
                "TW_NAME_UNSAFE", "MANUAL_CONFLICT")) {
            var source = source(false, false);
            var queue = mock(FacilityTranslationQueue.class);
            var provider = mock(FacilityTranslationProvider.class);
            var budget = mock(TranslationCharacterBudget.class);
            when(queue.claim(true)).thenReturn(Optional.of(source.job()));
            when(queue.source(source.job())).thenReturn(Optional.of(source));
            var en = new Text(1, "en", "Name", null, null, HASH, "MACHINE_TRANSLATED", NMT, "NO_RESULT",
                    "MOIS_JUSO_NO_RESULT", false, 1, null, null, true);
            when(queue.current(source, "en")).thenReturn(Optional.of(en));
            when(provider.lookupAddress(source.korean().roadAddress(), true)).thenReturn(
                    FacilityTranslationProvider.AddressLookup.failure(FacilityTranslationProvider.AddressIssue.EMPTY));
            var parcelIssue = switch (expected) {
                case "EN_ADDR_AMBIGUOUS" -> FacilityTranslationProvider.AddressIssue.AMBIGUOUS;
                case "EN_ADDR_UNKNOWN" -> FacilityTranslationProvider.AddressIssue.UNKNOWN;
                default -> FacilityTranslationProvider.AddressIssue.EMPTY;
            };
            when(provider.lookupAddress(source.korean().jibunAddress(), false)).thenReturn(
                    FacilityTranslationProvider.AddressLookup.failure(parcelIssue));
            // JA can receive only the English name. CN already has one but cannot fill its address.
            when(provider.translate("en", "ja", List.of("Name"))).thenReturn(List.of("名前"));
            var cn = new Text(1, "zh-cn", "名稱", null, null, HASH, "MACHINE_TRANSLATED",
                    "GOOGLE_NMT_EN_PIVOT", "NO_RESULT", "UNAVAILABLE", false, 1, null, null, true);
            when(queue.current(source, "zh-cn")).thenReturn(Optional.of(cn));
            if (expected.equals("TW_NAME_UNSAFE")) {
                when(provider.translate(eq("ko"), eq("zh-tw"), anyList()))
                        .thenReturn(List.of("<bad>", "測試街 3 12-34", "測試洞 8"));
            } else {
                when(queue.current(source, "zh-tw")).thenReturn(Optional.of(taiwan("公廁", "測試3街 12-34", NMT)));
            }
            if (expected.equals("MANUAL_CONFLICT")) {
                var hk = new Text(1, "zh-hk", "公廁", null, null, HASH, "REVIEWED",
                        "MANUAL", "NO_RESULT", "MANUAL", true, 1, null, LocalDateTime.now(), true);
                when(queue.current(source, "zh-hk")).thenReturn(Optional.of(hk));
            }
            var worker = new FacilityTranslationRefresh(queue, provider, budget);
            assertEquals(FacilityTranslationQueue.Outcome.REVIEW, worker.runOne(true).orElseThrow());
            verify(queue).finish(source.job(), FacilityTranslationQueue.Outcome.REVIEW, expected);
            verify(provider).translate("en", "ja", List.of("Name"));
            verify(provider, never()).translate(eq("en"), eq("zh-cn"), anyList());
        }
    }

    @Test void preservesTheUntouchedFieldAndItsActualProvenance() {
        var old = new Text(1, "zh-hk", "舊洗手間", "舊3街 12-34", "舊洞 8", "previous",
                "MACHINE_TRANSLATED", LLM, "TRANSLATED", LLM, false, 1, null, null, false);
        var tw = taiwan("新公廁", "新3街 12-34", NMT);
        var renamed = hongKong(source(false, true), tw, old).orElseThrow();
        assertEquals("新公眾洗手間", renamed.name());
        assertEquals(LOCAL, renamed.source());
        assertEquals("舊3街 12-34", renamed.roadAddress());
        assertEquals(LLM, renamed.addressSource());
        var moved = hongKong(source(true, false), tw, old).orElseThrow();
        assertEquals("舊洗手間", moved.name());
        assertEquals(LLM, moved.source());
        assertEquals("新3街 12-34", moved.roadAddress());
        assertEquals(LOCAL, moved.addressSource());
    }
}
