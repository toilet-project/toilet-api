package com.example.toiletapi.announcement;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Omitted image keeps the existing attachment. Explicit null removes it. */
public record AnnouncementInput(String title, String content, boolean visible, Long version,
                                boolean imageSpecified, AnnouncementImage.Upload image,
                                Map<String, AnnouncementTranslation> translations) {
    private static final int MAX_TEXT_BYTES = 32 * 1024;
    private static final int MAX_BYTES = MAX_TEXT_BYTES * (1 + AnnouncementTranslation.LANGUAGES.size())
            + AnnouncementImage.MAX_SRC_LENGTH;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern INVALID_TITLE = Pattern.compile("[\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern INVALID_CONTENT = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\n\\t]]");

    public AnnouncementInput(String title, String content, boolean visible, Long version) {
        this(title, content, visible, version, false, null, null);
    }

    public AnnouncementInput {
        title = title(title);
        content = content(content);
        if (translations != null) {
            translations = Map.copyOf(translations);
            if (!AnnouncementTranslation.LANGUAGES.containsAll(translations.keySet())) throw invalid();
        }
    }

    static String title(String value) {
        return singleLine(value, "제목");
    }

    static String singleLine(String value, String field) {
        String line = value.strip();
        if (line.isBlank() || line.length() > 100 || INVALID_TITLE.matcher(line).find()) {
            throw new IllegalArgumentException(field + " 항목은 한 줄로 1~100자까지 입력해 주세요.");
        }
        return line;
    }

    static String content(String value) {
        String content = value.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (content.isBlank() || content.length() > 5000 || INVALID_CONTENT.matcher(content).find()) {
            throw new IllegalArgumentException("내용은 1~5,000자까지 입력해 주세요.");
        }
        return content;
    }

    static AnnouncementInput read(InputStream stream, boolean editing) throws IOException {
        byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        try {
            var node = JSON.readTree(bytes);
            var version = node.path("version");
            var image = node.path("image");
            boolean specified = !image.isMissingNode();
            var translations = AnnouncementTranslation.read(node.path("translations"));
            int maxText = MAX_TEXT_BYTES * (1 + (translations == null ? 0 : translations.size()));
            if (bytes.length - image.path("src").asText("").length() > maxText) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            }
            int fields = (editing ? 4 : 3) + (specified ? 1 : 0) + (translations == null ? 0 : 1);
            if (!node.isObject() || node.size() != fields || !node.path("title").isTextual()
                    || !node.path("content").isTextual() || !node.path("visible").isBoolean()
                    || (editing && (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0))) {
                throw invalid();
            }
            return new AnnouncementInput(node.get("title").textValue(), node.get("content").textValue(),
                    node.get("visible").booleanValue(), editing ? version.longValue() : null,
                    specified, specified && !image.isNull() ? AnnouncementImage.read(image) : null, translations);
        } catch (IOException malformed) {
            if (bytes.length > MAX_TEXT_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("공지사항 입력 형식을 확인해 주세요.");
    }
}
