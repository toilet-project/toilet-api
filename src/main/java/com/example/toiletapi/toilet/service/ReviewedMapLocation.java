package com.example.toiletapi.toilet.service;

import com.example.toiletapi.toilet.dto.ToiletMapCellBatch.Marker;
import com.example.toiletapi.toilet.dto.ToiletMapResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;
import java.util.function.ToLongFunction;
import java.util.function.UnaryOperator;

/**
 * The map indexes markers by exact position. Use the shared public point only
 * while both reviewed records are present at their original locations. Counts,
 * filters, detail coordinates and the facilities themselves remain independent.
 */
final class ReviewedMapLocation {
    // 원각사 공중화장실 and 공유누리 원각사 입구 (DJ27Q0938580), same 0.05° cell.
    private static final long FACILITY = 49072L;
    private static final long ENTRANCE = 49093L;
    private static final double LAT = 35.15085;
    private static final double LNG = 126.91591;

    private ReviewedMapLocation() {}

    static List<ToiletMapResponse> markers(List<ToiletMapResponse> rows) {
        return project(rows, ToiletMapResponse::id, ToiletMapResponse::latitude, ToiletMapResponse::longitude,
                m -> new ToiletMapResponse(m.id(), m.name(), m.toiletType(), LAT, LNG, m.displayGroupId(),
                        m.displayGroupName(), m.displayGroupTranslations(), m.translations(), m.filterFlags(), m.filterSchema()));
    }

    static List<Marker> batch(List<Marker> rows) {
        return project(rows, Marker::id, Marker::latitude, Marker::longitude,
                m -> new Marker(m.id(), m.name(), m.toiletType(), LAT, LNG, m.displayGroupId(),
                        m.displayGroupName(), m.displayGroupTranslations(), m.translations(), m.filterFlags(), m.filterSchema()));
    }

    static List<double[]> points(List<double[]> rows) {
        return project(rows, row -> (long) row[0], row -> row[1], row -> row[2],
                row -> new double[] {row[0], LAT, LNG, row[3]});
    }

    private static <T> List<T> project(List<T> rows, ToLongFunction<T> id, ToDoubleFunction<T> latitude,
                                        ToDoubleFunction<T> longitude, UnaryOperator<T> atEntrance) {
        if (rows.size() < 2) return rows;
        int facilityIndex = -1;
        boolean entrancePresent = false;
        for (int i = 0; i < rows.size(); i++) {
            T row = rows.get(i);
            long key = id.applyAsLong(row);
            if (key == FACILITY && latitude.applyAsDouble(row) == 35.1508459
                    && longitude.applyAsDouble(row) == 126.9159115) facilityIndex = i;
            if (key == ENTRANCE && latitude.applyAsDouble(row) == LAT
                    && longitude.applyAsDouble(row) == LNG) entrancePresent = true;
            if (facilityIndex >= 0 && entrancePresent) {
                var result = new ArrayList<>(rows);
                result.set(facilityIndex, atEntrance.apply(rows.get(facilityIndex)));
                return List.copyOf(result);
            }
        }
        return rows;
    }
}
