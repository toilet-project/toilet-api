package com.example.toiletapi.report.dto;
import com.example.toiletapi.report.model.ToiletReport;
import com.example.toiletapi.report.model.NewFacilityInfo;
import java.math.BigDecimal; import java.time.LocalDateTime;
public record ToiletReportResponse(Long id, Long toiletId, String toiletName, String reportType, BigDecimal latitude, BigDecimal longitude, String roadAddress, String openTime, String reason, String status, String reviewNote, LocalDateTime createdAt, LocalDateTime reviewedAt, String jibunAddress, String reporterKind, LocalDateTime observedAt, String openTimeDetail, NewFacilityInfo facilityInfo) {
    /** Preserve receipt and decision history without returning the address or submitted facility snapshot. */
    public static ToiletReportResponse privateFacility(ToiletReport report) {
        return new ToiletReportResponse(report.getId(), null, "비공개 시설", report.getReportType(),
                null, null, null, null, "", report.getStatus().name(), null, report.getCreatedAt(),
                report.getReviewedAt(), null, report.getReporterKind(), report.getObservedAt(), null, null);
    }

    public static ToiletReportResponse from(ToiletReport report, String toiletName) { return new ToiletReportResponse(report.getId(), report.getToiletId(), toiletName == null ? report.getProposedName() : toiletName, report.getReportType(), report.getProposedLatitude(), report.getProposedLongitude(), report.getProposedRoadAddress(), report.getProposedOpenTime(), report.getReason(), report.getStatus().name(), report.getReviewNote(), report.getCreatedAt(), report.getReviewedAt(), report.getProposedJibunAddress(), report.getReporterKind(), report.getObservedAt(), report.getObservedOpenTimeDetail(), report.getProposedFacilityInfo()); }
}
