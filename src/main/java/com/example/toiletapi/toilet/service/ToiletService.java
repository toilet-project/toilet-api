package com.example.toiletapi.toilet.service;

import com.example.toiletapi.toilet.dto.ToiletClusterResponse;
import com.example.toiletapi.toilet.dto.ToiletDetailResponse;
import com.example.toiletapi.toilet.dto.ToiletRegionResponse;
import com.example.toiletapi.toilet.dto.ToiletMapSearchResponse;
import com.example.toiletapi.toilet.dto.ToiletMapResponse;
import com.example.toiletapi.toilet.dto.ToiletMapCellBatch;
import com.example.toiletapi.toilet.dto.OpeningHoursResponse;
import com.example.toiletapi.toilet.dto.ToiletTranslationResponse;
import com.example.toiletapi.global.exception.ToiletNotFoundException;
import com.example.toiletapi.quality.repository.ToiletDisplayGroupRepository;
import com.example.toiletapi.toilet.openinghours.OpeningHoursService;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.repository.ToiletFilterPointProjection;
import com.example.toiletapi.toilet.repository.ToiletMarkerProjection;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 화장실 조회 비즈니스 로직을 제공합니다.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ToiletService {

    private static final int MIN_KAKAO_MAP_LEVEL = 1;
    private static final int MAX_KAKAO_MAP_LEVEL = 14;
    private static final int CLUSTER_MIN_ZOOM_LEVEL = 10;
    private static final BigDecimal MAP_CELL_SIZE = new BigDecimal("0.05");
    private static final BigDecimal MAX_CELL_SPAN = MAP_CELL_SIZE.multiply(BigDecimal.valueOf(4));
    private static final int MAX_NAMED_CELLS = 6;

    private final ToiletRepository toiletRepository;
    private final ToiletDisplayGroupRepository displayGroupRepository;
    private final OpeningHoursService openingHoursService;
    private final ToiletTranslationService translationService;

    /**
     * 지도 화면의 경계 안에 있는 화장실 마커 정보를 조회합니다.
     *
     * @param southLat 최남단 위도
     * @param northLat 최북단 위도
     * @param westLng 최서단 경도
     * @param eastLng 최동단 경도
     * @return 지도 영역 안의 화장실 목록
     */
    public ToiletMapSearchResponse getToiletsInBounds(
            BigDecimal southLat,
            BigDecimal northLat,
            BigDecimal westLng,
            BigDecimal eastLng,
            Integer zoom,
            boolean includeList
    ) {
        return getToiletsInBounds(southLat, northLat, westLng, eastLng, zoom, includeList, false);
    }

    public ToiletMapSearchResponse getToiletsInBounds(
            BigDecimal southLat,
            BigDecimal northLat,
            BigDecimal westLng,
            BigDecimal eastLng,
            Integer zoom,
            boolean includeList,
            boolean open24h
    ) {
        return getToiletsInBounds(southLat, northLat, westLng, eastLng, zoom, includeList, open24h, 0);
    }

    public ToiletMapSearchResponse getToiletsInBounds(
            BigDecimal southLat, BigDecimal northLat, BigDecimal westLng, BigDecimal eastLng,
            Integer zoom, boolean includeList, boolean open24h, int filterFlags
    ) {
        if (filterFlags < 0 || filterFlags > 127) {
            throw new IllegalArgumentException("지도 필터 값은 0부터 127 사이여야 합니다.");
        }
        int requiredFlags = filterFlags | (open24h ? 1 : 0);
        int mapLevel = normalizeMapLevel(zoom);
        validateBounds(southLat, northLat, westLng, eastLng, mapLevel);

        if (mapLevel >= CLUSTER_MIN_ZOOM_LEVEL && !includeList) {
            var projections = requiredFlags > 1
                    ? toiletRepository.findFilteredClustersByBounds(southLat, northLat, westLng, eastLng,
                            resolveGridSize(mapLevel), requiredFlags)
                    : requiredFlags == 1
                    ? toiletRepository.findOpen24hClustersByBounds(southLat, northLat, westLng, eastLng,
                            resolveGridSize(mapLevel))
                    : toiletRepository.findClustersByBounds(southLat, northLat, westLng, eastLng,
                            resolveGridSize(mapLevel));
            List<ToiletClusterResponse> clusters = projections
                    .stream()
                    .map(ToiletClusterResponse::from)
                    .toList();

            return ToiletMapSearchResponse.clusters(mapLevel, clusters);
        }

        var toilets = requiredFlags > 1
                ? toiletRepository.findFilteredByBounds(southLat, northLat, westLng, eastLng, requiredFlags)
                : requiredFlags == 1
                ? toiletRepository.findOpen24hByBounds(southLat, northLat, westLng, eastLng)
                : toiletRepository.findByLatitudeBetweenAndLongitudeBetween(southLat, northLat, westLng, eastLng);
        var toiletIds = toilets.stream().map(toilet -> toilet.getId()).toList();
        var flags = toiletIds.isEmpty() ? Map.<Long, Integer>of()
                : toiletRepository.findFilterFlagsByIds(toiletIds).stream().collect(java.util.stream.Collectors.toMap(
                        row -> row.getId(), row -> row.getFilterFlags()));
        if (!flags.keySet().containsAll(toiletIds)) {
            // Missing metadata is not proof that a facility lacks an amenity. Never publish/cache guessed zeros.
            throw new IllegalStateException("지도 필터 정보가 완전하지 않습니다. 다시 조회해 주세요.");
        }
        var displayGroups = displayGroupRepository.assignmentsFor(toiletIds);
        var translations = translationService.currentTranslations(toiletIds);
        List<ToiletMapResponse> markers = toilets
                .stream()
                .map(toilet -> {
                    var assignment = displayGroups.get(toilet.getId());
                    return ToiletMapResponse.from(
                            toilet,
                            assignment == null ? null : assignment.groupId(),
                            assignment == null ? null : assignment.displayName(),
                            assignment == null ? Map.of() : assignment.translations(),
                            responseTranslations(translations.get(toilet.getId())),
                            flags.get(toilet.getId())
                    );
                })
                .toList();

        return ToiletMapSearchResponse.markers(mapLevel, ReviewedMapLocation.markers(markers));
    }

    /** Compact marker read used only on a shared, fixed map cell cache miss. */
    public ToiletMapSearchResponse getMapCellMarkers(
            BigDecimal southLat, BigDecimal northLat, BigDecimal westLng, BigDecimal eastLng
    ) {
        validateBounds(southLat, northLat, westLng, eastLng, 8);
        if (southLat.compareTo(new BigDecimal("32")) < 0 || northLat.compareTo(new BigDecimal("40")) > 0
                || westLng.compareTo(new BigDecimal("124")) < 0 || eastLng.compareTo(new BigDecimal("132")) > 0
                || northLat.subtract(southLat).compareTo(MAP_CELL_SIZE) > 0
                || eastLng.subtract(westLng).compareTo(MAP_CELL_SIZE) > 0) {
            throw new IllegalArgumentException("지도 셀 영역이 허용 범위를 벗어났습니다.");
        }
        var markers = readCellMarkers(southLat, northLat, westLng, eastLng, (row, assignment, names) -> {
            var translations = names.entrySet().stream()
                    .collect(java.util.stream.Collectors.toUnmodifiableMap(
                            Map.Entry::getKey,
                            entry -> new ToiletTranslationResponse(entry.getValue(), null, null)));
            return new ToiletMapResponse(row.getId(), row.getName(), row.getToiletType(),
                    row.getLatitude().doubleValue(), row.getLongitude().doubleValue(),
                    assignment == null ? null : assignment.groupId(),
                    assignment == null ? null : assignment.displayName(),
                    assignment == null ? Map.of() : assignment.translations(), translations, row.getFilterFlags());
        });
        return ToiletMapSearchResponse.markers(8, ReviewedMapLocation.markers(markers));
    }

    public ToiletMapCellBatch getMapCellBatch(
            BigDecimal southLat, BigDecimal northLat, BigDecimal westLng, BigDecimal eastLng
    ) {
        int count = cellCount(southLat, northLat, westLng, eastLng);
        if (count > MAX_NAMED_CELLS) {
            throw new IllegalArgumentException("이름이 포함된 지도 마커는 한 번에 최대 6칸까지 조회할 수 있습니다.");
        }
        var markers = readCellMarkers(southLat, northLat, westLng, eastLng, (row, group, names) -> {
            var translations = names.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                    Map.Entry::getKey, entry -> new ToiletMapCellBatch.Translation(entry.getValue())));
            return new ToiletMapCellBatch.Marker(row.getId(), row.getName(), row.getToiletType(),
                    row.getLatitude().doubleValue(), row.getLongitude().doubleValue(),
                    group == null ? null : group.groupId(), group == null ? null : group.displayName(),
                    group == null ? Map.of() : group.translations(), translations, row.getFilterFlags(), 3);
        });
        return ToiletMapCellBatch.of(ReviewedMapLocation.batch(markers));
    }

    @FunctionalInterface
    private interface MarkerMapper<T> {
        T map(ToiletMarkerProjection row, ToiletDisplayGroupRepository.Assignment group, Map<String, String> names);
    }

    private <T> List<T> readCellMarkers(BigDecimal southLat, BigDecimal northLat, BigDecimal westLng,
                                       BigDecimal eastLng, MarkerMapper<T> mapper) {
        var rows = toiletRepository.findMarkerRowsByBounds(southLat, northLat, westLng, eastLng);
        var ids = rows.stream().map(ToiletMarkerProjection::getId).toList();
        var groups = displayGroupRepository.assignmentsFor(ids);
        var names = translationService.currentMarkerNames(ids);
        return rows.stream().map(row -> mapper.map(row, groups.get(row.getId()),
                names.getOrDefault(row.getId(), Map.of()))).toList();
    }

    /** Up to four complete cells per axis, including points on shared boundaries. */
    public List<double[]> getMapCellPoints(
            BigDecimal southLat, BigDecimal northLat, BigDecimal westLng, BigDecimal eastLng
    ) {
        cellCount(southLat, northLat, westLng, eastLng);
        return filterPoints(toiletRepository.findMapCellPoints(southLat, northLat, westLng, eastLng));
    }

    private static int cellCount(BigDecimal southLat, BigDecimal northLat, BigDecimal westLng, BigDecimal eastLng) {
        if (!validCellSpan(southLat, northLat, 32, 40) || !validCellSpan(westLng, eastLng, 124, 132)) {
            throw new IllegalArgumentException("지도 좌표는 0.05도 격자에 맞춰 가로와 세로 각각 1~4칸까지 조회할 수 있습니다.");
        }
        return northLat.subtract(southLat).divide(MAP_CELL_SIZE).intValueExact()
                * eastLng.subtract(westLng).divide(MAP_CELL_SIZE).intValueExact();
    }

    private static boolean validCellSpan(BigDecimal start, BigDecimal end, int lower, int upper) {
        return start.compareTo(BigDecimal.valueOf(lower)) >= 0 && end.compareTo(BigDecimal.valueOf(upper)) <= 0
                && start.compareTo(end) < 0 && end.subtract(start).compareTo(MAX_CELL_SPAN) <= 0
                && start.remainder(MAP_CELL_SIZE).signum() == 0 && end.remainder(MAP_CELL_SIZE).signum() == 0;
    }

    /** A compact, unlocalized source for the shared edge cluster snapshot. */
    public List<double[]> getPublicClusterPoints() {
        return toiletRepository.findPublicClusterPoints().stream()
                .map(row -> new double[] { row.getLatitude().doubleValue(), row.getLongitude().doubleValue() })
                .toList();
    }

    /** Versioned compact public metadata; liked IDs and member data never enter the shared snapshot. */
    public List<double[]> getPublicFilterPoints() {
        return filterPoints(toiletRepository.findPublicFilterPoints());
    }

    private static List<double[]> filterPoints(List<ToiletFilterPointProjection> points) {
        var projected = points.stream()
                .map(row -> new double[] { row.getId(), row.getLatitude().doubleValue(),
                        row.getLongitude().doubleValue(), row.getFilterFlags() })
                .toList();
        return ReviewedMapLocation.points(projected);
    }

    /**
     * 화장실 식별자로 상세 정보를 조회합니다.
     *
     * @param toiletId 화장실 식별자
     * @return 화장실 상세 정보
     */
    public ToiletDetailResponse getToiletDetail(Long toiletId) {
        var toilet = toiletRepository.findById(toiletId)
                .filter(Toilet::isPubliclyVisible)
                .orElseThrow(() -> new ToiletNotFoundException(toiletId));
        return detail(toilet, toiletId, responseTranslations(
                translationService.currentTranslations(List.of(toiletId)).get(toiletId)));
    }

    public List<ToiletDetailResponse> privateToilets(long userId, long authVersion) {
        var toilets = toiletRepository.findPrivateForOwner(userId, authVersion);
        if (toilets.isEmpty()) return List.of();
        var translations = translationService.currentTranslations(toilets.stream().map(Toilet::getId).toList());
        return toilets.stream().map(toilet -> detail(toilet, toilet.getId(),
                responseTranslations(translations.get(toilet.getId())))).toList();
    }

    private ToiletDetailResponse detail(Toilet toilet, long toiletId, Map<String, ToiletTranslationResponse> translations) {
        return ToiletDetailResponse.from(toilet,
                toiletRepository.findCurrentRegion(toiletId).map(ToiletRegionResponse::from).orElse(null),
                openingHoursService.find(toiletId).map(OpeningHoursResponse::from).orElse(null),
                translations);
    }

    private Map<String, ToiletTranslationResponse> responseTranslations(
            Map<String, com.example.toiletapi.toilet.translation.ToiletTranslationModels.Text> translations
    ) {
        if (translations == null || translations.isEmpty()) return Map.of();
        return translations.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                Map.Entry::getKey,
                entry -> ToiletTranslationResponse.from(entry.getValue())
        ));
    }

    private void validateBounds(
            BigDecimal southLat,
            BigDecimal northLat,
            BigDecimal westLng,
            BigDecimal eastLng,
            int zoom
    ) {
        if (southLat.compareTo(northLat) > 0 || westLng.compareTo(eastLng) > 0) {
            throw new IllegalArgumentException("지도 영역의 남서쪽 좌표는 북동쪽 좌표보다 작아야 합니다.");
        }

        if (zoom < MIN_KAKAO_MAP_LEVEL || zoom > MAX_KAKAO_MAP_LEVEL) {
            throw new IllegalArgumentException("카카오맵 레벨은 1부터 14 사이여야 합니다.");
        }
    }

    private int normalizeMapLevel(Integer zoom) {
        return zoom == null ? MIN_KAKAO_MAP_LEVEL : zoom;
    }

    private BigDecimal resolveGridSize(int zoom) {
        return switch (zoom) {
            case 10 -> new BigDecimal("0.01");
            case 11 -> new BigDecimal("0.02");
            case 12 -> new BigDecimal("0.05");
            case 13 -> new BigDecimal("0.10");
            default -> new BigDecimal("0.20");
        };
    }
}
