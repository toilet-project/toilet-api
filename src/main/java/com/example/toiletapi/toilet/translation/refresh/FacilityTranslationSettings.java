package com.example.toiletapi.toilet.translation.refresh;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("facility-translation")
record FacilityTranslationSettings(String googleKey, String jusoKey,
                                   int dailyCalls, long totalCalls) {
    boolean configured() {
        return googleKey != null && !googleKey.isBlank() && jusoKey != null && !jusoKey.isBlank()
                && dailyCalls >= 3 && totalCalls >= 3;
    }

    @Override public String toString() {
        return "FacilityTranslationSettings[configured=" + configured() + "]";
    }
}
