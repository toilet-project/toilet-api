package com.example.toiletapi.toilet.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.toiletapi.global.config.CorsConfig;
import com.example.toiletapi.auth.config.SecurityConfig;
import com.example.toiletapi.auth.config.OAuthLoginSuccessHandler;
import com.example.toiletapi.global.exception.ToiletNotFoundException;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.dto.ToiletRegionResponse;
import com.example.toiletapi.toilet.dto.ToiletMapResponse;
import com.example.toiletapi.toilet.dto.ToiletMapCellBatch;
import com.example.toiletapi.toilet.dto.ToiletMapSearchResponse;
import com.example.toiletapi.toilet.dto.ToiletTranslationResponse;
import com.example.toiletapi.toilet.service.ToiletService;
import com.example.toiletapi.toilet.service.MapClusterSourceAuth;
import java.math.BigDecimal;
import java.util.List;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(value = ToiletController.class, properties = {
        "spring.security.oauth2.client.registration.google.client-id=test-google-client",
        "spring.security.oauth2.client.registration.google.client-secret=test-google-secret",
        "spring.security.oauth2.client.registration.kakao.client-id=test-kakao-client",
        "spring.security.oauth2.client.registration.kakao.client-secret=test-kakao-secret"
})
@Import({CorsConfig.class, SecurityConfig.class})
class ToiletControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ToiletService toiletService;

    @MockitoBean
    private MapClusterSourceAuth mapClusterSourceAuth;

    @MockitoBean
    private OAuthLoginSuccessHandler oauthLoginSuccessHandler;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void shouldReturnToiletsWithinMapBounds() throws Exception {
        when(toiletService.getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(ToiletMapSearchResponse.markers(
                        3,
                        List.of(new ToiletMapResponse(101L, "강남역 공중화장실", "공중화장실", 37.4979, 127.0276, null, null,
                                Map.of("en", new ToiletTranslationResponse("Gangnam Station Restroom", "396 Gangnam-daero", null))))
                ));

        mockMvc.perform(get("/api/v1/toilets")
                        .param("southLat", "37.4900")
                        .param("northLat", "37.5100")
                        .param("westLng", "127.0100")
                        .param("eastLng", "127.0300")
                        .param("zoom", "3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.meta.map_level").value(3))
                .andExpect(jsonPath("$.meta.display_type").value("MARKER"))
                .andExpect(jsonPath("$.meta.total_count").value(1))
                .andExpect(jsonPath("$.meta.result_count").value(1))
                .andExpect(jsonPath("$.toilets[0].id").value(101))
                .andExpect(jsonPath("$.toilets[0].name").value("강남역 공중화장실"))
                .andExpect(jsonPath("$.toilets[0].toiletType").value("공중화장실"))
                .andExpect(jsonPath("$.toilets[0].latitude").value(37.4979))
                .andExpect(jsonPath("$.toilets[0].longitude").value(127.0276))
                .andExpect(jsonPath("$.toilets[0].translations.en.name").value("Gangnam Station Restroom"))
                .andExpect(jsonPath("$.clusters").doesNotExist());

        verify(toiletService).getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(), anyBoolean());
    }

    @Test
    void shouldExposeCompactMapCellWithoutChangingTheLegacyEndpoint() throws Exception {
        when(toiletService.getMapCellMarkers(any(), any(), any(), any()))
                .thenReturn(ToiletMapSearchResponse.markers(8,
                        List.of(new ToiletMapResponse(101L, "문화원", "공중화장실", 37.52, 127.02, null, null,
                                Map.of("en", new ToiletTranslationResponse("Cultural Center", null, null))))));

        mockMvc.perform(get("/api/v1/toilets/map-cell")
                        .param("southLat", "37.50").param("northLat", "37.55")
                        .param("westLng", "127.00").param("eastLng", "127.05"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toilets[0].translations.en.name").value("Cultural Center"))
                .andExpect(jsonPath("$.toilets[0].translations.en.roadAddress").hasJsonPath())
                .andExpect(jsonPath("$.toilets[0].translations.en.roadAddress").isEmpty());
        verify(toiletService).getMapCellMarkers(any(), any(), any(), any());
    }

    @Test
    void optInCellBatchKeepsCountsGroupNamesAndZeroFlagsWithoutAddressKeys() throws Exception {
        var marker = new ToiletMapCellBatch.Marker(101L, "문화원", "공중화장실", 37.52, 127.02,
                5L, "문화원 앞", Map.of("en", "Center entrance"),
                Map.of("en", new ToiletMapCellBatch.Translation("Cultural Center")), 0, 3);
        when(toiletService.getMapCellBatch(any(), any(), any(), any())).thenReturn(ToiletMapCellBatch.of(List.of(marker)));
        mockMvc.perform(get("/api/v1/toilets/map-cell").param("batch", "true")
                        .param("southLat", "37.50").param("northLat", "37.60")
                        .param("westLng", "127.00").param("eastLng", "127.15"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.meta.display_type").value("MARKER"))
                .andExpect(jsonPath("$.meta.map_level").value(8))
                .andExpect(jsonPath("$.meta.total_count").value(1))
                .andExpect(jsonPath("$.meta.result_count").value(1))
                .andExpect(jsonPath("$.toilets[0].translations.en.name").value("Cultural Center"))
                .andExpect(jsonPath("$.toilets[0].translations.en.roadAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.toilets[0].translations.en.jibunAddress").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.toilets[0].displayGroupTranslations.en").value("Center entrance"))
                .andExpect(jsonPath("$.toilets[0].filterFlags").value(0))
                .andExpect(jsonPath("$.toilets[0].filterSchema").value(3));
        verify(toiletService).getMapCellBatch(new BigDecimal("37.50"), new BigDecimal("37.60"),
                new BigDecimal("127.00"), new BigDecimal("127.15"));
    }

    @Test
    void mapCellPointsExposeOnlyPublicTuplesAndVersion() throws Exception {
        when(toiletService.getMapCellPoints(any(), any(), any(), any()))
                .thenReturn(List.of(new double[] {101, 37.52, 127.02, 127}));

        mockMvc.perform(get("/api/v1/toilets/map-cell-points")
                        .param("southLat", "37.50").param("northLat", "37.60")
                        .param("westLng", "127.00").param("eastLng", "127.15"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Map-Filter-Schema", "3"))
                .andExpect(header().string("X-Map-Point-Count", "1"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].length()").value(4))
                .andExpect(jsonPath("$[0][0]").value(101))
                .andExpect(jsonPath("$[0][1]").value(37.52))
                .andExpect(jsonPath("$[0][2]").value(127.02))
                .andExpect(jsonPath("$[0][3]").value(127));
        verify(toiletService).getMapCellPoints(new BigDecimal("37.50"), new BigDecimal("37.60"),
                new BigDecimal("127.00"), new BigDecimal("127.15"));
    }

    @Test
    void mapCellPointsRequireAllBoundsAndReturnAnArrayForAnEmptyCell() throws Exception {
        mockMvc.perform(get("/api/v1/toilets/map-cell-points")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v1/toilets/map-cell-points")
                        .param("southLat", "37.50").param("northLat", "37.55")
                        .param("westLng", "127.00").param("eastLng", "127.05"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Map-Point-Count", "0"))
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void shouldExposeCoordinatesOnlyForSharedClusterSnapshot() throws Exception {
        when(toiletService.getPublicClusterPoints()).thenReturn(List.of(new double[] {37.52, 127.02}));

        mockMvc.perform(get("/api/v1/toilets/map-cluster-points")
                        .header("X-Map-Cluster-Timestamp", "1780000000")
                        .header("X-Map-Cluster-Signature", "a".repeat(64)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0][0]").value(37.52))
                .andExpect(jsonPath("$[0][1]").value(127.02));
        verify(toiletService).getPublicClusterPoints();
        verify(mapClusterSourceAuth).requireValid("1780000000", "a".repeat(64));
    }

    @Test
    void shouldAuthenticateSeparateFilterSourceBeforeServingPublicMetadata() throws Exception {
        when(toiletService.getPublicFilterPoints()).thenReturn(List.of(new double[]{101, 37.52, 127.02, 127}));
        mockMvc.perform(get("/api/v1/toilets/map-filter-points")
                        .header("X-Map-Cluster-Timestamp", "1780000000")
                        .header("X-Map-Cluster-Signature", "b".repeat(64)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0][0]").value(101))
                .andExpect(jsonPath("$[0][1]").value(37.52))
                .andExpect(jsonPath("$[0][2]").value(127.02))
                .andExpect(jsonPath("$[0][3]").value(127))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("X-Map-Filter-Schema", "3"));
        verify(mapClusterSourceAuth).requireValidFilterPoints("1780000000", "b".repeat(64));
    }

    @Test
    void filterSourceRejectsUnsignedRequestsWithoutDatabaseRead() throws Exception {
        org.mockito.Mockito.doThrow(new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.UNAUTHORIZED))
                .when(mapClusterSourceAuth).requireValidFilterPoints(null, null);
        mockMvc.perform(get("/api/v1/toilets/map-filter-points")).andExpect(status().isUnauthorized());
        org.mockito.Mockito.verifyNoInteractions(toiletService);
    }

    @Test
    void shouldPassAdditiveFlagsAndLegacyOpen24hWithoutDroppingEither() throws Exception {
        when(toiletService.getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(),
                anyBoolean(), org.mockito.ArgumentMatchers.eq(6)))
                .thenReturn(ToiletMapSearchResponse.markers(3, List.of()));
        mockMvc.perform(get("/api/v1/toilets").param("southLat", "37.49").param("northLat", "37.51")
                        .param("westLng", "127.01").param("eastLng", "127.03")
                        .param("open24h", "true").param("filterFlags", "6"))
                .andExpect(status().isOk());
        verify(toiletService).getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(),
                org.mockito.ArgumentMatchers.eq(true), org.mockito.ArgumentMatchers.eq(6));
    }

    @Test
    void shouldPassTwentyFourHourFilterToService() throws Exception {
        when(toiletService.getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(), anyBoolean()))
                .thenReturn(ToiletMapSearchResponse.markers(3, List.of()));

        mockMvc.perform(get("/api/v1/toilets")
                        .param("southLat", "37.4900")
                        .param("northLat", "37.5100")
                        .param("westLng", "127.0100")
                        .param("eastLng", "127.0300")
                        .param("zoom", "3")
                        .param("open24h", "true"))
                .andExpect(status().isOk());

        verify(toiletService).getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(),
                org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void shouldReturnStandardErrorResponseForInvalidRequest() throws Exception {
        when(toiletService.getToiletsInBounds(any(), any(), any(), any(), any(), anyBoolean(), anyBoolean()))
                .thenThrow(new IllegalArgumentException("카카오맵 레벨은 1부터 14 사이여야 합니다."));

        mockMvc.perform(get("/api/v1/toilets")
                        .param("southLat", "37.4900")
                        .param("northLat", "37.5100")
                        .param("westLng", "127.0100")
                        .param("eastLng", "127.0300")
                        .param("zoom", "15"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.error.message").value("카카오맵 레벨은 1부터 14 사이여야 합니다."));
    }

    @Test
    void shouldAllowConfiguredWebOrigin() throws Exception {
        mockMvc.perform(options("/api/v1/toilets")
                        .header("Origin", "https://geupddong.com")
                        .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "https://geupddong.com"));
    }

    @Test
    void shouldReturnToiletDetail() throws Exception {
        when(toiletService.getToiletDetail(101L)).thenReturn(detailResponse());

        mockMvc.perform(get("/api/v1/toilets/101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(101))
                .andExpect(jsonPath("$.name").value("강남역 공중화장실"))
                .andExpect(jsonPath("$.latitude").value(37.4979))
                .andExpect(jsonPath("$.longitude").value(127.0276))
                .andExpect(jsonPath("$.maleToiletCount").value(3))
                .andExpect(jsonPath("$.femaleToiletCount").value(6))
                .andExpect(jsonPath("$.hasEmergencyBell").value("Y"));

        verify(toiletService).getToiletDetail(101L);
    }

    @Test
    void shouldReturnNotFoundForMissingToilet() throws Exception {
        when(toiletService.getToiletDetail(999L)).thenThrow(new ToiletNotFoundException(999L));

        mockMvc.perform(get("/api/v1/toilets/999"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("TOILET_NOT_FOUND"));
    }

    @Test
    void shouldExposeVerifiedRegionWithoutChangingExistingDetailFields() throws Exception {
        when(toiletService.getToiletDetail(101L)).thenReturn(detailResponse(
                new ToiletRegionResponse("서울특별시", "11", "강남구", "11680", null, "강남구")));
        mockMvc.perform(get("/api/v1/toilets/101"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.region.sidoName").value("서울특별시"))
                .andExpect(jsonPath("$.region.sidoCode").value("11"))
                .andExpect(jsonPath("$.region.sigunguCode").value("11680"))
                .andExpect(jsonPath("$.roadAddress").value("서울특별시 강남구 강남대로 396"));
    }

    @Test
    void shouldRejectUnauthenticatedAdminRequest() throws Exception {
        mockMvc.perform(get("/api/admin/monitoring"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void shouldRejectUserRoleFromAdminRequest() throws Exception {
        when(jwtDecoder.decode("user-access-token")).thenReturn(new Jwt(
                "user-access-token", Instant.now(), Instant.now().plusSeconds(60),
                Map.of("alg", "HS256"), Map.of("sub", "7", "roles", List.of("USER"))));

        mockMvc.perform(get("/api/admin/monitoring").header("Authorization", "Bearer user-access-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCESS_DENIED"));
    }

    private ToiletDetailResponse detailResponse() {
        return detailResponse(null);
    }

    private ToiletDetailResponse detailResponse(ToiletRegionResponse region) {
        return new ToiletDetailResponse(
                101L, "강남역 공중화장실", "공중화장실", "서울특별시 강남구 강남대로 396", "서울특별시 강남구 역삼동 858", new java.math.BigDecimal("37.4979"), new java.math.BigDecimal("127.0276"),
                3, 4, 1, 1, 0, 1, 6, 1, 1,
                "강남구청", "02-3423-5900", "24시간", "연중무휴", "2018-05",
                "Y", "화장실 내부", "Y", "Y", "여자화장실 입구", "2024-01-01", "PUBLIC_DATA", region, null, Map.of()
        );
    }
}
