package com.example.toiletapi.toilet.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.toiletapi.quality.repository.ToiletDisplayGroupRepository;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.openinghours.OpeningHoursService;
import com.example.toiletapi.toilet.repository.ToiletFilterPointProjection;
import com.example.toiletapi.toilet.repository.ToiletMarkerProjection;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ReviewedMapLocationTest {
    private static final BigDecimal SOUTH = new BigDecimal("35.15"), NORTH = new BigDecimal("35.20");
    private static final BigDecimal WEST = new BigDecimal("126.90"), EAST = new BigDecimal("126.95");
    private record Row(Long getId, String getName, BigDecimal getLatitude, BigDecimal getLongitude,
                       int getFilterFlags) implements ToiletMarkerProjection, ToiletFilterPointProjection {
        public String getToiletType() { return "공중화장실"; }
        Toilet entity() {
            var t = mock(Toilet.class);
            when(t.getId()).thenReturn(getId);
            when(t.getName()).thenReturn(getName);
            when(t.getLatitude()).thenReturn(getLatitude);
            when(t.getLongitude()).thenReturn(getLongitude);
            when(t.isPubliclyVisible()).thenReturn(true);
            return t;
        }
    }
    private static final Row FACILITY = new Row(49072L, "원각사 공중화장실",
            new BigDecimal("35.1508459"), new BigDecimal("126.9159115"), 15);
    private static final Row ENTRANCE = new Row(49093L, "원각사 입구",
            new BigDecimal("35.1508500"), new BigDecimal("126.9159100"), 9);
    private final ToiletRepository db = mock(ToiletRepository.class);
    private final ToiletTranslationService translations = mock(ToiletTranslationService.class);
    private final ToiletService service = new ToiletService(db, mock(ToiletDisplayGroupRepository.class),
            mock(OpeningHoursService.class), translations);

    @Test void boundsKeepBothFacilitiesWithoutMovingDetailsOrIncludedOnlyByFilter() {
        var a = FACILITY.entity();
        var b = ENTRANCE.entity();
        when(db.findByLatitudeBetweenAndLongitudeBetween(SOUTH, NORTH, WEST, EAST)).thenReturn(List.of(a, b));
        when(db.findFilteredByBounds(SOUTH, NORTH, WEST, EAST, 2)).thenReturn(List.of(a));
        when(db.findFilterFlagsByIds(List.of(49072L, 49093L))).thenReturn(List.of(FACILITY, ENTRANCE));
        when(db.findFilterFlagsByIds(List.of(49072L))).thenReturn(List.of(FACILITY));
        when(db.findById(49072L)).thenReturn(Optional.of(a));
        var result = service.getToiletsInBounds(SOUTH, NORTH, WEST, EAST, 2, true);
        assertEquals(2, result.meta().totalCount());
        var rows = result.toilets();
        assertEquals(49072L, rows.getFirst().id());
        assertEquals(49093L, rows.getLast().id());
        assertEquals(15, rows.getFirst().filterFlags());
        assertEquals(9, rows.getLast().filterFlags());
        assertEquals(rows.getLast().latitude(), rows.getFirst().latitude());
        assertEquals(rows.getLast().longitude(), rows.getFirst().longitude());
        assertEquals(FACILITY.getLatitude, service.getToiletDetail(49072L).latitude());
        var filtered = service.getToiletsInBounds(SOUTH, NORTH, WEST, EAST, 2, true, false, 2);
        assertEquals(1, filtered.toilets().size());
        assertEquals(FACILITY.getLongitude.doubleValue(), filtered.toilets().getFirst().longitude());
    }

    @Test void sharedCellBatchAndCompactPointsAgreeWithNamedMarkersInEitherOrder() {
        for (var row : List.of(FACILITY, ENTRANCE)) {
            assertTrue(row.getLatitude.compareTo(SOUTH) > 0 && row.getLatitude.compareTo(NORTH) < 0);
            assertTrue(row.getLongitude.compareTo(WEST) > 0 && row.getLongitude.compareTo(EAST) < 0);
        }
        when(db.findMarkerRowsByBounds(SOUTH, NORTH, WEST, EAST)).thenReturn(List.of(ENTRANCE, FACILITY));
        when(translations.currentMarkerNames(List.of(49093L, 49072L))).thenReturn(Map.of(49072L, Map.of("en", "Wongaksa")));
        when(db.findMapCellPoints(SOUTH, NORTH, WEST, EAST)).thenReturn(List.of(FACILITY, ENTRANCE));
        when(db.findPublicFilterPoints()).thenReturn(List.of(FACILITY, ENTRANCE));
        var markers = service.getMapCellMarkers(SOUTH, NORTH, WEST, EAST).toilets();
        var batch = service.getMapCellBatch(SOUTH, NORTH, WEST, EAST).toilets();
        assertEquals(35.15085, markers.getLast().latitude());
        assertEquals(126.91591, markers.getLast().longitude());
        assertEquals(markers.getFirst().latitude(), batch.getLast().latitude());
        assertEquals(markers.getFirst().longitude(), batch.getLast().longitude());
        assertEquals("Wongaksa", batch.getLast().translations().get("en").name());
        assertEquals(15, batch.getLast().filterFlags());
        for (var points : List.of(service.getMapCellPoints(SOUTH, NORTH, WEST, EAST), service.getPublicFilterPoints())) {
            assertArrayEquals(new double[] {49072, 35.15085, 126.91591, 15}, points.getFirst());
            assertArrayEquals(new double[] {49093, 35.15085, 126.91591, 9}, points.getLast());
        }
    }

    @Test void changedPositionsOrOtherIdsDoNotTriggerDistanceGrouping() {
        double[] a = {49072, 35.1508459, 126.9159115, 1};
        double[] b = {49093, 35.15085, 126.91591, 2};
        double[] other = {1234, 35.1508499, 126.9159099, 4};
        assertSame(a, ReviewedMapLocation.points(List.of(a, other)).getFirst());
        assertSame(other, ReviewedMapLocation.points(List.of(a, b, other)).getLast());
        b[2] += 0.0000001;
        assertSame(a, ReviewedMapLocation.points(List.of(a, b)).getFirst());
        assertEquals(35.1508459, a[1]);
    }
}
