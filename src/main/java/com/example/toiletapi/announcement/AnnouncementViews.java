package com.example.toiletapi.announcement;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The browser sends a fresh random identifier per announcement per tab, never an account identifier. */
final class AnnouncementViews {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern BOT = Pattern.compile("bot|spider|crawler|headless|preview|slurp|yeti|curl|wget",
            Pattern.CASE_INSENSITIVE);
    private static final int MAX_BODY = 1024;
    private static final int MAX_PER_MINUTE = 1000;
    private static final int MAX_RECEIPTS = 10_000;
    private static final long WINDOW_MS = Duration.ofMinutes(30).toMillis();
    private final LinkedHashMap<UUID, Long> accepted = new LinkedHashMap<>();
    private long minute;
    private int attempts;

    void record(HttpServletRequest request, long id, AnnouncementService service) throws IOException {
        String origin = request.getHeader("Origin");
        if (!"https://geupddong.com".equals(origin) && !"https://www.geupddong.com".equals(origin)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        String agent = request.getHeader("User-Agent");
        if (agent == null || agent.isBlank() || BOT.matcher(agent).find()) return;
        if (id < 1 || request.getQueryString() != null) throw invalid();
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        UUID receipt = parse(body);
        if (!claim(receipt, System.currentTimeMillis())) return;
        try {
            service.recordView(id);
        } catch (RuntimeException failure) {
            synchronized (this) {
                accepted.remove(receipt);
            }
            throw failure;
        }
    }

    private static UUID parse(byte[] body) {
        try {
            var node = JSON.readTree(body);
            if (!node.isObject() || node.size() != 1 || !node.path("sessionId").isTextual()) throw invalid();
            String input = node.get("sessionId").textValue();
            UUID value = UUID.fromString(input);
            if (value.version() != 4 || value.variant() != 2 || !value.toString().equalsIgnoreCase(input)) throw invalid();
            return value;
        } catch (IOException | IllegalArgumentException malformed) {
            throw invalid();
        }
    }

    // Short-lived, process-local replay suppression. Neither IPs nor user agent strings are retained.
    synchronized boolean claim(UUID receipt, long now) {
        if (now / 60_000 != minute) {
            minute = now / 60_000;
            attempts = 0;
        }
        while (!accepted.isEmpty() && accepted.firstEntry().getValue() <= now - WINDOW_MS) accepted.pollFirstEntry();
        if (accepted.containsKey(receipt)) return false;
        if (++attempts > MAX_PER_MINUTE || accepted.size() >= MAX_RECEIPTS) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        accepted.put(receipt, now);
        return true;
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "공지 조회 요청을 확인해 주세요.");
    }
}
