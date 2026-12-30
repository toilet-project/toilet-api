package com.example.toiletapi.quality.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertThrowsExactly;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class DisplayGroupTranslatorTest {
    private final TranslationCharacterBudget budget = mock(TranslationCharacterBudget.class);
    private final RestClient.Builder builder = RestClient.builder()
            .baseUrl("https://translation.googleapis.com")
            .defaultHeader("X-Goog-Api-Key", "test-key");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final DisplayGroupTranslator translator =
            new DisplayGroupTranslator(builder.build(), new ObjectMapper(), true, budget);

    @Test
    void translatesKoreanGroupNamesInOneProviderRequest() {
        var names = List.of("XXX문화원", "노은역 광장");
        when(budget.reserve(names)).thenReturn(true);
        server.expect(requestTo("https://translation.googleapis.com/language/translate/v2"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Goog-Api-Key", "test-key"))
                .andExpect(request -> verify(budget).reserve(names))
                .andRespond(withSuccess("""
                        {"data":{"translations":[
                          {"translatedText":"XXX Cultural Center"},
                          {"translatedText":"Noeun Station &amp; Plaza"}
                        ]}}
                        """, MediaType.APPLICATION_JSON));

        assertEquals(List.of("XXX Cultural Center", "Noeun Station & Plaza"), translator.translate(names));
        server.verify();
    }

    @Test
    void disabledAndInvalidRequestsDoNotReserveOrSend() {
        var disabled = new DisplayGroupTranslator(builder.build(), new ObjectMapper(), false, budget);
        assertThrowsExactly(DisplayGroupTranslationException.class, () -> disabled.translate("XXX문화원"));
        assertThrowsExactly(DisplayGroupTranslationException.class, () -> translator.translate(List.of("XXX문화원", " ")));
        verifyNoInteractions(budget);
        server.verify();
    }

    @Test
    void rejectedReservationPreventsGroupTranslation() {
        var names = List.of("XXX문화원", "노은역 광장");
        when(budget.reserve(names)).thenReturn(false);
        assertThrows(DisplayGroupTranslator.BudgetDeferred.class, () -> translator.translate(names));
        verify(budget).reserve(names);
        server.verify();
    }

    @Test
    void unavailableBudgetFailsClosedBeforeSendingSingleName() {
        var names = List.of("XXX문화원");
        when(budget.reserve(names)).thenThrow(new IllegalStateException("unavailable"));
        assertThrowsExactly(DisplayGroupTranslationException.class, () -> translator.translate("XXX문화원"));
        verify(budget).reserve(names);
        server.verify();
    }

    @Test
    void providerFailureIsNotADeferredReservation() {
        when(budget.reserve(List.of("XXX문화원"))).thenReturn(true);
        server.expect(requestTo("https://translation.googleapis.com/language/translate/v2"))
                .andRespond(withServerError());
        assertThrowsExactly(DisplayGroupTranslationException.class, () -> translator.translate("XXX문화원"));
        server.verify();
    }
}
