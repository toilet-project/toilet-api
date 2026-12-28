package com.example.toiletapi.toilet.controller;

import com.example.toiletapi.toilet.dto.ToiletMapSearchResponse;
import com.example.toiletapi.toilet.dto.ToiletMapCellBatch;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.service.ToiletService;
import com.example.toiletapi.toilet.service.MapClusterSourceAuth;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 화장실 REST API를 제공합니다.
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/toilets")
public class ToiletController {

    private final ToiletService toiletService;
    private final MapClusterSourceAuth mapClusterSourceAuth;

    /**
     * 현재 지도 화면 영역 안의 화장실 기본 정보를 반환합니다.
     *
     * @param southLat 최남단 위도
     * @param northLat 최북단 위도
     * @param westLng 최서단 경도
     * @param eastLng 최동단 경도
     * @param zoom 카카오맵 줌 레벨
     * @param filterFlags 0..127, 선택한 모든 조건을 만족하는 공개 시설만 반환
     * @return 지도 마커용 화장실 목록
     */
    @GetMapping
    public ToiletMapSearchResponse getToiletsInBounds(
            @RequestParam BigDecimal southLat,
            @RequestParam BigDecimal northLat,
            @RequestParam BigDecimal westLng,
            @RequestParam BigDecimal eastLng,
            @RequestParam(required = false) Integer zoom,
            @RequestParam(defaultValue = "false") boolean includeList,
            @RequestParam(defaultValue = "false") boolean open24h,
            @RequestParam(defaultValue = "0") int filterFlags
    ) {
        if (filterFlags != 0) {
            return toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng, zoom,
                    includeList, open24h, filterFlags);
        }
        return toiletService.getToiletsInBounds(southLat, northLat, westLng, eastLng, zoom, includeList, open24h);
    }

    @GetMapping(value = "/map-cell", params = "batch=true")
    public ToiletMapCellBatch getMapCellBatch(
            @RequestParam BigDecimal southLat,
            @RequestParam BigDecimal northLat,
            @RequestParam BigDecimal westLng,
            @RequestParam BigDecimal eastLng
    ) {
        return toiletService.getMapCellBatch(southLat, northLat, westLng, eastLng);
    }

    @GetMapping("/map-cell")
    public ToiletMapSearchResponse getMapCellMarkers(
            @RequestParam BigDecimal southLat,
            @RequestParam BigDecimal northLat,
            @RequestParam BigDecimal westLng,
            @RequestParam BigDecimal eastLng
    ) {
        return toiletService.getMapCellMarkers(southLat, northLat, westLng, eastLng);
    }

    /** Public marker tuples [id, latitude, longitude, filterFlags] for a bounded rectangle. */
    @GetMapping("/map-cell-points")
    public ResponseEntity<List<double[]>> getMapCellPoints(
            @RequestParam BigDecimal southLat,
            @RequestParam BigDecimal northLat,
            @RequestParam BigDecimal westLng,
            @RequestParam BigDecimal eastLng
    ) {
        var points = toiletService.getMapCellPoints(southLat, northLat, westLng, eastLng);
        return ResponseEntity.ok().header("X-Map-Filter-Schema", "3")
                .header("X-Map-Point-Count", Integer.toString(points.size()))
                .header("Cache-Control", "no-store")
                .body(points);
    }

    /** Public coordinates only; the WEB Worker caches this response before serving cluster requests. */
    @GetMapping("/map-cluster-points")
    public List<double[]> getMapClusterPoints(
            @RequestHeader(value = "X-Map-Cluster-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Map-Cluster-Signature", required = false) String signature) {
        mapClusterSourceAuth.requireValid(timestamp, signature);
        return toiletService.getPublicClusterPoints();
    }

    /** Authenticated whole-catalog public metadata read for one shared, filter-independent edge snapshot. */
    @GetMapping("/map-filter-points")
    public ResponseEntity<List<double[]>> getMapFilterPoints(
            @RequestHeader(value = "X-Map-Cluster-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Map-Cluster-Signature", required = false) String signature) {
        mapClusterSourceAuth.requireValidFilterPoints(timestamp, signature);
        return ResponseEntity.ok().header("X-Map-Filter-Schema", "3").body(toiletService.getPublicFilterPoints());
    }

    /**
     * 특정 화장실의 상세 정보를 반환합니다.
     *
     * @param toiletId 화장실 식별자
     * @return 화장실 상세 정보
     */
    @GetMapping("/{toiletId}")
    public ToiletDetailResponse getToiletDetail(@PathVariable Long toiletId) {
        return toiletService.getToiletDetail(toiletId);
    }
}
