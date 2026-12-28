package com.example.toiletapi.announcement;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record AnnouncementTranslation(String title, String content, String imageAlt) {
    static final Set<String> LANGUAGES = Set.of("en", "ja", "zh-CN", "zh-TW", "zh-HK");

    public AnnouncementTranslation {
        title = AnnouncementInput.title(title);
        content = AnnouncementInput.content(content);
        if (imageAlt != null) imageAlt = AnnouncementInput.singleLine(imageAlt, "이미지 설명");
    }

    static String locale(String value) {
        if (value == null || value.equals("ko")) return "ko";
        if (!LANGUAGES.contains(value)) throw new IllegalArgumentException("지원하지 않는 공지 언어입니다.");
        return value;
    }

    // Missing preserves prior translations. A supplied object replaces the full set, including {}.
    static Map<String, AnnouncementTranslation> read(JsonNode node) {
        if (node.isMissingNode()) return null;
        if (!node.isObject() || node.size() > LANGUAGES.size()) throw invalid();
        var result = new HashMap<String, AnnouncementTranslation>();
        for (var entry : node.properties()) {
            String language = entry.getKey();
            var text = entry.getValue();
            var alt = text.path("imageAlt");
            if (!LANGUAGES.contains(language) || !text.isObject() || text.size() != (alt.isMissingNode() ? 2 : 3)
                    || !text.path("title").isTextual() || !text.path("content").isTextual()
                    || (!alt.isMissingNode() && !alt.isTextual())) throw invalid();
            result.put(language, new AnnouncementTranslation(text.get("title").textValue(),
                    text.get("content").textValue(), alt.textValue()));
        }
        return Map.copyOf(result);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("언어별 공지 제목과 내용을 모두 입력해 주세요.");
    }
}
