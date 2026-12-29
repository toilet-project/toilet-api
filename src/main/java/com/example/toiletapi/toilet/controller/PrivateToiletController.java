package com.example.toiletapi.toilet.controller;

import com.example.toiletapi.policy.service.PolicyConsentService;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.service.ToiletService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequiredArgsConstructor
public class PrivateToiletController {
    private final ToiletService toilets;
    private final PolicyConsentService policies;

    // Deliberately outside the public /api/v1/toilets/** path. No client-selected user or facility ID.
    @GetMapping("/api/v1/me/private-toilets")
    public ResponseEntity<List<ToiletDetailResponse>> mine(@AuthenticationPrincipal Jwt jwt) {
        if (jwt == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        long userId;
        try {
            userId = Long.parseLong(jwt.getSubject());
        } catch (NumberFormatException invalid) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        Number version = jwt.getClaim("auth_version");
        if (userId <= 0 || version == null || version.longValue() < 0)
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        policies.requireEligibleUser(userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Robots-Tag", "noindex, nofollow")
                .body(toilets.privateToilets(userId, version.longValue()));
    }
}
