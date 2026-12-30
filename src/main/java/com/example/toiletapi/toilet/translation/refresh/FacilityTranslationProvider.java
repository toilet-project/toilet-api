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
    private static final String REGION = "[가-힣]{2,}[시도] (?:[가-힣]+[시군구읍면] ){0,3}";
    private static final String ROAD = REGION + "[가-힣0-9·.]+[로길]";
    private static final String NUMBER = "[1-9][0-9]{0,4}(?:-[1-9][0-9]{0,4})?";
    private static final Pattern ROAD_PREFIX = Pattern.compile(
            "^(" + ROAD + ") ?(?:(지하) ?)?(" + NUMBER + ")(?=$|[ ,(])");
    private static final Pattern FULL_ROAD = Pattern.compile(ROAD + " (지하)?(" + NUMBER + ")");
    private static final Pattern PARCEL = Pattern.compile(
            "(" + REGION + ")([가-힣0-9]+[동리가]) ?(산)? ?(" + NUMBER + ")(?:번지)?");
    private static final Pattern KOREAN_ROAD_LOCALITY = Pattern.compile(
            "(" + REGION + ")[가-힣0-9·.]+[로길] (?:지하 ?)?" + NUMBER + " ?\\(([가-힣0-9]+[동리가])\\)");
    private static final Pattern PARCEL_START = Pattern.compile("^(?i:(San)[ -]?)?(" + NUMBER + "),? +([^,]+)");
    private static final String LOCALITY = " ?\\([가-힣]{1,15}[동리읍면가]\\)";
    private static final String BUILDING = "(?:[가-힣A-Za-z· ㈜]|\\(주\\)){1,80}";
    private static final Pattern BUILDING_NOTE = Pattern.compile(LOCALITY
            + "|(?:, ?| )" + BUILDING + "(?:" + LOCALITY + ")?");
    private static final Pattern COMBINED_NOTE = Pattern.compile(
            " ?\\([가-힣]{1,15}[동리읍면가], ?(" + BUILDING + ")\\)");
    private static final Pattern LOCATION_DETAIL = Pattern.compile(
            "층|호|지하|지상|옥상|별관|본관|동(?: |\\(|$)|[동서남북]관|건너편|맞은편|인근|옆|앞|뒤|부근|입구|출구|정문|후문");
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
        String source = searchAddress(korean, road);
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
                String official = searchAddress(koreanAddress, road);
                boolean matches = road ? source.equals(official) || hasBuildingNote(source, official)
                        : matchesParcel(source, official, candidate);
                if (!matches) continue;
                if (match != null || (candidates.size() > 1 && !FULL_ROAD.matcher(official).matches()))
                    return Optional.empty();
                match = candidate;
            }
            if (match == null) return Optional.empty();
            String translated = match.path(road ? "roadAddr" : "jibunAddr").textValue();
            if (!FacilityTranslationRefresh.acceptable(korean, translated, 500))
                return Optional.empty();
            if (road && !matchesBuildingNumber(match, translated.strip())) return Optional.empty();
            return Optional.of(translated.strip());
        } catch (Exception failure) {
            throw new IllegalStateException("Address provider unavailable");
        }
    }

    // Correct spacing only inside a parsed address. Keep suffixes in the query and preserve
    // every number so a unit or another parcel cannot disappear during candidate selection.
    private static String searchAddress(String address, boolean road) {
        String text = normalize(address);
        if (road) return ROAD_PREFIX.matcher(text).replaceFirst("$1 $2$3");
        var parcel = PARCEL.matcher(text);
        return parcel.matches() ? parcel.replaceFirst("$1$2 $3$4") : text;
    }

    private static boolean matchesBuildingNumber(JsonNode match, String translated) {
        var address = FULL_ROAD.matcher(searchAddress(match.path("korAddr").asText(), true));
        if (!address.matches()) return true;
        boolean basement = address.group(1) != null;
        if (match.has("udrtYn") && !match.path("udrtYn").asText().equals(basement ? "1" : "0")) return false;
        if (basement && !match.has("udrtYn")) return false;
        if ((match.has("buldMnnm") || match.has("buldSlno"))
                && !matchesNumber(match, "buld", address.group(2))) return false;
        return translated.matches((basement ? "B ?" : "") + address.group(2) + "[ ,].+");
    }

    private static boolean matchesNumber(JsonNode candidate, String prefix, String number) {
        String[] parts = number.split("-");
        return candidate.path(prefix + "Mnnm").asText().equals(parts[0])
                && candidate.path(prefix + "Slno").asText().equals(parts.length == 2 ? parts[1] : "0");
    }

    private static boolean matchesParcel(String source, String official, JsonNode candidate) {
        var parcel = PARCEL.matcher(source);
        if (!parcel.matches()) return source.equals(official) && source.matches("[가-힣0-9]+[동리가] " + NUMBER);
        // korAddr normally describes a road. A street and lot number alone never identify
        // the legal neighbourhood. Require the full Korean locality, including the ri.
        if (!source.equals(official)) {
            var location = KOREAN_ROAD_LOCALITY.matcher(official);
            if (!location.matches() || !location.group(1).equals(parcel.group(1))
                    || !location.group(2).equals(parcel.group(2))) return false;
        }
        boolean mountain = parcel.group(3) != null;
        var english = PARCEL_START.matcher(candidate.path("jibunAddr").asText().strip());
        String locality = candidate.path(parcel.group(2).endsWith("리") ? "liNm" : "emdNm").asText();
        return candidate.path("mtYn").asText().equals(mountain ? "1" : "0")
                && matchesNumber(candidate, "lnbr", parcel.group(4))
                && english.find() && (english.group(1) != null) == mountain
                && english.group(2).equals(parcel.group(4))
                && !locality.isBlank() && english.group(3).equals(locality);
    }

    private static boolean hasBuildingNote(String source, String official) {
        if (!source.startsWith(official) || !FULL_ROAD.matcher(official).matches()) return false;
        String note = source.substring(official.length());
        var combined = COMBINED_NOTE.matcher(note);
        if (combined.matches()) return !combined.group(1).isBlank()
                && !LOCATION_DETAIL.matcher(note).find() && !LOCATION_DETAIL.matcher(combined.group(1)).find();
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
