package com.example.toiletapi.announcement;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.util.MultiValueMap;

record AnnouncementSearch(int page, int size, String keyword, LocalDate from, LocalDate to, boolean byViews, String locale) {
    private static final Set<String> PARAMETERS = Set.of("page", "size", "q", "from", "to", "sort", "locale");
    private static final Pattern INVALID_TEXT = Pattern.compile("[\\p{Cc}\\p{Cs}]");

    AnnouncementSearch(int page, int size, String keyword, LocalDate from, LocalDate to) {
        this(page, size, keyword, from, to, false, "ko");
    }

    static int recentSize(MultiValueMap<String, String> params) {
        if (!Set.of("size", "locale").containsAll(params.keySet())) {
            throw new IllegalArgumentException("조회 개수와 언어만 지정해 주세요.");
        }
        int size = number(params.getFirst("size"), 20);
        if (size < 1 || size > 20 || (params.containsKey("size") && params.get("size").size() != 1)) {
            throw new IllegalArgumentException("조회 개수는 1~20이어야 합니다.");
        }
        return size;
    }

    static String language(MultiValueMap<String, String> params) {
        if (params.containsKey("locale") && params.get("locale").size() != 1) {
            throw new IllegalArgumentException("공지 언어를 한 번만 지정해 주세요.");
        }
        return AnnouncementTranslation.locale(params.getFirst("locale"));
    }

    boolean firstPage() {
        return !byViews && page == 0 && keyword.isEmpty() && from == null && to == null;
    }

    static AnnouncementSearch parse(MultiValueMap<String, String> params) {
        if (!PARAMETERS.containsAll(params.keySet()) || params.values().stream().anyMatch(values -> values.size() != 1)) {
            throw new IllegalArgumentException("검색 조건을 확인해 주세요.");
        }
        int page = number(params.getFirst("page"), 0);
        int size = number(params.getFirst("size"), 8);
        if (size < 1 || size > 20) throw new IllegalArgumentException("조회 개수는 1~20이어야 합니다.");
        String keyword = trim(params.getFirst("q"));
        if (keyword.length() > 100 || INVALID_TEXT.matcher(keyword).find()) {
            throw new IllegalArgumentException("검색어는 100자 이내로 입력해 주세요.");
        }
        LocalDate from = date(params.getFirst("from"));
        LocalDate to = date(params.getFirst("to"));
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        }
        String sort = params.getFirst("sort");
        if (sort != null && !sort.equals("views")) throw new IllegalArgumentException("정렬 조건을 확인해 주세요.");
        return new AnnouncementSearch(page, size, keyword, from, to, "views".equals(sort), language(params));
    }

    // Match the browser's trim() for Unicode whitespace, including non-breaking spaces.
    private static String trim(String text) {
        if (text == null) return "";
        int start = 0, end = text.length();
        while (start < end && padding(text.charAt(start))) start++;
        while (end > start && padding(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean padding(char ch) {
        return Character.isSpaceChar(ch) || (ch >= '\t' && ch <= '\r') || ch == '\uFEFF';
    }

    private static int number(String value, int fallback) {
        if (value == null) return fallback;
        if (value.matches("[0-9]+")) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException overflow) {
                // Reject out-of-range offsets with the same error as malformed numbers.
            }
        }
        throw new IllegalArgumentException("페이지와 조회 개수는 0 이상의 정수로 입력해 주세요.");
    }

    private static LocalDate date(String value) {
        if (value == null) return null;
        if (value.matches("[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}")) {
            try {
                return LocalDate.parse(value);
            } catch (DateTimeParseException invalid) {
                // Nonexistent calendar dates are invalid too.
            }
        }
        throw new IllegalArgumentException("유효한 날짜를 YYYY-MM-DD 형식으로 입력해 주세요.");
    }
}
