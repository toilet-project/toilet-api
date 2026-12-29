package com.example.toiletapi.toilet.service;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;

import com.example.toiletapi.global.exception.ToiletNotFoundException;
import com.example.toiletapi.quality.repository.ToiletDisplayGroupRepository;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import com.example.toiletapi.toilet.repository.ToiletMarkerProjection;
import com.example.toiletapi.toilet.repository.ToiletFilterFlagsProjection;
import com.example.toiletapi.toilet.repository.ToiletFilterPointProjection;
import com.example.toiletapi.toilet.openinghours.OpeningHoursService;
import com.example.toiletapi.toilet.repository.ToiletRegionProjection;
import com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ToiletServiceTest {

    @Test
    void shouldExposeOnlyCurrentVerifiedRegion() {
        Toilet toilet = mock(Toilet.class);
        when(toilet.isPubliclyVisible()).thenReturn(true);
        ToiletRegionProjection region = mock(ToiletRegionProjection.class);
        when(toiletRepository.findById(101L)).thenReturn(Optional.of(toilet));
        when(toiletRepository.findCurrentRegion(101L)).thenReturn(Optional.of(region));
        when(region.getSidoName()).thenReturn("충청남도");
        when(region.getSidoCode()).thenReturn("44");
        when(region.getSigunguName()).thenReturn("천안시 서북구");
        when(region.getSigunguCode()).thenReturn("44133");
        when(region.getCityName()).thenReturn("천안시");
        when(region.getDistrictName()).thenReturn("서북구");

        var result = toiletService.getToiletDetail(101L).region();
        assertEquals("44", result.sidoCode());
        assertEquals("천안시 서북구", result.sigunguName());
        assertEquals("44133", result.sigunguCode());
        assertEquals("천안시", result.cityName());
        assertEquals("서북구", result.districtName());
    }

    @Test
    void shouldNotInventRegionWhenCurrentViewHasNoMatch() {
        Toilet toilet = mock(Toilet.class);
        when(toilet.isPubliclyVisible()).thenReturn(true);
        when(toiletRepository.findById(102L)).thenReturn(Optional.of(toilet));
        when(toiletRepository.findCurrentRegion(102L)).thenReturn(Optional.empty());
        when(toilet.getRoadAddress()).thenReturn("대전광역시 유성구 대학로 99");
        var result = toiletService.getToiletDetail(102L);
        assertNull(result.region());
        assertEquals("대전광역시 유성구 대학로 99", result.roadAddress());
    }

    @Mock
    private ToiletRepository toiletRepository;

    @Mock
    private ToiletDisplayGroupRepository displayGroupRepository;

    @Mock
    private OpeningHoursService openingHoursService;

    @Mock
    private ToiletTranslationService translationService;

    @InjectMocks
    private ToiletService toiletService;

    @BeforeEach
    void noTranslationsByDefault() {
        lenient().when(translationService.currentTranslations(anyCollection())).thenReturn(Map.of());
        lenient().when(translationService.currentMarkerNames(anyCollection())).thenReturn(Map.of());
        lenient().when(toiletRepository.findFilterFlagsByIds(anyList())).thenAnswer(invocation -> {
            List<Long> ids = invocation.getArgument(0);
            return ids.stream().map(id -> {
                var row = mock(ToiletFilterFlagsProjection.class);
                lenient().when(row.getId()).thenReturn(id);
                return row;
            }).toList();
        });
    }

    @Test
    void compactMapCellReadsOnlyMarkerRowsAndTranslatedNames() {
        BigDecimal south = new BigDecimal("37.50"), north = new BigDecimal("37.55");
        BigDecimal west = new BigDecimal("127.00"), east = new BigDecimal("127.05");
        ToiletMarkerProjection row = mock(ToiletMarkerProjection.class);
        when(row.getId()).thenReturn(101L);
        when(row.getName()).thenReturn("문화원");
        when(row.getToiletType()).thenReturn("공중화장실");
        when(row.getLatitude()).thenReturn(new BigDecimal("37.52"));
        when(row.getLongitude()).thenReturn(new BigDecimal("127.02"));
        when(row.getFilterFlags()).thenReturn(10);
        when(toiletRepository.findMarkerRowsByBounds(south, north, west, east)).thenReturn(List.of(row));
        when(displayGroupRepository.assignmentsFor(List.of(101L))).thenReturn(Map.of());
        when(translationService.currentMarkerNames(List.of(101L))).thenReturn(Map.of(101L, Map.of("en", "Cultural Center")));

        var response = toiletService.getMapCellMarkers(south, north, west, east);

        assertEquals("Cultural Center", response.toilets().getFirst().translations().get("en").name());
        assertNull(response.toilets().getFirst().translations().get("en").roadAddress());
        assertEquals(8, response.meta().mapLevel());
        assertEquals(10, response.toilets().getFirst().filterFlags());
        verify(toiletRepository).findMarkerRowsByBounds(south, north, west, east);
    }

    @Test
    void compactMapCellRejectsBroadPublicQueriesBeforeTouchingTheDatabase() {
        assertThrows(IllegalArgumentException.class, () -> toiletService.getMapCellMarkers(
                new BigDecimal("37.50"), new BigDecimal("38.00"),
                new BigDecimal("127.00"), new BigDecimal("127.05")));
        verifyNoInteractions(toiletRepository);
    }

    @Test
    void sixCellBatchReadsOneCompactProjectionAndOnlyTranslatedNames() {
        BigDecimal south = new BigDecimal("37.50"), north = new BigDecimal("37.60");
        BigDecimal west = new BigDecimal("127.00"), east = new BigDecimal("127.15");
        var row = mock(ToiletMarkerProjection.class);
        when(row.getId()).thenReturn(101L);
        when(row.getName()).thenReturn("문화원");
        when(row.getLatitude()).thenReturn(north);
        when(row.getLongitude()).thenReturn(west);
        when(row.getFilterFlags()).thenReturn(127);
        when(toiletRepository.findMarkerRowsByBounds(south, north, west, east)).thenReturn(List.of(row));
        when(displayGroupRepository.assignmentsFor(List.of(101L))).thenReturn(Map.of(101L,
                new ToiletDisplayGroupRepository.Assignment(7L, "문화원 앞", "Center entrance")));
        when(translationService.currentMarkerNames(List.of(101L))).thenReturn(Map.of(101L, Map.of("en", "Center")));

        var batch = toiletService.getMapCellBatch(south, north, west, east);
        var marker = batch.toilets().getFirst();
        assertEquals(1, batch.meta().totalCount());
        assertEquals(7L, marker.displayGroupId());
        assertEquals("Center entrance", marker.displayGroupTranslations().get("en"));
        assertEquals("Center", marker.translations().get("en").name());
        assertEquals(127, marker.filterFlags());
        assertEquals(3, marker.filterSchema());
        verify(toiletRepository).findMarkerRowsByBounds(south, north, west, east);
        verify(displayGroupRepository).assignmentsFor(List.of(101L));
        verify(translationService).currentMarkerNames(List.of(101L));
        verifyNoMoreInteractions(toiletRepository, translationService, displayGroupRepository);
        verifyNoInteractions(openingHoursService);
    }

    @Test
    void compactCellLimitsRemainDistinctFromTheOptInBatch() {
        BigDecimal south = new BigDecimal("37.50"), north = new BigDecimal("37.60");
        BigDecimal west = new BigDecimal("127.00"), east = new BigDecimal("127.20");
        assertThrows(IllegalArgumentException.class, () -> toiletService.getMapCellBatch(south, north, west, east));
        assertThrows(IllegalArgumentException.class, () -> toiletService.getMapCellMarkers(
                south, north, west, new BigDecimal("127.05")));
        verifyNoInteractions(toiletRepository);
        assertEquals(0, toiletService.getMapCellBatch(south, new BigDecimal("37.55"), west, east).meta().resultCount());
        assertEquals(0, toiletService.getMapCellMarkers(south, new BigDecimal("37.52"), west, west).meta().resultCount());
    }

    @Test
    void cellPointsNeedOnlyOneBoundedProjectionIncludingOuterEdges() {
        BigDecimal south = new BigDecimal("39.80"), north = new BigDecimal("40");
        BigDecimal west = new BigDecimal("124"), east = new BigDecimal("124.2000");
        var point = mock(ToiletFilterPointProjection.class);
        when(point.getId()).thenReturn(321L);
        when(point.getLatitude()).thenReturn(north);
        when(point.getLongitude()).thenReturn(west);
        when(point.getFilterFlags()).thenReturn(0);
        when(toiletRepository.findMapCellPoints(south, north, west, east)).thenReturn(List.of(point));

        var points = toiletService.getMapCellPoints(south, north, west, east);

        assertEquals(1, points.size());
        assertArrayEquals(new double[] {321, 40, 124, 0}, points.getFirst());
        verify(toiletRepository).findMapCellPoints(south, north, west, east);
        verifyNoMoreInteractions(toiletRepository);
        verifyNoInteractions(openingHoursService, translationService, displayGroupRepository);
    }

    @ParameterizedTest
    @CsvSource({
            "31.95, 32, 127, 127.05", "40, 40.05, 127, 127.05",
            "37, 37.05, 123.95, 124", "37, 37.05, 132, 132.05",
            "37, 37.25, 127, 127.05", "37, 37.05, 127, 127.25",
            "37.01, 37.06, 127, 127.05", "37, 37.05, 127, 127.01",
            "37, 37, 127, 127.05", "37, 37.05, 127.05, 127"
    })
    void cellPointsRejectUnboundedOrPartialCellsBeforeQuerying(
            BigDecimal south, BigDecimal north, BigDecimal west, BigDecimal east) {
        assertThrows(IllegalArgumentException.class, () -> toiletService.getMapCellPoints(south, north, west, east));
        assertThrows(IllegalArgumentException.class, () -> toiletService.getMapCellBatch(south, north, west, east));
        verifyNoInteractions(toiletRepository);
    }

    @Test
    void shouldQueryRepositoryWithRequestedBounds() {
        BigDecimal southLat = new BigDecimal("37.4900");
        BigDecimal northLat = new BigDecimal("37.5100");
        BigDecimal westLng = new BigDecimal("127.0100");
        BigDecimal eastLng = new BigDecimal("127.0300");
        when(toiletRepository.findByLatitudeBetweenAndLongitudeBetween(
                southLat, northLat, westLng, eastLng
        )).thenReturn(List.of());
        when(displayGroupRepository.assignmentsFor(List.of())).thenReturn(Map.of());

        assertTrue(toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng, 3, false).toilets().isEmpty());

        verify(toiletRepository).findByLatitudeBetweenAndLongitudeBetween(
                southLat, northLat, westLng, eastLng
        );
    }

    @Test
    void shouldIncludeAdministratorDisplayGroupOnMapMarkers() {
        BigDecimal southLat = new BigDecimal("37.4900");
        BigDecimal northLat = new BigDecimal("37.5100");
        BigDecimal westLng = new BigDecimal("127.0100");
        BigDecimal eastLng = new BigDecimal("127.0300");
        Toilet toilet = mock(Toilet.class);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getName()).thenReturn("문화원 1층");
        when(toilet.getToiletType()).thenReturn("공중화장실");
        when(toilet.getLatitude()).thenReturn(new BigDecimal("37.5000"));
        when(toilet.getLongitude()).thenReturn(new BigDecimal("127.0200"));
        when(toiletRepository.findByLatitudeBetweenAndLongitudeBetween(southLat, northLat, westLng, eastLng))
                .thenReturn(List.of(toilet));
        when(displayGroupRepository.assignmentsFor(List.of(101L))).thenReturn(Map.of(101L,
                new ToiletDisplayGroupRepository.Assignment(7L, "XXX문화원", "XXX Cultural Center")));

        var result = toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng, 3, false);

        assertEquals(7L, result.toilets().getFirst().displayGroupId());
        assertEquals("XXX문화원", result.toilets().getFirst().displayGroupName());
        assertEquals("XXX Cultural Center", result.toilets().getFirst().displayGroupTranslations().get("en"));
    }

    @Test
    void shouldUseOnlyConfirmedTwentyFourHourRowsWhenFilterIsEnabled() {
        BigDecimal southLat = new BigDecimal("37.4900");
        BigDecimal northLat = new BigDecimal("37.5100");
        BigDecimal westLng = new BigDecimal("127.0100");
        BigDecimal eastLng = new BigDecimal("127.0300");
        when(toiletRepository.findOpen24hByBounds(southLat, northLat, westLng, eastLng))
                .thenReturn(List.of());
        when(displayGroupRepository.assignmentsFor(List.of())).thenReturn(Map.of());

        var response = toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng,
                3, false, true);

        assertTrue(response.toilets().isEmpty());
        verify(toiletRepository).findOpen24hByBounds(southLat, northLat, westLng, eastLng);
    }

    @Test
    void shouldExposeCurrentTranslationsWithoutReplacingCanonicalMapName() {
        BigDecimal southLat = new BigDecimal("37.4900");
        BigDecimal northLat = new BigDecimal("37.5100");
        BigDecimal westLng = new BigDecimal("127.0100");
        BigDecimal eastLng = new BigDecimal("127.0300");
        Toilet toilet = mock(Toilet.class);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getName()).thenReturn("서울역 화장실");
        when(toilet.getToiletType()).thenReturn("공중화장실");
        when(toilet.getLatitude()).thenReturn(new BigDecimal("37.5000"));
        when(toilet.getLongitude()).thenReturn(new BigDecimal("127.0200"));
        when(toiletRepository.findByLatitudeBetweenAndLongitudeBetween(southLat, northLat, westLng, eastLng))
                .thenReturn(List.of(toilet));
        when(displayGroupRepository.assignmentsFor(List.of(101L))).thenReturn(Map.of());
        when(translationService.currentTranslations(List.of(101L))).thenReturn(Map.of(
                101L, Map.of("en", translation(101L, "Seoul Station Restroom"))));

        var result = toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng, 3, false);

        assertEquals("서울역 화장실", result.toilets().getFirst().name());
        assertEquals("Seoul Station Restroom", result.toilets().getFirst().translations().get("en").name());
    }

    @Test
    void shouldRejectReversedBounds() {
        assertThrows(
                IllegalArgumentException.class,
                () -> toiletService.getToiletsInBounds(
                        new BigDecimal("37.5100"),
                        new BigDecimal("37.4900"),
                        new BigDecimal("127.0100"),
                        new BigDecimal("127.0300"),
                        3,
                        false
                )
        );

        verifyNoInteractions(toiletRepository);
    }

    @Test
    void filteredMarkerReadsFlagsOnceForTheWholeResultAndPreservesLegacyOpen24h() {
        var south = new BigDecimal("37.50"); var north = new BigDecimal("37.55");
        var west = new BigDecimal("127.00"); var east = new BigDecimal("127.05");
        var toilet = mock(Toilet.class);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getLatitude()).thenReturn(south);
        when(toilet.getLongitude()).thenReturn(west);
        when(toiletRepository.findFilteredByBounds(south, north, west, east, 7)).thenReturn(List.of(toilet));
        var flagRow = mock(ToiletFilterFlagsProjection.class);
        when(flagRow.getId()).thenReturn(101L);
        when(flagRow.getFilterFlags()).thenReturn(15);
        when(toiletRepository.findFilterFlagsByIds(List.of(101L))).thenReturn(List.of(flagRow));
        when(displayGroupRepository.assignmentsFor(List.of(101L))).thenReturn(Map.of());

        var result = toiletService.getToiletsInBounds(south, north, west, east, 3, false, true, 6);

        assertEquals(15, result.toilets().getFirst().filterFlags());
        assertEquals(1, result.meta().totalCount());
        verify(toiletRepository).findFilterFlagsByIds(List.of(101L));
        verifyNoInteractions(openingHoursService);
    }

    @Test
    void wideFiltersApplyBeforeClusterCountsWithoutLoadingIndividualDetails() {
        var south = new BigDecimal("37.50"); var north = new BigDecimal("37.55");
        var west = new BigDecimal("127.00"); var east = new BigDecimal("127.05");
        when(toiletRepository.findFilteredClustersByBounds(south, north, west, east,
                new BigDecimal("0.01"), 31)).thenReturn(List.of());
        var result = toiletService.getToiletsInBounds(south, north, west, east, 10, false, true, 30);
        assertEquals(0, result.meta().totalCount());
        verify(toiletRepository).findFilteredClustersByBounds(south, north, west, east,
                new BigDecimal("0.01"), 31);
        verifyNoInteractions(openingHoursService, translationService, displayGroupRepository);
    }

    @Test
    void rejectsUnsupportedFilterBitsBeforeAnyDatabaseQuery() {
        for (int flags : new int[]{-1, 128, 255}) {
            assertThrows(IllegalArgumentException.class, () -> toiletService.getToiletsInBounds(
                    BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, 3, false, false, flags));
        }
        verifyNoInteractions(toiletRepository);
    }

    @Test
    void missingBulkMetadataMustNotBecomeAnInventedZeroFlag() {
        var south = new BigDecimal("37.50"); var north = new BigDecimal("37.55");
        var west = new BigDecimal("127.00"); var east = new BigDecimal("127.05");
        var toilet = mock(Toilet.class);
        when(toilet.getId()).thenReturn(101L);
        when(toiletRepository.findByLatitudeBetweenAndLongitudeBetween(south, north, west, east))
                .thenReturn(List.of(toilet));
        when(toiletRepository.findFilterFlagsByIds(List.of(101L))).thenReturn(List.of());
        assertThrows(IllegalStateException.class,
                () -> toiletService.getToiletsInBounds(south, north, west, east, 3, false));
        verifyNoInteractions(translationService, displayGroupRepository, openingHoursService);
    }

    @Test
    void filterSourceContainsOnlyCompactPublicIdCoordinatesAndFlags() {
        var row = mock(ToiletFilterPointProjection.class);
        when(row.getId()).thenReturn(101L);
        when(row.getLatitude()).thenReturn(new BigDecimal("37.5"));
        when(row.getLongitude()).thenReturn(new BigDecimal("127.0"));
        when(row.getFilterFlags()).thenReturn(13);
        when(toiletRepository.findPublicFilterPoints()).thenReturn(List.of(row));
        org.junit.jupiter.api.Assertions.assertArrayEquals(new double[]{101, 37.5, 127.0, 13},
                toiletService.getPublicFilterPoints().getFirst());
        verifyNoInteractions(openingHoursService, translationService, displayGroupRepository);
    }

    @Test
    void shouldReturnMappedToiletDetail() {
        Toilet toilet = org.mockito.Mockito.mock(Toilet.class);
        when(toilet.isPubliclyVisible()).thenReturn(true);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getName()).thenReturn("강남역 공중화장실");
        when(toilet.getToiletType()).thenReturn("공중화장실");
        when(toilet.getRoadAddress()).thenReturn("서울특별시 강남구 강남대로 396");
        when(toilet.getLatitude()).thenReturn(new java.math.BigDecimal("37.4979"));
        when(toilet.getLongitude()).thenReturn(new java.math.BigDecimal("127.0276"));
        when(toilet.getMaleToiletCount()).thenReturn(3);
        when(toilet.getFemaleToiletCount()).thenReturn(6);
        when(toilet.getOpenTime()).thenReturn("24시간");
        when(toilet.getHasEmergencyBell()).thenReturn("Y");
        when(toilet.getDataSource()).thenReturn("PUBLIC_DATA");
        when(toiletRepository.findById(101L)).thenReturn(Optional.of(toilet));

        ToiletDetailResponse response = toiletService.getToiletDetail(101L);

        assertEquals(101L, response.id());
        assertEquals("강남역 공중화장실", response.name());
        assertEquals("공중화장실", response.toiletType());
        assertEquals("서울특별시 강남구 강남대로 396", response.roadAddress());
        assertEquals(new java.math.BigDecimal("37.4979"), response.latitude());
        assertEquals(new java.math.BigDecimal("127.0276"), response.longitude());
        assertEquals(3, response.maleToiletCount());
        assertEquals(6, response.femaleToiletCount());
        assertEquals("24시간", response.openTime());
        assertEquals("Y", response.hasEmergencyBell());
        assertEquals("PUBLIC_DATA", response.dataSource());
        verify(toiletRepository).findById(101L);
    }

    @Test
    void shouldExposeCurrentTranslationsOnDetail() {
        Toilet toilet = mock(Toilet.class);
        when(toilet.isPubliclyVisible()).thenReturn(true);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getName()).thenReturn("서울역 화장실");
        when(toiletRepository.findById(101L)).thenReturn(Optional.of(toilet));
        when(translationService.currentTranslations(List.of(101L))).thenReturn(Map.of(
                101L, Map.of("en", translation(101L, "Seoul Station Restroom"))));

        ToiletDetailResponse response = toiletService.getToiletDetail(101L);

        assertEquals("서울역 화장실", response.name());
        assertEquals("Seoul Station Restroom", response.translations().get("en").name());
    }

    @Test
    void shouldThrowNotFoundWhenToiletDoesNotExist() {
        when(toiletRepository.findById(999L)).thenReturn(Optional.empty());

        assertThrows(ToiletNotFoundException.class, () -> toiletService.getToiletDetail(999L));

        verify(toiletRepository).findById(999L);
    }

    @Test
    void privateDetailsUseOnlyCurrentOwnersRowsWithoutRelaxingPublicVisibility() {
        Toilet toilet = mock(Toilet.class);
        when(toilet.getId()).thenReturn(101L);
        when(toilet.getName()).thenReturn("개인 시설");
        when(toiletRepository.findPrivateForOwner(7L, 3L)).thenReturn(List.of(toilet));
        when(toiletRepository.findPrivateForOwner(8L, 3L)).thenReturn(List.of());
        when(toiletRepository.findById(101L)).thenReturn(Optional.of(toilet));
        when(translationService.currentTranslations(List.of(101L))).thenReturn(Map.of(
                101L, Map.of("en", translation(101L, "Private facility"))));

        assertTrue(toiletService.privateToilets(8L, 3L).isEmpty());
        assertThrows(ToiletNotFoundException.class, () -> toiletService.getToiletDetail(101L));
        var owned = toiletService.privateToilets(7L, 3L);
        assertEquals(List.of(101L), owned.stream().map(ToiletDetailResponse::id).toList());
        assertEquals("개인 시설", owned.getFirst().name());
        assertEquals("Private facility", owned.getFirst().translations().get("en").name());
        verify(openingHoursService).find(101L);
    }

    @Test
    void shouldNotExposeHiddenToiletDetail() {
        Toilet toilet = mock(Toilet.class);
        when(toilet.isPubliclyVisible()).thenReturn(false);
        when(toiletRepository.findById(101L)).thenReturn(Optional.of(toilet));
        assertThrows(ToiletNotFoundException.class, () -> toiletService.getToiletDetail(101L));
    }

    private Text translation(long toiletId, String name) {
        return new Text(toiletId, "en", name, "110 Sejong-daero", null, "a".repeat(64),
                "REVIEWED", "MANUAL", "TRANSLATED", "MANUAL", true, 1, null, LocalDateTime.now(), true);
    }
}
