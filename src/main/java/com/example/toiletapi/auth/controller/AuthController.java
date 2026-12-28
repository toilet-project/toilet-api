package com.example.toiletapi.auth.controller;

import com.example.toiletapi.auth.model.AppUser;
import com.example.toiletapi.auth.model.Role;
import com.example.toiletapi.auth.repository.AppUserRepository;
import com.example.toiletapi.auth.service.AuthTokenService;
import com.example.toiletapi.auth.service.RefreshTokenStore;
import com.example.toiletapi.auth.service.UserRolePolicyService;
import com.example.toiletapi.auth.service.AccountService;
import com.example.toiletapi.auth.model.UserStatus;
import com.example.toiletapi.policy.service.PolicyConsentService;
import com.example.toiletapi.photo.PhotoService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String REFRESH_COOKIE = "geupddong_refresh";
    private final RefreshTokenStore refreshTokenStore;
    private final AuthTokenService tokenService;
    private final AppUserRepository userRepository;
    private final UserRolePolicyService rolePolicyService;
    private final PolicyConsentService policyConsentService;
    private final AccountService accountService;
    private final com.example.toiletapi.auth.service.AccountErasureService erasureService;
    private final com.example.toiletapi.auth.service.AccountLifecycleGate lifecycle;
    private final PhotoService photos;

    public AuthController(RefreshTokenStore refreshTokenStore, AuthTokenService tokenService,
                          AppUserRepository userRepository, UserRolePolicyService rolePolicyService,
                          PolicyConsentService policyConsentService, AccountService accountService,
                          com.example.toiletapi.auth.service.AccountErasureService erasureService,
                          com.example.toiletapi.auth.service.AccountLifecycleGate lifecycle,
                          PhotoService photos) {
        this.refreshTokenStore = refreshTokenStore;
        this.tokenService = tokenService;
        this.userRepository = userRepository;
        this.rolePolicyService = rolePolicyService;
        this.policyConsentService = policyConsentService;
        this.accountService = accountService;
        this.erasureService = erasureService;
        this.lifecycle = lifecycle;
        this.photos = photos;
    }

    @PostMapping("/refresh")
    public ResponseEntity<Void> refresh(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response) {
        String refreshToken = cookie(request.getCookies(), REFRESH_COOKIE);
        Long userId = refreshToken == null ? null : refreshTokenStore.findUserId(refreshToken).orElse(null);
        if (userId == null) return ResponseEntity.status(401).build();
        AppUser user = userRepository.findById(userId).orElse(null);
        if (user == null || user.getStatus() == UserStatus.SUSPENDED || user.getStatus() == UserStatus.WITHDRAWN) {
            return ResponseEntity.status(401).build();
        }
        tokenService.revoke(refreshToken);
        writeCookies(response, tokenService.issue(userId, List.copyOf(rolePolicyService.rolesOf(userId))));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/me")
    public AuthProfileResponse me(@AuthenticationPrincipal Jwt jwt) {
        Long userId = Long.valueOf(jwt.getSubject());
        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));
        PhotoService.State profilePhoto = user.getStatus() == UserStatus.ACTIVE ? photos.state(userId) : null;
        var policies = policyConsentService.status(userId);
        boolean rankingConsentPending = user.getStatus() == UserStatus.ACTIVE && !policies.consentRequired()
                && user.isRankingEnabled() && policies.rankingConsentMissing();
        return new AuthProfileResponse(jwt.getSubject(), user.getDisplayName(), user.getMaskedEmail(), user.getStatus(),
                jwt.getClaimAsStringList("roles"), policies.consentRequired(), rankingConsentPending, profilePhoto,
                jwt.getExpiresAt());
    }

    @DeleteMapping("/me")
    public ResponseEntity<?> withdraw(@AuthenticationPrincipal Jwt jwt, HttpServletResponse response,
            jakarta.servlet.http.HttpServletRequest servletRequest,
            @org.springframework.web.bind.annotation.RequestBody(required = false) WithdrawalRequest request) {
        AuthenticatedMutationBoundary.requireTrustedOriginOrBearer(servletRequest, jwt);
        lifecycle.requireWithdrawal();
        boolean retain = request != null && request.retainForRecovery();
        Long id = Long.valueOf(jwt.getSubject());
        var receipt = accountService.withdraw(id, retain, request == null ? null : request.consentVersion());
        clearCookies(response);
        if (!retain) {
            boolean erased;
            try { erased = erasureService.eraseIfDue(id, com.example.toiletapi.global.time.KoreanTime.now()); }
            catch (Exception failure) { erased = false; }
            // A skipped/no-op deletion is not proof of completed erasure.
            if (!erased) {
                erasureService.recordFailure(id);
                return ResponseEntity.accepted().cacheControl(org.springframework.http.CacheControl.noStore()).build();
            }
        }
        return retain ? ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(receipt)
                : ResponseEntity.noContent().cacheControl(org.springframework.http.CacheControl.noStore()).build();
    }

    @org.springframework.web.bind.annotation.PatchMapping("/me/profile")
    public NicknameResponse updateProfile(@AuthenticationPrincipal Jwt jwt,
            @org.springframework.web.bind.annotation.RequestBody NicknameRequest request) {
        return new NicknameResponse(accountService.updateNickname(Long.valueOf(jwt.getSubject()), request.displayName()));
    }

    public record NicknameRequest(String displayName) { }
    public record NicknameResponse(String displayName) { }

    @GetMapping("/withdrawal-options")
    public WithdrawalOptions withdrawalOptions() {
        return new WithdrawalOptions(lifecycle.withdrawalAvailable(), com.example.toiletapi.auth.model.AccountWithdrawal.CONSENT_VERSION,
                com.example.toiletapi.global.time.KoreanTime.now().plusMonths(3).atOffset(java.time.ZoneOffset.ofHours(9)));
    }
    public record WithdrawalRequest(boolean retainForRecovery, String consentVersion) { }
    public record WithdrawalOptions(boolean enabled, String consentVersion, java.time.OffsetDateTime purgeAfter) { }

    public static void clearCookies(HttpServletResponse response) {
        expire(response, "geupddong_access", "/"); expire(response, REFRESH_COOKIE, "/api/v1/auth");
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response) {
        String refreshToken = cookie(request.getCookies(), REFRESH_COOKIE);
        if (refreshToken != null) tokenService.revoke(refreshToken);
        expire(response, "geupddong_access", "/");
        expire(response, REFRESH_COOKIE, "/api/v1/auth");
        return ResponseEntity.noContent().build();
    }

    public static void writeCookies(HttpServletResponse response, AuthTokenService.IssuedTokens tokens) {
        add(response, "geupddong_access", tokens.accessToken(), Duration.between(java.time.Instant.now(), tokens.accessTokenExpiresAt()), "/");
        add(response, REFRESH_COOKIE, tokens.refreshToken(), tokens.refreshTokenTtl(), "/api/v1/auth");
    }
    private static void add(HttpServletResponse response, String name, String value, Duration ttl, String path) {
        response.addHeader("Set-Cookie", ResponseCookie.from(name, value).httpOnly(true).secure(true).sameSite("Lax")
                .path(path).maxAge(ttl).build().toString());
    }
    private static void expire(HttpServletResponse response, String name, String path) { add(response, name, "", Duration.ZERO, path); }
    private static String cookie(Cookie[] cookies, String name) {
        if (cookies == null) return null;
        for (Cookie cookie : cookies) if (name.equals(cookie.getName())) return cookie.getValue();
        return null;
    }

    public record AuthProfileResponse(String userId, String displayName, String email, UserStatus status,
                                      List<String> roles, boolean consentRequired, boolean rankingConsentPending,
                                      PhotoService.State profilePhoto,
                                      java.time.Instant accessTokenExpiresAt) { }
}
