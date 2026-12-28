package com.example.toiletapi.announcement;

import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record AnnouncementImage(String src, String alt) {
    private static final String JPEG = "data:image/jpeg;base64,";
    private static final String PNG = "data:image/png;base64,";
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_SIDE = 2400;
    static final int MAX_SRC_LENGTH = JPEG.length() + 4 * Math.ceilDiv(MAX_BYTES, 3);
    private static final Pattern INVALID_ALT = Pattern.compile("[\\p{Cc}\\p{Cs}\\p{Zl}\\p{Zp}]");

    record Upload(byte[] bytes, String alt) { }

    static AnnouncementImage fromStorage(byte[] bytes, String alt) {
        if (bytes == null) return null;
        String prefix = bytes[0] == (byte) 0x89 ? PNG : JPEG;
        return new AnnouncementImage(prefix + Base64.getEncoder().encodeToString(bytes), alt);
    }

    static Upload read(JsonNode image) {
        if (!image.isObject() || image.size() != 2 || !image.path("src").isTextual() || !image.path("alt").isTextual()) {
            throw invalid();
        }
        String alt = image.get("alt").textValue().strip();
        if (alt.isBlank() || alt.length() > 100 || INVALID_ALT.matcher(alt).find()) {
            throw new IllegalArgumentException("이미지 설명을 한 줄로 1~100자까지 입력해 주세요.");
        }
        String src = image.get("src").textValue();
        String prefix = src.startsWith(PNG) ? PNG : src.startsWith(JPEG) ? JPEG : null;
        if (prefix == null) throw invalid();
        if (src.length() > MAX_SRC_LENGTH) throw tooLarge();
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(src.substring(prefix.length()));
        } catch (IllegalArgumentException malformed) {
            throw invalid();
        }
        if (bytes.length > MAX_BYTES) throw tooLarge();
        return new Upload(normalize(bytes, prefix.equals(PNG) ? "PNG" : "JPEG"), alt);
    }

    private static byte[] normalize(byte[] bytes, String format) {
        // Bound dimensions before allocating pixels. Rebuild from pixels alone, dropping profiles,
        // metadata and any bytes appended to the user-supplied file.
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                if (!format.equalsIgnoreCase(reader.getFormatName())) throw invalid();
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width < 1 || width > MAX_SIDE || height < 1 || height > MAX_SIDE) throw invalid();
                var source = reader.read(0);
                var clean = new BufferedImage(width, height, source.getColorModel().hasAlpha()
                        ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                var graphics = clean.createGraphics();
                try {
                    graphics.drawImage(source, 0, 0, null);
                } finally {
                    graphics.dispose();
                }
                var encoded = new ByteArrayOutputStream();
                try (var output = new MemoryCacheImageOutputStream(encoded)) {
                    if (!ImageIO.write(clean, format, output)) throw invalid();
                }
                if (encoded.size() > MAX_BYTES) throw tooLarge();
                return encoded.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException | IndexOutOfBoundsException malformed) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("가로와 세로가 각각 2,400픽셀 이하인 JPEG 또는 PNG 이미지를 선택해 주세요.");
    }

    private static ResponseStatusException tooLarge() {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "이미지 크기를 512KB 이하로 줄여 주세요.");
    }
}
