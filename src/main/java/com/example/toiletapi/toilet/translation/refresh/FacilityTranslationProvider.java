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
    static final String REGION = "[가-힣]{2,}[시도] (?:[가-힣]+[시군구읍면] ){0,3}";
    private static final String ROAD = REGION + "[가-힣0-9·.]+[로길]";
    static final String NUMBER = "[1-9][0-9]{0,4}(?:-[1-9][0-9]{0,4})?";
    static final Pattern ROAD_PREFIX = Pattern.compile(
            "^(" + ROAD + ") ?(?:(지하) ?)?(" + NUMBER + ")(?=$|[ ,(])");
    private static final Pattern FULL_ROAD = Pattern.compile(ROAD + " (지하)?(" + NUMBER + ")");
    static final Pattern PARCEL = Pattern.compile(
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
    static final Pattern LOCATION_DETAIL = Pattern.compile(
            "층|호|지하|지상|옥상|별관|본관|동(?: |\\(|$)|[동서남북]관|건너편|맞은편|인근|옆|앞|뒤|부근|입구|출구|정문|후문");
    // A legal locality (용호동, 봉래동2가) is not a unit number. Recognize
    // a named underground arcade only on an explicitly underground road.
    // Neither rule removes words or numbers from the official match.
    private static final String DISTRICT_NOTE = " ?\\([가-힣]{1,15}(?:동|리|읍|면|[동로][1-9][0-9]?가)\\)";
    private static final Pattern DISTRICT_ONLY = Pattern.compile(DISTRICT_NOTE);
    private static final Pattern UNDERGROUND_ARCADE = Pattern.compile(
            ", ?([가-힣]{1,15})지하상가" + DISTRICT_NOTE);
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

    // Do not keep response text, addresses, request headers or nested provider exceptions.
    static final class InvalidOutput extends IllegalStateException {
        final int index;
        final FacilityTranslationRefresh.Issue issue;

        InvalidOutput(int index, FacilityTranslationRefresh.Issue issue) {
            super("Translation output rejected");
            this.index = index;
            this.issue = issue;
        }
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
            if (!rows.isArray() || rows.size() != values.size())
                throw new InvalidOutput(-1, FacilityTranslationRefresh.Issue.FIELD_COUNT);
            List<String> translated = new ArrayList<>(rows.size());
            for (JsonNode row : rows) {
                String text = row.path("translatedText").textValue();
                if (text == null) throw new InvalidOutput(translated.size(), FacilityTranslationRefresh.Issue.UNKNOWN);
                String decoded = HtmlUtils.htmlUnescape(text).strip();
                if (decoded.isBlank()) throw new InvalidOutput(translated.size(), FacilityTranslationRefresh.Issue.EMPTY);
                translated.add(decoded);
            }
            return List.copyOf(translated);
        } catch (InvalidOutput invalid) {
            throw invalid;
        } catch (Exception failure) {
            // HTTP exceptions can carry the entire response, including echoed source text.
            throw new IllegalStateException("Translation provider unavailable");
        }
    }

    enum AddressIssue { EMPTY, AMBIGUOUS, MISMATCH, NUMBER, DETAIL, UNKNOWN }

    record AddressLookup(String value, AddressIssue issue) {
        static AddressLookup failure(AddressIssue issue) { return new AddressLookup(null, issue); }
        static AddressLookup found(String address) { return new AddressLookup(address, null); }
    }

    Optional<String> englishAddress(String korean, boolean road) {
        return Optional.ofNullable(lookupAddress(korean, road).value());
    }

    AddressLookup lookupAddress(String korean, boolean road) {
        return lookupAddress(korean, road, null);
    }

    AddressLookup lookupAddress(FacilityAddressPlan plan) {
        if (plan.blocked() || !plan.requiresConfirmation()) return AddressLookup.failure(AddressIssue.DETAIL);
        return lookupAddress(plan.road(), true, plan);
    }

    private AddressLookup lookupAddress(String korean, boolean road, FacilityAddressPlan plan) {
        if (korean == null || korean.isBlank()) return AddressLookup.failure(AddressIssue.UNKNOWN);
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
            if (road && hasLocationDetail(source)) return AddressLookup.failure(AddressIssue.DETAIL);
            if (!candidates.isArray()) return AddressLookup.failure(AddressIssue.UNKNOWN);
            if (candidates.isEmpty() && "0".equals(common.path("totalCount").asText()))
                return AddressLookup.failure(AddressIssue.EMPTY);
            if (candidates.size() > 10
                    || !Integer.toString(candidates.size()).equals(common.path("totalCount").asText())
                    || (!road && candidates.size() != 1))
                return AddressLookup.failure(AddressIssue.AMBIGUOUS);
            // Count matching Korean addresses before inspecting their translations. A duplicate
            // remains ambiguous even if only one of the rows has a usable English address.
            JsonNode match = null;
            AddressIssue failure = AddressIssue.MISMATCH;
            for (JsonNode candidate : candidates) {
                String koreanAddress = candidate.path("korAddr").textValue();
                if (koreanAddress == null || koreanAddress.isBlank())
                    return AddressLookup.failure(AddressIssue.UNKNOWN);
                String official = searchAddress(koreanAddress, road);
                if (plan != null) {
                    if (!plan.matchesOfficial(candidate)) return AddressLookup.failure(AddressIssue.MISMATCH);
                } else if (road) {
                    if (!source.equals(official) && !hasBuildingNote(source, official)) {
                        var expected = ROAD_PREFIX.matcher(source);
                        var actual = ROAD_PREFIX.matcher(official);
                        if (expected.find() && actual.find() && expected.group(1).equals(actual.group(1))
                                && !expected.group().equals(actual.group())) failure = AddressIssue.NUMBER;
                        continue;
                    }
                } else {
                    AddressIssue reason = parcelIssue(source, official, candidate);
                    if (reason != null) return AddressLookup.failure(reason);
                }
                if (match != null || (candidates.size() > 1 && !FULL_ROAD.matcher(official).matches()))
                    return AddressLookup.failure(AddressIssue.AMBIGUOUS);
                match = candidate;
            }
            if (match == null) return AddressLookup.failure(failure);
            String translated = match.path(road ? "roadAddr" : "jibunAddr").textValue();
            var invalid = FacilityTranslationRefresh.issue(korean, translated, 500);
            if (invalid != null) return AddressLookup.failure(invalid == FacilityTranslationRefresh.Issue.NUMBERS
                    ? AddressIssue.NUMBER : AddressIssue.UNKNOWN);
            if (road && !matchesBuildingNumber(match, translated.strip()))
                return AddressLookup.failure(AddressIssue.NUMBER);
            return AddressLookup.found(translated.strip());
        } catch (Exception failure) {
            throw new IllegalStateException("Address provider unavailable");
        }
    }

    // Correct spacing only inside a parsed address. Keep suffixes in the query and preserve
    // every number so a unit or another parcel cannot disappear during candidate selection.
    static String searchAddress(String address, boolean road) {
        String text = normalize(address);
        if (road) return ROAD_PREFIX.matcher(text).replaceFirst("$1 $2$3");
        var parcel = PARCEL.matcher(text);
        return parcel.matches() ? parcel.replaceFirst("$1$2 $3$4") : text;
    }

    // Selection only. A matching parcel does not authorize dropping a more specific road location.
    static boolean supportsRecovery(String road, String jibun) {
        if (jibun != null && PARCEL.matcher(normalize(jibun)).matches()) return true;
        if (road == null) return false;
        String source = normalize(road);
        var prefix = ROAD_PREFIX.matcher(source);
        if (!prefix.find() || hasLocationDetail(source)) return false;
        return prefix.group(2) != null || !source.equals(searchAddress(source, true))
                || COMBINED_NOTE.matcher(source.substring(prefix.end())).matches();
    }

    static boolean hasLocationDetail(String road) {
        if (road == null || road.isBlank()) return false;
        String source = searchAddress(road, true);
        var prefix = ROAD_PREFIX.matcher(source);
        if (!prefix.find()) return LOCATION_DETAIL.matcher(source).find();
        String note = source.substring(prefix.end());
        if (DISTRICT_ONLY.matcher(note).matches()) return false;
        var arcade = UNDERGROUND_ARCADE.matcher(note);
        if (prefix.group(2) != null && arcade.matches()
                && !LOCATION_DETAIL.matcher(arcade.group(1)).find()) return false;
        return prefix.end() != source.length() && !hasBuildingNote(source, prefix.group());
    }

    static boolean sameParcel(String road, String jibun) {
        if (road == null || jibun == null || !PARCEL.matcher(normalize(jibun)).matches()) return false;
        return searchAddress(road, false).equals(searchAddress(jibun, false));
    }

    static boolean undergroundRoad(String road) {
        if (road == null) return false;
        var prefix = ROAD_PREFIX.matcher(normalize(road));
        return prefix.find() && prefix.group(2) != null;
    }

    private static boolean matchesBuildingNumber(JsonNode match, String translated) {
        var address = ROAD_PREFIX.matcher(searchAddress(match.path("korAddr").asText(), true));
        if (!address.find()) return true;
        boolean basement = address.group(2) != null;
        if (match.has("udrtYn") && !match.path("udrtYn").asText().equals(basement ? "1" : "0")) return false;
        if (basement && !match.has("udrtYn")) return false;
        if ((match.has("buldMnnm") || match.has("buldSlno"))
                && !matchesNumber(match, "buld", address.group(3))) return false;
        return translated.matches((basement ? "B ?" : "") + address.group(3) + "[ ,].+");
    }

    static boolean matchesNumber(JsonNode candidate, String prefix, String number) {
        String[] parts = number.split("-");
        return candidate.path(prefix + "Mnnm").asText().equals(parts[0])
                && candidate.path(prefix + "Slno").asText().equals(parts.length == 2 ? parts[1] : "0");
    }

    private static AddressIssue parcelIssue(String source, String official, JsonNode candidate) {
        var parcel = PARCEL.matcher(source);
        if (!parcel.matches()) return source.equals(official) && source.matches("[가-힣0-9]+[동리가] " + NUMBER)
                ? null : AddressIssue.MISMATCH;
        // korAddr normally describes a road. A street and lot number alone never identify
        // the legal neighbourhood. Require the full Korean locality, including the ri.
        if (!source.equals(official)) {
            var location = KOREAN_ROAD_LOCALITY.matcher(official);
            if (!location.matches() || !location.group(1).equals(parcel.group(1))
                    || !location.group(2).equals(parcel.group(2))) return AddressIssue.MISMATCH;
        }
        boolean mountain = parcel.group(3) != null;
        var english = PARCEL_START.matcher(candidate.path("jibunAddr").asText().strip());
        String locality = candidate.path(parcel.group(2).endsWith("리") ? "liNm" : "emdNm").asText();
        if (!candidate.path("mtYn").asText().equals(mountain ? "1" : "0")
                || !matchesNumber(candidate, "lnbr", parcel.group(4))
                || !english.find() || (english.group(1) != null) != mountain
                || !english.group(2).equals(parcel.group(4))) return AddressIssue.NUMBER;
        return !locality.isBlank() && english.group(3).equals(locality) ? null : AddressIssue.MISMATCH;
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
