package com.example.toiletapi.toilet.controller;

import com.example.toiletapi.toilet.dto.PopularToiletResponse;
import com.example.toiletapi.toilet.service.PopularToiletService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PopularToiletController {
    private final PopularToiletService service;

    @GetMapping("/api/v1/toilets/popular")
    public ResponseEntity<PopularToiletResponse> popular(@RequestParam String sigunguCode) {
        return ResponseEntity.ok().header("X-Robots-Tag", "noindex")
                .header("Cache-Control", "private, no-store")
                .body(service.popular(sigunguCode));
    }
}
