package com.example.toiletapi.toilet.translation.refresh;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.HtmlUtils;

@Component
@ConditionalOnProperty(prefix = "facility-translation", name = {"enabled", "external-enabled"}, havingValue = "true")
class FacilityTranslationProvider {
    private static final String GOOGLE = "https://translation.googleapis.com/language/translate/v2";
    private static final String JUSO = "https://business.juso.go.kr/addrlink/addrEngApi.do";
    private static final int RESPONSE_LIMIT = 64 * 1024;
    private final FacilityTranslationSettings settings;
    private final ObjectMapper mapper;
    private final RestClient client;

    @Autowired
    FacilityTranslationProvider(FacilityTranslationSettings settings, ObjectMapper mapper) {
        this(settings, mapper, createClient());
    }

    FacilityTranslationProvider(FacilityTranslationSettings settings, ObjectMapper mapper, RestClient client) {
        this.settings = settings;
        this.mapper = mapper;
        this.client = client;
    }

    private static RestClient createClient() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(Duration.ofSeconds(8));
        return RestClient.builder().requestFactory(factory).build();
    }

    List<String> translate(String from, String to, List<String> values) {
        if (!("ko".equals(from) || "en".equals(from)) || values.isEmpty() || values.size() > 100
                || values.stream().anyMatch(value -> value == null || value.isBlank()))
            throw new IllegalArgumentException("Invalid translation request");
        String target = switch (to) {
            case "en", "ja" -> to;
            case "zh-cn" -> "zh-CN";
            case "zh-tw" -> "zh-TW";
            default -> throw new IllegalArgumentException("Invalid translation target");
        };
        try {
            byte[] body = mapper.writeValueAsBytes(Map.of("source", from, "target", target,
                    "q", values, "format", "text", "model", "nmt"));
            JsonNode rows = send(client.post().uri(GOOGLE).header("X-Goog-Api-Key", settings.googleKey())
                    .contentType(MediaType.APPLICATION_JSON).body(body)).path("data").path("translations");
            if (!rows.isArray() || rows.size() != values.size()) throw new IllegalStateException();
            List<String> translated = new ArrayList<>(rows.size());
            for (JsonNode row : rows) {
                String text = row.path("translatedText").textValue();
                if (text == null) throw new IllegalStateException();
                String decoded = HtmlUtils.htmlUnescape(text).strip();
                if (decoded.isBlank()) throw new IllegalStateException();
                translated.add(decoded);
            }
            return List.copyOf(translated);
        } catch (Exception failure) {
            // HTTP exceptions can carry the entire response, including echoed source text.
            throw new IllegalStateException("Translation provider unavailable");
        }
    }

    Optional<String> englishAddress(String korean, boolean road) {
        if (korean == null || korean.isBlank()) return Optional.empty();
        String source = normalize(korean);
        try {
            // Send both the key and the address in the body, never in the request URL.
            String form = "confmKey=" + URLEncoder.encode(settings.jusoKey(), StandardCharsets.UTF_8)
                    + "&currentPage=1&countPerPage=10&resultType=json&keyword="
                    + URLEncoder.encode(source, StandardCharsets.UTF_8);
            JsonNode results = send(client.post().uri(JUSO).contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form.getBytes(StandardCharsets.UTF_8))).path("results");
            JsonNode common = results.path("common");
            if (!"0".equals(common.path("errorCode").asText())) throw new IllegalStateException();
            JsonNode candidates = results.path("juso");
            if (!"1".equals(common.path("totalCount").asText()) || !candidates.isArray() || candidates.size() != 1)
                return Optional.empty();
            JsonNode candidate = candidates.get(0);
            if (!source.equals(normalize(candidate.path("korAddr").asText("")))) return Optional.empty();
            String translated = candidate.path(road ? "roadAddr" : "jibunAddr").textValue();
            if (!FacilityTranslationRefresh.acceptable(source, translated, 500))
                return Optional.empty();
            return Optional.of(translated.strip());
        } catch (Exception failure) {
            throw new IllegalStateException("Address provider unavailable");
        }
    }

    private JsonNode send(RestClient.RequestHeadersSpec<?> request) {
        return request.exchange((httpRequest, response) -> {
            if (!response.getStatusCode().is2xxSuccessful()) throw new IllegalStateException();
            byte[] body = response.getBody().readNBytes(RESPONSE_LIMIT + 1);
            if (body.length > RESPONSE_LIMIT) throw new IllegalStateException();
            return mapper.readTree(body);
        });
    }

    private static String normalize(String address) {
        return address.strip().replaceAll("\\s+", " ");
    }

}
