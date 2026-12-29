package com.example.toiletapi.report.service;

import com.example.toiletapi.auth.model.AuditAction;
import com.example.toiletapi.auth.model.UserStatus;
import com.example.toiletapi.auth.repository.AppUserRepository;
import com.example.toiletapi.auth.service.AuditLogService;
import com.example.toiletapi.notification.service.UserNotificationService;
import com.example.toiletapi.geocoding.CoordinateAddress;
import com.example.toiletapi.geocoding.CoordinateAddressResolver;
import com.example.toiletapi.report.dto.*;
import com.example.toiletapi.report.model.*;
import com.example.toiletapi.report.repository.*;
import com.example.toiletapi.toilet.model.Toilet;
import com.example.toiletapi.toilet.repository.ToiletRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.openinghours.OpeningHoursService;
import java.math.BigDecimal; import java.nio.charset.StandardCharsets; import java.security.MessageDigest; import java.time.LocalDate; import java.time.LocalDateTime; import java.util.*;
import lombok.RequiredArgsConstructor; import org.springframework.stereotype.Service; import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.Page; import org.springframework.data.domain.PageRequest; import org.springframework.data.domain.Pageable; import org.springframework.data.domain.Sort;

@Service @RequiredArgsConstructor @Transactional
public class ToiletReportService {
    private final ToiletReportRepository reportRepository; private final CoordinateRevisionRepository revisionRepository;
    private final ToiletRepository toiletRepository; private final AppUserRepository userRepository; private final AuditLogService auditLogService;
    private final UserNotificationService notificationService;
    private final CoordinateAddressResolver addressResolver;
    private final ToiletTranslationService translations;
    private final OpeningHoursService openingHours;
    /** No facility/cache mutations on public submission. Idempotency survives review completion. */
    public ToiletReportResponse submitQuick(Long userId, String guestId, String requestId, QuickToiletReportRequest request) {
        if (request == null || request.reportType() == null || !Set.of("FACILITY_MISSING", "TEMPORARILY_CLOSED", "COORDINATE_CORRECTION", "NEW_FACILITY").contains(request.reportType()))
            throw new IllegalArgumentException("지원하지 않는 제보 유형입니다.");
        requireUuid(requestId);
        if (userId == null) requireUuid(guestId);
        else userRepository.findById(userId).orElseThrow(() -> new IllegalArgumentException("사용자 정보를 찾을 수 없습니다."));
        boolean isNew = "NEW_FACILITY".equals(request.reportType());
        if (!isNew && request.facilityInfo() != null) throw new IllegalArgumentException("신규 제보만 기본 정보를 입력할 수 있습니다.");
        String reason = clean(request.reason(), 500), name = clean(request.name(), 100), address = clean(request.roadAddress(), 255);
        if (isNew && (request.toiletId() != null || name.isBlank())) throw new IllegalArgumentException("신규 화장실 이름을 입력해 주세요.");
        if (!isNew && (request.toiletId() == null || request.toiletId() <= 0)) throw new IllegalArgumentException("대상 화장실을 선택해 주세요.");
        if (isNew || "COORDINATE_CORRECTION".equals(request.reportType())) {
            CoordinateAddressResolver.validateCoordinates(request.latitude(), request.longitude());
            if (request.latitude().doubleValue() < 32 || request.latitude().doubleValue() > 39.5
                    || request.longitude().doubleValue() < 124 || request.longitude().doubleValue() > 132)
                throw new IllegalArgumentException("대한민국 내 위치를 선택해 주세요.");
        }
        String actor = userId == null ? "guest:" + guestId : "member:" + userId;
        String key = hash(actor + ":" + requestId);
        NewFacilityInfo facilityInfo = isNew && request.facilityInfo() != null
                ? request.facilityInfo().validated(name) : null;
        if (facilityInfo != null && !name.equals(facilityInfo.name()))
            throw new IllegalArgumentException("제보 이름과 기본 정보의 이름이 일치해야 합니다.");
        String fingerprint = hash(request.fingerprintInput());
        Optional<ToiletReport> existing = reportRepository.findBySubmissionKey(key);
        if (existing.isPresent()) {
            if (!fingerprint.equals(existing.get().getSubmissionFingerprint())) throw new IllegalArgumentException("접수 요청이 변경되었습니다. 새 제보를 시작해 주세요.");
            return reporterResponses(List.of(existing.get())).getFirst();
        }
        Toilet toilet = isNew ? null : toiletRepository.findById(request.toiletId())
                .filter(Toilet::isPubliclyVisible).orElseThrow(() -> new IllegalArgumentException("대상 화장실을 찾을 수 없습니다."));
        String activeKey = hash(actor + ":" + request.reportType() + ":" + (isNew ? name + ":" + request.latitude() + ":" + request.longitude() : request.toiletId()));
        if (reportRepository.existsByActiveRequestKey(activeKey)) throw new IllegalArgumentException("이미 처리 대기 중인 같은 유형의 제보가 있습니다.");
        boolean observation = Set.of("FACILITY_MISSING", "TEMPORARILY_CLOSED").contains(request.reportType());
        ToiletReport report = ToiletReport.quick(request.toiletId(), userId, request.reportType(), isNew ? name : toilet.getName(),
                observation ? toilet.getLatitude() : request.latitude(), observation ? toilet.getLongitude() : request.longitude(),
                observation ? toilet.getRoadAddress() : address, observation ? toilet.getOpenTime() : null,
                reason, activeKey, key, fingerprint);
        if (observation) report.captureObservationDetails(toilet.getOpenTimeDetail(), toilet.getJibunAddress());
        if (facilityInfo != null) report.captureNewFacilityInfo(facilityInfo);
        return response(reportRepository.save(report), report.getProposedName());
    }
    private static void requireUuid(String value) {
        if (value == null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw new IllegalArgumentException("유효한 접수 식별자가 필요합니다.");
    }
    private static String clean(String value, int maximum) {
        String result = value == null ? "" : value.trim();
        if (result.length() > maximum || result.codePoints().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t'))
            throw new IllegalArgumentException("입력 내용을 확인해 주세요.");
        return result;
    }
    public ToiletReportResponse submit(Long userId, CreateToiletReportRequest request) {
        validateRequest(request);
        Toilet toilet = toiletRepository.findById(request.toiletId()).filter(Toilet::isPubliclyVisible)
                .orElseThrow(() -> new IllegalArgumentException("대상 화장실을 찾을 수 없습니다."));
        userRepository.findById(userId).orElseThrow(() -> new IllegalArgumentException("사용자 정보를 찾을 수 없습니다."));
        String activeKey = hash(request.toiletId() + ":" + userId + ":" + request.reportType());
        if (reportRepository.existsByActiveRequestKey(activeKey)) throw new IllegalArgumentException("이미 처리 대기 중인 같은 유형의 제보가 있습니다.");
        ToiletReport report;
        if ("COORDINATE_CORRECTION".equals(request.reportType())) {
            CoordinateAddress address = addressResolver.resolve(request.latitude(), request.longitude());
            report = ToiletReport.createCoordinateCorrection(request.toiletId(), userId, address.latitude(), address.longitude(),
                    address.roadAddress(), address.jibunAddress(), request.reason().trim(), activeKey);
        } else {
            report = ToiletReport.createOpenTimeCorrection(request.toiletId(), userId, request.openTime().trim(), request.reason().trim(), activeKey);
        }
        return response(reportRepository.save(report), toilet.getName());
    }
    @Transactional(readOnly = true) public List<ToiletReportResponse> mine(Long userId) { return reporterResponses(reportRepository.findByReporterUserIdOrderByCreatedAtDesc(userId)); }
    @Transactional(readOnly = true)
    public MyToiletReportPageResponse minePage(Long userId, ReportStatus status, LocalDate from, LocalDate to, int page, int size) {
        if (userId == null || userId <= 0) throw new IllegalArgumentException("유효하지 않은 사용자입니다.");
        if (page < 0 || size < 1 || size > 50 || (long) page * size > Integer.MAX_VALUE)
            throw new IllegalArgumentException("조회 페이지와 개수를 확인해 주세요.");
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("조회 시작일은 종료일보다 늦을 수 없습니다.");
        LocalDateTime fromAt = from == null ? null : from.atStartOfDay();
        LocalDateTime toAt = to == null ? null : to.plusDays(1).atStartOfDay();
        Map<String, Long> counts = new LinkedHashMap<>();
        for (ReportStatus value : ReportStatus.values()) counts.put(value.name(), 0L);
        for (ReportStatusCount value : reportRepository.countOwnerHistory(userId, fromAt, toAt))
            counts.put(value.status().name(), value.count());
        long all = counts.values().stream().mapToLong(Long::longValue).sum();
        counts.put("ALL", all);
        long total = status == null ? all : counts.get(status.name());
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        List<ToiletReport> reports = reportRepository.findOwnerHistory(userId, status, fromAt, toAt, pageable);
        return new MyToiletReportPageResponse(reporterResponses(reports), page, size, total,
                pageable.getOffset() + reports.size() < total, Map.copyOf(counts));
    }
    @Transactional(readOnly = true)
    public ToiletReportResponse mineDetail(Long userId, Long reportId) {
        if (userId == null || userId <= 0) throw new IllegalArgumentException("유효하지 않은 사용자입니다.");
        ToiletReport report = reportRepository.findByIdAndReporterUserId(reportId, userId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "제보를 찾을 수 없습니다."));
        return reporterResponses(List.of(report)).getFirst();
    }
    @Transactional(readOnly = true) public List<ToiletReportResponse> pending() { return responses(reportRepository.findByStatusOrderByCreatedAtAsc(ReportStatus.PENDING)); }
    @Transactional(readOnly = true) public ToiletReportDashboardResponse pendingDashboard() {
        List<ToiletReport> recentReports = reportRepository.findTop5ByStatusOrderByCreatedAtAsc(ReportStatus.PENDING);
        return new ToiletReportDashboardResponse(reportRepository.countByStatus(ReportStatus.PENDING), listItems(recentReports));
    }
    @Transactional(readOnly = true) public ToiletReportPageResponse pendingPage(String keyword, int page, int size) {
        int safePage = Math.max(page, 0); int safeSize = Math.min(Math.max(size, 1), 100);
        Pageable pageable = PageRequest.of(safePage, safeSize);
        Page<ToiletReport> reports = reportRepository.findPendingByToiletName(ReportStatus.PENDING, keyword == null ? "" : keyword.trim(), pageable);
        Map<Long, String> toiletNames = toiletNames(reports.getContent());
        return ToiletReportPageResponse.from(reports.map(report -> ToiletReportListItem.from(report, toiletNames.get(report.getToiletId()))));
    }
    @Transactional(readOnly = true) public ToiletReportPageResponse searchPage(ReportStatus status, String keyword, LocalDate from, LocalDate to, String sort, int page, int size) {
        if (from != null && to != null && from.isAfter(to)) throw new IllegalArgumentException("조회 시작일은 종료일보다 늦을 수 없습니다.");
        int safePage = Math.max(page, 0); int safeSize = Math.min(Math.max(size, 1), 100);
        Sort.Direction direction = "NEWEST".equalsIgnoreCase(sort) ? Sort.Direction.DESC : Sort.Direction.ASC;
        Pageable pageable = PageRequest.of(safePage, safeSize, Sort.by(direction, "createdAt"));
        LocalDateTime fromAt = from == null ? null : from.atStartOfDay();
        LocalDateTime toAt = to == null ? null : to.plusDays(1).atStartOfDay();
        Page<ToiletReport> reports = reportRepository.findByFilters(status, keyword == null ? "" : keyword.trim(), fromAt, toAt, pageable);
        Map<Long, String> toiletNames = toiletNames(reports.getContent());
        return ToiletReportPageResponse.from(reports.map(report -> ToiletReportListItem.from(report, toiletNames.get(report.getToiletId()))));
    }
    @Transactional(readOnly = true) public ToiletReportDetailResponse pendingDetail(Long reportId) {
        ToiletReport report = reportRepository.findById(reportId).orElseThrow(() -> new IllegalArgumentException("제보를 찾을 수 없습니다."));
        Toilet toilet = report.getToiletId() == null ? null : toiletRepository.findById(report.getToiletId()).orElseThrow(() -> new IllegalArgumentException("대상 화장실을 찾을 수 없습니다."));
        return ToiletReportDetailResponse.from(response(report, toilet == null ? report.getProposedName() : toilet.getName()), toilet, reporterDisplayName(report));
    }
    // Resolve on the admin detail read only: do not snapshot names into retained reports.
    private String reporterDisplayName(ToiletReport report) {
        if ("GUEST".equals(report.getReporterKind())) return "비회원";
        if (report.getReporterUserId() == null) return "탈퇴한 사용자";
        return userRepository.findById(report.getReporterUserId()).map(user -> {
            if (user.getStatus() == UserStatus.WITHDRAWN) return "탈퇴한 사용자";
            String name = user.getDisplayName();
            return name == null || name.isBlank() ? "급똥 사용자" : name;
        }).orElse("작성자 정보 없음");
    }
    public ToiletReportResponse approve(Long adminId, Long reportId, ReviewToiletReportRequest request) {
        ToiletReport report = reportRepository.findByIdForUpdate(reportId).orElseThrow(() -> new IllegalArgumentException("제보를 찾을 수 없습니다."));
        if (report.getStatus() != ReportStatus.PENDING) throw new IllegalArgumentException("대기 중인 제보만 처리할 수 있습니다.");
        boolean isNew = "NEW_FACILITY".equals(report.getReportType());
        if (!isNew && request != null && request.confirmedFacilityInfo() != null)
            throw new IllegalArgumentException("신규 제보만 기본 정보를 확정할 수 있습니다.");
        NewFacilityInfo confirmedInfo = isNew ? (request != null && request.confirmedFacilityInfo() != null
                ? request.confirmedFacilityInfo() : report.getProposedFacilityInfo() != null
                ? report.getProposedFacilityInfo() : NewFacilityInfo.legacy(report.getProposedName(), report.getProposedOpenTime()))
                .validated(report.getProposedName()) : null;
        CoordinateAddress address = null;
        if (Set.of("COORDINATE_CORRECTION", "NEW_FACILITY").contains(report.getReportType())) {
            if (request != null && (request.confirmedLatitude() == null) != (request.confirmedLongitude() == null)) {
                throw new IllegalArgumentException("관리자 확정 위도와 경도는 함께 입력해 주세요.");
            }
            address = addressResolver.resolve(confirmedLatitude(request, report), confirmedLongitude(request, report));
        }
        Toilet created = null;
        if (isNew) {
            created = Toilet.fromApprovedReport(confirmedInfo.name(), address.latitude(), address.longitude(), address.roadAddress(), address.jibunAddress());
            created.applyApprovedReportInfo(confirmedInfo);
        }
        Toilet toilet = isNew ? toiletRepository.saveAndFlush(created)
                : toiletRepository.findByIdForUpdate(report.getToiletId()).orElseThrow(() -> new IllegalArgumentException("대상 화장실을 찾을 수 없습니다."));
        if (isNew) report.linkApprovedFacility(toilet.getId());
        boolean translationSourceChanged = false;
        if ("COORDINATE_CORRECTION".equals(report.getReportType())) {
            BigDecimal previousLatitude = toilet.getLatitude(), previousLongitude = toilet.getLongitude(); String previousRoadAddress = toilet.getRoadAddress();
            String previousJibunAddress = toilet.getJibunAddress();
            toilet.applyAdminConfirmedCoordinates(address.latitude(), address.longitude(), address.roadAddress(), address.jibunAddress());
            revisionRepository.save(CoordinateRevision.create(report, previousLatitude, previousLongitude, previousRoadAddress, previousJibunAddress,
                    address.latitude(), address.longitude(), address.roadAddress(), address.jibunAddress(), adminId));
            translationSourceChanged = true;
        } else if ("OPEN_TIME_CORRECTION".equals(report.getReportType())) {
            toilet.applyReportedOpenTime(report.getProposedOpenTime());
            toiletRepository.flush();
            openingHours.synchronize(report.getToiletId(), report.getProposedOpenTime(), toilet.getOpenTimeDetail());
        } else if (isNew) {
            if (confirmedInfo.openingHours() != null) openingHours.confirm(adminId, toilet.getId(), confirmedInfo.openingHours());
            else openingHours.synchronize(toilet.getId(), toilet.getOpenTime(), toilet.getOpenTimeDetail());
            translationSourceChanged = true;
        } else if (!Set.of("FACILITY_MISSING", "TEMPORARILY_CLOSED").contains(report.getReportType())) {
            throw new IllegalArgumentException("처리할 수 없는 제보 유형입니다.");
        }
        if (translationSourceChanged) {
            toiletRepository.flush();
            translations.synchronizeKoreanSource(report.getToiletId());
        }
        report.approve(adminId, note(request));
        Map<String, Object> auditDetails = new HashMap<>(); auditDetails.put("toiletId", report.getToiletId());
        if (isNew) auditDetails.put("confirmedFacilityInfo", com.example.toiletapi.report.model.NewFacilityInfoConverter.auditSnapshot(confirmedInfo));
        if ("COORDINATE_CORRECTION".equals(report.getReportType())) auditDetails.put("coordinateAdjustedByAdmin", hasCoordinateOverride(request));
        auditLogService.recordReportDecision(adminId, reportId, AuditAction.REPORT_APPROVED, auditDetails);
        notificationService.createReportDecision(report, toilet.getName());
        return response(report, toilet.getName());
    }
    public ToiletReportResponse reject(Long adminId, Long reportId, ReviewToiletReportRequest request) {
        ToiletReport report = reportRepository.findByIdForUpdate(reportId).orElseThrow(() -> new IllegalArgumentException("제보를 찾을 수 없습니다."));
        Toilet toilet = report.getToiletId() == null ? null : toiletRepository.findById(report.getToiletId()).orElseThrow(() -> new IllegalArgumentException("대상 화장실을 찾을 수 없습니다."));
        report.reject(adminId, note(request));
        auditLogService.recordReportDecision(adminId, reportId, AuditAction.REPORT_REJECTED, report.getToiletId() == null ? Map.of("reportType", report.getReportType()) : Map.of("toiletId", report.getToiletId()));
        String name = toilet == null ? report.getProposedName() : toilet.getName();
        notificationService.createReportDecision(report, name);
        return response(report, name);
    }
    private void validateRequest(CreateToiletReportRequest request) {
        if (request == null || request.toiletId() == null || request.reportType() == null || request.reason() == null || request.reason().isBlank()) throw new IllegalArgumentException("화장실, 제보 유형, 제보 사유는 필수입니다.");
        if (request.reason().trim().length() > 500) throw new IllegalArgumentException("제보 사유는 500자 이하여야 합니다.");
        if ("COORDINATE_CORRECTION".equals(request.reportType())) {
            CoordinateAddressResolver.validateCoordinates(request.latitude(), request.longitude());
        } else if ("OPEN_TIME_CORRECTION".equals(request.reportType())) {
            if (request.openTime() == null || request.openTime().isBlank() || request.openTime().trim().length() > 50) throw new IllegalArgumentException("개방 시간은 50자 이하여야 합니다.");
        } else throw new IllegalArgumentException("지원하지 않는 제보 유형입니다.");
    }
    private String note(ReviewToiletReportRequest request) { return request == null || request.note() == null ? null : clean(request.note(), 500); }
    private BigDecimal confirmedLatitude(ReviewToiletReportRequest request, ToiletReport report) { return request != null && request.confirmedLatitude() != null ? request.confirmedLatitude() : report.getProposedLatitude(); }
    private BigDecimal confirmedLongitude(ReviewToiletReportRequest request, ToiletReport report) { return request != null && request.confirmedLongitude() != null ? request.confirmedLongitude() : report.getProposedLongitude(); }
    private boolean hasCoordinateOverride(ReviewToiletReportRequest request) { return request != null && (request.confirmedLatitude() != null || request.confirmedLongitude() != null); }
    private List<ToiletReportResponse> reporterResponses(List<ToiletReport> reports) {
        // A report snapshot can contain coordinates and the old name even after the facility is hidden.
        var ids = reports.stream().map(ToiletReport::getToiletId).filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) return reports.stream().map(report -> response(report, null)).toList();
        var facilities = toiletRepository.findAllById(ids).stream()
                .collect(java.util.stream.Collectors.toMap(Toilet::getId, toilet -> toilet));
        return reports.stream().map(report -> {
            if (report.getToiletId() == null) return response(report, null);
            var facility = facilities.get(report.getToiletId());
            if (facility == null || "HIDDEN_PRIVATE".equals(facility.getVisibilityStatus()))
                return ToiletReportResponse.privateFacility(report);
            return response(report, facility.getName());
        }).toList();
    }

    private List<ToiletReportResponse> responses(List<ToiletReport> reports) {
        Map<Long, String> toiletNames = toiletNames(reports);
        return reports.stream().map(report -> response(report, toiletNames.get(report.getToiletId()))).toList();
    }
    private List<ToiletReportListItem> listItems(List<ToiletReport> reports) {
        Map<Long, String> toiletNames = toiletNames(reports);
        return reports.stream().map(report -> ToiletReportListItem.from(report, toiletNames.get(report.getToiletId()))).toList();
    }
    private Map<Long, String> toiletNames(List<ToiletReport> reports) {
        return toiletRepository.findAllById(reports.stream().map(ToiletReport::getToiletId).filter(Objects::nonNull).distinct().toList()).stream()
                .collect(java.util.stream.Collectors.toMap(Toilet::getId, Toilet::getName));
    }
    private ToiletReportResponse response(ToiletReport report, String toiletName) { return ToiletReportResponse.from(report, toiletName); }
    private String hash(String value) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); } catch (Exception exception) { throw new IllegalStateException(exception); } }
}
