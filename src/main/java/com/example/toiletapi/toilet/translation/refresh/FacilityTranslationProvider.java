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
import java.util.regex.Pattern;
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
    private static final Pattern FULL_ROAD = Pattern.compile(
            "[가-힣]{2,}[시도] (?:[가-힣]+[시군구읍면] ){0,3}[가-힣0-9·.]+[로길] [1-9][0-9]{0,4}(?:-[1-9][0-9]{0,4})?");
    private static final String LOCALITY = " ?\\([가-힣]{1,15}[동리읍면가]\\)";
    private static final Pattern BUILDING_NOTE = Pattern.compile(LOCALITY
            + "|(?:, ?| )(?:[가-힣A-Za-z· ㈜]|\\(주\\)){1,80}(?:" + LOCALITY + ")?");
    private static final Pattern LOCATION_DETAIL = Pattern.compile(
            "층|호|지하|지상|옥상|별관|본관|동(?: |\\(|$)|[동서남북]관|건너편|맞은편|인근|옆|앞|뒤|부근");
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
            if (!candidates.isArray() || candidates.isEmpty() || candidates.size() > 10
                    || !Integer.toString(candidates.size()).equals(common.path("totalCount").asText())
                    || (!road && candidates.size() != 1))
                return Optional.empty();
            // Count matching Korean addresses before inspecting their translations. A duplicate
            // remains ambiguous even if only one of the rows has a usable English address.
            JsonNode match = null;
            for (JsonNode candidate : candidates) {
                String koreanAddress = candidate.path("korAddr").textValue();
                if (koreanAddress == null || koreanAddress.isBlank()) return Optional.empty();
                String official = normalize(koreanAddress);
                if (!source.equals(official) && !(road && hasBuildingNote(source, official))) continue;
                if (match != null || (candidates.size() > 1 && !FULL_ROAD.matcher(official).matches()))
                    return Optional.empty();
                match = candidate;
            }
            if (match == null) return Optional.empty();
            String translated = match.path(road ? "roadAddr" : "jibunAddr").textValue();
            if (!FacilityTranslationRefresh.acceptable(source, translated, 500))
                return Optional.empty();
            return Optional.of(translated.strip());
        } catch (Exception failure) {
            throw new IllegalStateException("Address provider unavailable");
        }
    }

    private static boolean hasBuildingNote(String source, String official) {
        if (!source.startsWith(official) || !FULL_ROAD.matcher(official).matches()) return false;
        String note = source.substring(official.length());
        return BUILDING_NOTE.matcher(note).matches() && !LOCATION_DETAIL.matcher(note).find();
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
