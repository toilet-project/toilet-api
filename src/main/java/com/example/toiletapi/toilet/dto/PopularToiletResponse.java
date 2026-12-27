package com.example.toiletapi.toilet.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

public record PopularToiletResponse(List<Item> views, List<Item> reviews, List<Item> likes) {
    public record Item(
            long id,
            String name,
            long count,
            @JsonInclude(JsonInclude.Include.NON_NULL) Double rating,
            @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> translations
    ) {}
}
