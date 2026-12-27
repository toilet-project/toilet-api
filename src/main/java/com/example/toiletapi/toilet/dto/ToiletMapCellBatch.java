package com.example.toiletapi.toilet.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/** Only the opt-in batch omits address keys and empty group metadata. */
public record ToiletMapCellBatch(ToiletMapMeta meta, List<Marker> toilets) {

    public static ToiletMapCellBatch of(List<Marker> markers) {
        return new ToiletMapCellBatch(
                new ToiletMapMeta(8, ToiletMapDisplayType.MARKER, markers.size(), markers.size()), markers);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Marker(
            Long id, String name, String toiletType, double latitude, double longitude,
            Long displayGroupId, String displayGroupName,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> displayGroupTranslations,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Translation> translations,
            int filterFlags, int filterSchema
    ) {}

    public record Translation(String name) {}
}
