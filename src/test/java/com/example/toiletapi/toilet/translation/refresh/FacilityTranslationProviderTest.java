package com.example.toiletapi.toilet.translation.refresh;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

class FacilityTranslationProviderTest {
    private static final String GOOGLE = "https://translation.googleapis.com/language/translate/v2";
    private static final String JUSO = "https://business.juso.go.kr/addrlink/addrEngApi.do";
    private static final String SOURCE = "가상시 예시3길 12-4";
    private static final String ROAD = """
            {"korAddr":"가상시   예시3길 12-4","roadAddr":"12-4, Yesi 3-gil, Gasang-si","jibunAddr":"Other"}
            """;
    private MockRestServiceServer server;
    private FacilityTranslationProvider provider;

    @BeforeEach
    void setUp() {
        var settings = new FacilityTranslationSettings("google-test-key", "juso+key&test=", 10, 20);
        var builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new FacilityTranslationProvider(settings, new ObjectMapper(), builder.build());
    }

    @AfterEach
    void verifyCalls() {
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"ko,en,en", "en,ja,ja", "en,zh-cn,zh-CN", "ko,zh-tw,zh-TW"})
    void selectsGoogleModelAndPreservesBatchOrder(String source, String locale, String target) {
        String model = "nmt";
        server.expect(requestTo(GOOGLE)).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Goog-Api-Key", "google-test-key"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(content().json("""
                    {"source":"%s","target":"%s","q":["A","B"],"format":"text","model":"%s"}
                    """.formatted(source, target, model)))
                .andRespond(withSuccess("""
                    {"data":{"translations":[{"translatedText":" A &amp; B "},{"translatedText":"B&#39;s"}]}}
                    """, MediaType.APPLICATION_JSON));
        assertEquals(List.of("A & B", "B's"), provider.translate(source, locale, List.of("A", "B")));
    }

    @Test void noPaidModelForHongKong() {
        assertThrows(IllegalArgumentException.class, () -> provider.translate("ko", "zh-hk", List.of("가상")));
    }

    @Test
    void sendsEncodedFormOnlyAndMatchesOfficialNumberRegardlessOfStreetOrder() {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("confmKey", "juso+key&test=");
        form.add("currentPage", "1");
        form.add("countPerPage", "10");
        form.add("keyword", SOURCE);
        form.add("resultType", "json");
        server.expect(requestTo(JUSO)).andExpect(method(HttpMethod.POST))
                .andExpect(headerDoesNotExist("X-Goog-Api-Key"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formData(form))
                .andRespond(withSuccess(jusoResponse(1, ROAD), MediaType.APPLICATION_JSON));
        assertEquals(Optional.of("12-4, Yesi 3-gil, Gasang-si"), provider.englishAddress(SOURCE, true));
    }

    @Test
    void readsOnlyTheRequestedOfficialAddressKind() {
        server.expect(requestTo(JUSO)).andRespond(withSuccess(jusoResponse(1, """
                {"korAddr":"가상동 123","roadAddr":"Road 99","jibunAddr":"123, Gasang-dong"}
                """), MediaType.APPLICATION_JSON));
        assertEquals(Optional.of("123, Gasang-dong"), provider.englishAddress("가상동 123", false));
    }

    @Test
    void rejectsMissingAmbiguousAndMismatchedAddresses() {
        List<String> responses = List.of(jusoResponse(0, ""), jusoResponse(2, ROAD + "," + ROAD),
                jusoResponse(2, ROAD), jusoResponse(1, ROAD + "," + ROAD),
                jusoResponse(1, ROAD.replace("가상시", "다른시")),
                jusoResponse(1, ROAD.replace("12-4,", "12-5,")),
                jusoResponse(1, ROAD.replace("12-4,", "12 4,")),
                jusoResponse(1, ROAD.replace("roadAddr", "other")));
        for (String json : responses)
            server.expect(requestTo(JUSO)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        for (String ignored : responses) assertTrue(provider.englishAddress(SOURCE, true).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"not-json", "{\"data\":{\"translations\":[]}}",
            "{\"data\":{\"translations\":[{\"translatedText\":\" \"}]}}",
            "{\"data\":{\"translations\":[{\"translatedText\":23}]}}"})
    void rejectsUnusableGoogleResults(String json) {
        server.expect(requestTo(GOOGLE)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        assertThrows(IllegalStateException.class, () -> provider.translate("ko", "en", List.of("가상")));
    }

    @Test
    void neverExposesProviderErrorsAddressesOrKeysAndDoesNotRetry() {
        String sensitive = SOURCE + " juso+key&test= google-test-key " + JUSO;
        server.expect(requestTo(GOOGLE)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).body(sensitive));
        server.expect(requestTo(JUSO)).andRespond(withException(new SocketTimeoutException(sensitive)));
        server.expect(requestTo(JUSO)).andRespond(withSuccess("""
            {"results":{"common":{"errorCode":"E0001","errorMessage":"%s"}}}
            """.formatted(sensitive), MediaType.APPLICATION_JSON));
        var error = assertThrows(IllegalStateException.class, () -> provider.translate("ko", "en", List.of(SOURCE)));
        assertEquals("Translation provider unavailable", error.getMessage());
        assertNull(error.getCause());
        for (int i = 0; i < 2; i++) {
            var failure = assertThrows(IllegalStateException.class, () -> provider.englishAddress(SOURCE, true));
            assertEquals("Address provider unavailable", failure.getMessage());
            assertNull(failure.getCause());
        }
    }

    private static String jusoResponse(int total, String rows) {
        return """
                {"results":{"common":{"errorCode":"0","totalCount":"%d"},"juso":[%s]}}
                """.formatted(total, rows);
    }
}
