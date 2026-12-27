package com.example.toiletapi.policy.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.List;

public record PolicyConsentStatusResponse(
        boolean consentRequired,
        List<PolicyDocumentResponse> missingPolicies,
        List<PolicyAgreementResponse> agreedPolicies,
        @JsonIgnore boolean rankingConsentMissing
) {
    public PolicyConsentStatusResponse(boolean consentRequired, List<PolicyDocumentResponse> missingPolicies,
                                       List<PolicyAgreementResponse> agreedPolicies) {
        this(consentRequired, missingPolicies, agreedPolicies, false);
    }
}
