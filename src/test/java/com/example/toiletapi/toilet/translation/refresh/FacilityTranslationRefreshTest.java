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
