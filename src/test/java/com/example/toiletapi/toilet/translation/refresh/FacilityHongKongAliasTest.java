package com.example.toiletapi.toilet.translation.refresh;

import static com.example.toiletapi.toilet.translation.refresh.FacilityHongKongAlias.accepts;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class FacilityHongKongAliasTest {
    private static final String HASH = "a".repeat(64);
    private static final String DIRECT = "GOOGLE_NMT_KO";
    private static final String PIVOT = "GOOGLE_NMT_EN_PIVOT";
    private static final String ROAD = "測試路 12-34";
    private static final String LOT = "測試里 7";

    private static Text korean(String name) {
        return new Text(1, "ko", name, "예시로 12-34", "예시리 7", HASH, "SOURCE", "SOURCE",
                "SOURCE", "SOURCE", false, 1, null, null, true);
    }

    private static Text taiwan(String name, String road, String lot) {
        return new Text(1, "zh-tw", name, road, lot, HASH, "MACHINE_TRANSLATED",
                DIRECT, "TRANSLATED", DIRECT, false, 1, null, null, true);
    }

    private static Text english(String name) {
        return new Text(1, "en", name, "12-34, Yesi-ro", null, HASH, "MACHINE_TRANSLATED",
                DIRECT, "TRANSLATED", "MOIS_JUSO_ORIGINAL", false, 1, null, null, true);
    }

    private static Text simplified(String name) {
        return new Text(1, "zh-cn", name, ROAD, null, HASH, "MACHINE_TRANSLATED",
                PIVOT, "TRANSLATED", PIVOT, false, 1, null, null, true);
    }

    @Test void onlyTheAgreedBrandCanUseTheExactLatinSpelling() {
        assertTrue(agrees("gs칼텍스", "GS Caltex"));
        assertFalse(agrees("gs칼텍스", "GS"));
    }

    private static boolean agrees(String original, String name) {
        return accepts(korean(original), taiwan(name, ROAD, LOT), english(name), simplified(name));
    }

    @Test void acceptsTheSameRomanizedNameWithAnExactFacilityIdentifier() {
        assertTrue(agrees("예시1", "Yesi1"));
        assertTrue(agrees("예시타운A", "Yesi Town A"));
        assertTrue(agrees("예시타운B", "Yesi Town B"));
        assertFalse(agrees("예시타운A", "Yesi Town B"));
        assertFalse(agrees("예시1", "Yesi01"));
        assertFalse(agrees("예시", "Yesi"));
        assertFalse(agrees("예시화장실1", "Yesi Toilet 1"));
        assertFalse(agrees("예시1", "Yesi<script>1"));
    }

    @Test void siblingsMustBeCurrentMachineRowsFromTheSameSourceAndAgreeExactly() {
        var ko = korean("예시1");
        var tw = taiwan("Yesi1", ROAD, LOT);
        var en = english("Yesi1");
        var cn = simplified("Yesi1");
        assertFalse(accepts(ko, tw, null, cn));
        assertFalse(accepts(ko, tw, en, null));
        assertFalse(accepts(ko, tw, english("Yesi 1"), cn));
        assertFalse(accepts(ko, tw, en, simplified("YESI1")));
        for (String problem : List.of("manual", "reviewed", "stale", "hash", "facility", "method")) {
            var witness = new Text(problem.equals("facility") ? 2 : 1, "zh-cn", "Yesi1", ROAD, null,
                    problem.equals("hash") ? "b".repeat(64) : HASH, "MACHINE_TRANSLATED",
                    problem.equals("method") ? DIRECT : PIVOT, "TRANSLATED", PIVOT, problem.equals("manual"),
                    1, null, problem.equals("reviewed") ? LocalDateTime.now() : null, !problem.equals("stale"));
            assertFalse(accepts(ko, tw, en, witness), problem);
        }
    }

    @Test void exceptionNeverWaivesTheChineseAddressRequirements() {
        var ko = korean("예시1");
        var en = english("Yesi1");
        var cn = simplified("Yesi1");
        for (String road : List.of("Yesi-ro 12-34", "測試路 34-12", "測試路 12 34", "測試路 <12-34>"))
            assertFalse(accepts(ko, taiwan("Yesi1", road, LOT), en, cn), road);
        assertFalse(accepts(ko, taiwan("Yesi1", ROAD, null), en, cn));
        assertFalse(accepts(ko, taiwan("Yesi1", ROAD, "測試里 8"), en, cn));
    }
}
