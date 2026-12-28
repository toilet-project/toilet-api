package com.example.toiletapi.announcement;

import com.example.toiletapi.auth.config.OAuthReturnTargets;
import com.example.toiletapi.auth.controller.AuthenticatedMutationBoundary;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/admin/v1/announcements")
public class AdminAnnouncementController {
    private final AnnouncementService service;

    public AdminAnnouncementController(AnnouncementService service) {
        this.service = service;
    }

    @GetMapping
    public ResponseEntity<AnnouncementService.AdminPage> page(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return response(service.page(jwt, page, size));
    }

    @GetMapping("/{id}")
    public ResponseEntity<AnnouncementService.AdminDetail> detail(@AuthenticationPrincipal Jwt jwt, @PathVariable long id) {
        return response(service.detail(jwt, id));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AnnouncementService.AdminDetail> create(@AuthenticationPrincipal Jwt jwt,
            HttpServletRequest request) throws IOException {
        return response(service.create(jwt, input(request, jwt, false)));
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<AnnouncementService.AdminDetail> update(@AuthenticationPrincipal Jwt jwt,
            @PathVariable long id, HttpServletRequest request) throws IOException {
        return response(service.update(jwt, id, input(request, jwt, true)));
    }

    private static AnnouncementInput input(HttpServletRequest request, Jwt jwt, boolean editing) throws IOException {
        AuthenticatedMutationBoundary.requireTrustedOriginOrBearer(request, jwt);
        String origin = request.getHeader("Origin");
        if (origin != null && !OAuthReturnTargets.ADMIN.equals(origin)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자 페이지에서만 등록할 수 있습니다.");
        }
        return AnnouncementInput.read(request.getInputStream(), editing);
    }

    private static <T> ResponseEntity<T> response(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(body);
    }
}
