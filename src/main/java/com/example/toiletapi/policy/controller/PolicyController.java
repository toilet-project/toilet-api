package com.example.toiletapi.policy.controller;

import com.example.toiletapi.auth.controller.AuthenticatedMutationBoundary;
import com.example.toiletapi.policy.dto.*;
import com.example.toiletapi.policy.service.PolicyConsentService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class PolicyController {
    private final PolicyConsentService service;
    private final com.example.toiletapi.photo.PhotoSync photos;

    @GetMapping("/api/v1/policies")
    public List<PolicyDocumentResponse> policies() {
        return service.activePolicies();
    }

    @GetMapping("/api/v1/auth/consents/status")
    public PolicyConsentStatusResponse status(@AuthenticationPrincipal Jwt jwt) {
        return service.status(userId(jwt));
    }

    @GetMapping("/api/v1/auth/consents/ranking")
    public ResponseEntity<RankingPublicationResponse> ranking(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(service.ranking(userId(jwt), authVersion(jwt)));
    }

    @PutMapping(path = "/api/v1/auth/consents/ranking", consumes = "application/json")
    public ResponseEntity<RankingPublicationResponse> changeRanking(@AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request, @RequestBody Map<String, Object> choice) {
        AuthenticatedMutationBoundary.requireTrustedOriginOrBearer(request, jwt);
        // Never coerce strings or numeric flags to consent, or infer consent from a missing property.
        if (choice.size() != 4 || !(choice.get("enabled") instanceof Boolean enabled)
                || !(choice.get("version") instanceof String version) || version.isBlank() || version.length() > 20
                || !(choice.get("expectedUserId") instanceof String expectedUserId)
                || !(choice.get("expectedNickname") instanceof String expectedNickname)) {
            throw new IllegalArgumentException("랭킹 공개 동의 정보를 확인해 주세요.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate())
                .body(service.changeRanking(userId(jwt), authVersion(jwt), enabled, version, expectedUserId, expectedNickname));
    }

    private long authVersion(Jwt jwt) {
        Number version = jwt.getClaim("auth_version");
        return version == null ? 0 : version.longValue();
    }

    @PostMapping("/api/v1/auth/consents")
    public PolicyConsentStatusResponse agree(@Valid @RequestBody AgreePoliciesRequest request,
                                             @AuthenticationPrincipal Jwt jwt) {
        var result = service.agree(userId(jwt), request.policyKeys());
        // The service transaction has committed; never download before signup consent completes.
        if (!result.consentRequired()) photos.completeSignup(userId(jwt));
        return result;
    }

    private Long userId(Jwt jwt) {
        try { return Long.valueOf(jwt.getSubject()); }
        catch (RuntimeException exception) { throw new IllegalArgumentException("인증 사용자 식별자가 올바르지 않습니다."); }
    }
}
