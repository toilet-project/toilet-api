package com.example.toiletapi.toilet.controller;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.toiletapi.auth.config.OAuthLoginSuccessHandler;
import com.example.toiletapi.auth.config.SecurityConfig;
import com.example.toiletapi.global.config.CorsConfig;
import com.example.toiletapi.policy.service.PolicyConsentRequiredException;
import com.example.toiletapi.policy.service.PolicyConsentService;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.service.ToiletService;
import jakarta.servlet.http.Cookie;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(value = PrivateToiletController.class, properties = {
        "spring.security.oauth2.client.registration.google.client-id=test-google-client",
        "spring.security.oauth2.client.registration.google.client-secret=test-google-secret",
        "spring.security.oauth2.client.registration.kakao.client-id=test-kakao-client",
        "spring.security.oauth2.client.registration.kakao.client-secret=test-kakao-secret"
})
@Import({CorsConfig.class, SecurityConfig.class})
class PrivateToiletControllerTest {
    private static final String PATH = "/api/v1/me/private-toilets";
    @Autowired MockMvc mvc;
    @MockitoBean ToiletService service;
    @MockitoBean PolicyConsentService policies;
    @MockitoBean OAuthLoginSuccessHandler login;
    @MockitoBean JwtDecoder tokens;

    private void loginAs(String id) {
        when(tokens.decode("test")).thenReturn(Jwt.withTokenValue("test").header("alg", "HS256")
                .subject(id).claim("auth_version", 4).claim("roles", List.of("ADMIN")).build());
    }

    @Test void unauthenticatedOrIneligibleRequestsCannotReadDetails() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        loginAs("17");
        doThrow(new PolicyConsentRequiredException()).when(policies).requireEligibleUser(17L);
        mvc.perform(get(PATH).header("Authorization", "Bearer test")).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test void anonymousCacheAndClientSelectedOwnerCannotBeUsedEvenByAdmin() throws Exception {
        loginAs("18");
        mvc.perform(get(PATH).queryParam("userId", "17").queryParam("toiletId", "31")
                        .header("Authorization", "Bearer test"))
                .andExpect(status().isOk()).andExpect(content().json("[]"))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        verify(service).privateToilets(18L, 4L);
        verifyNoMoreInteractions(service);
    }

    @Test void cookieReturnsOnlyTheSignedInOwnersDetails() throws Exception {
        loginAs("17");
        var facility = Toilet.fromApprovedReport("개인 시설", BigDecimal.ONE, BigDecimal.TEN, "합성 주소", null);
        when(service.privateToilets(17L, 4L)).thenReturn(List.of(
                ToiletDetailResponse.from(facility, null, null, Map.of())));
        mvc.perform(get(PATH).cookie(new Cookie("geupddong_access", "test")))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"))
                .andExpect(jsonPath("$[0].name").value("개인 시설"))
                .andExpect(jsonPath("$[0].userId").doesNotExist())
                .andExpect(jsonPath("$[0].visibilityVersion").doesNotExist());
        verify(policies).requireEligibleUser(17L);
    }
}
