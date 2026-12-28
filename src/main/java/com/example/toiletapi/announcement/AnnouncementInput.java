package com.example.toiletapi.announcement;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** Only plain text and explicit boolean/whole-number JSON values may change a public notice. */
public record AnnouncementInput(String title, String content, boolean visible, Long version) {
    private static final int MAX_BYTES = 32 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern INVALID_TITLE = Pattern.compile("[\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}]");
    private static final Pattern INVALID_CONTENT = Pattern.compile("[\\p{Cc}\\p{Cs}&&[^\\n\\t]]");

    public AnnouncementInput {
        title = title.strip();
        content = content.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (title.isBlank() || title.length() > 100 || INVALID_TITLE.matcher(title).find()) {
            throw new IllegalArgumentException("제목은 한 줄로 1~100자까지 입력해 주세요.");
        }
        if (content.isBlank() || content.length() > 5000 || INVALID_CONTENT.matcher(content).find()) {
            throw new IllegalArgumentException("내용은 1~5,000자까지 입력해 주세요.");
        }
    }

    static AnnouncementInput read(InputStream stream, boolean editing) throws IOException {
        byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        try {
            var node = JSON.readTree(bytes);
            var version = node.path("version");
            if (!node.isObject() || node.size() != (editing ? 4 : 3) || !node.path("title").isTextual()
                    || !node.path("content").isTextual() || !node.path("visible").isBoolean()
                    || (editing && (!version.isIntegralNumber() || !version.canConvertToLong() || version.longValue() < 0))) {
                throw invalid();
            }
            return new AnnouncementInput(node.get("title").textValue(), node.get("content").textValue(),
                    node.get("visible").booleanValue(), editing ? version.longValue() : null);
        } catch (IOException malformed) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("공지사항 입력 형식을 확인해 주세요.");
    }
}
