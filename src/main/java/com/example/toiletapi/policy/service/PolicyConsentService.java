package com.example.toiletapi.policy.service;

import com.example.toiletapi.auth.model.AppUser;
import com.example.toiletapi.auth.model.UserStatus;
import com.example.toiletapi.auth.repository.AppUserRepository;
import com.example.toiletapi.global.time.KoreanTime;
import com.example.toiletapi.growth.GrowthService;
import com.example.toiletapi.growth.PublicGrowthRankingRepository;
import com.example.toiletapi.policy.dto.*;
import com.example.toiletapi.policy.model.*;
import com.example.toiletapi.policy.repository.PolicyDocumentRepository;
import com.example.toiletapi.policy.repository.UserPolicyConsentRepository;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PolicyConsentService {
    private final PolicyDocumentRepository policyRepository;
    private final UserPolicyConsentRepository consentRepository;
    private final AppUserRepository userRepository;
    private final boolean growthEnabled;

    public PolicyConsentService(PolicyDocumentRepository policyRepository,
                                UserPolicyConsentRepository consentRepository,
                                AppUserRepository userRepository,
                                @Value("${growth.enabled:false}") boolean growthEnabled) {
        this.policyRepository = policyRepository;
        this.consentRepository = consentRepository;
        this.userRepository = userRepository;
        this.growthEnabled = growthEnabled;
    }

    @Transactional(readOnly = true)
    public List<PolicyDocumentResponse> activePolicies() {
        return currentPolicies().stream().map(PolicyDocumentResponse::from).toList();
    }

    private List<PolicyDocument> currentPolicies() {
        var today = KoreanTime.now().toLocalDate();
        return policyRepository.findAllByActiveTrueOrderByRequiredDescPolicyKeyAsc().stream()
                .filter(policy -> policy.getPolicyKey() != PolicyKey.RANKING_PUBLICATION
                        || (!policy.isRequired() && !policy.getEffectiveAt().isAfter(today)))
                .toList();
    }

    private static Optional<PolicyDocument> rankingPolicy(List<PolicyDocument> current) {
        var documents = current.stream().filter(policy -> policy.getPolicyKey() == PolicyKey.RANKING_PUBLICATION)
                .toList();
        return documents.size() == 1 ? Optional.of(documents.getFirst()) : Optional.empty();
    }

    private static boolean hasRankingConsent(List<UserPolicyConsent> active, PolicyDocument policy) {
        return active.stream().anyMatch(consent -> consent.getPolicyDocument().getId().equals(policy.getId())
                && consent.getConsentSource() == ConsentSource.RANKING_SETTINGS);
    }

    private static List<PolicyDocumentResponse> missingRequired(List<PolicyDocument> current,
                                                               List<UserPolicyConsent> active) {
        Set<Long> agreedPolicyIds = active.stream()
                .map(consent -> consent.getPolicyDocument().getId()).collect(Collectors.toSet());
        return current.stream().filter(PolicyDocument::isRequired)
                .filter(policy -> !agreedPolicyIds.contains(policy.getId()))
                .map(PolicyDocumentResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public PolicyConsentStatusResponse status(Long userId) {
        List<UserPolicyConsent> activeConsents = consentRepository.findAllByUserIdAndWithdrawnAtIsNull(userId);
        var current = currentPolicies();
        var missing = missingRequired(current, activeConsents);
        List<PolicyAgreementResponse> agreed = activeConsents.stream()
                .map(PolicyAgreementResponse::from)
                .sorted(Comparator.comparing(agreement -> agreement.key().name()))
                .toList();
        boolean rankingMissing = growthEnabled && rankingPolicy(current)
                .map(policy -> !hasRankingConsent(activeConsents, policy)).orElse(false);
        return new PolicyConsentStatusResponse(!missing.isEmpty(), missing, agreed, rankingMissing);
    }

    @Transactional
    public PolicyConsentStatusResponse agree(Long userId, Set<PolicyKey> policyKeys) {
        AppUser user = activeUser(userId);
        List<PolicyDocument> required = currentPolicies().stream().filter(PolicyDocument::isRequired).toList();
        Set<PolicyKey> requiredKeys = required.stream().map(PolicyDocument::getPolicyKey).collect(Collectors.toSet());
        if (!policyKeys.containsAll(requiredKeys)) {
            throw new IllegalArgumentException("모든 필수 항목에 동의해야 합니다.");
        }
        for (PolicyDocument policy : required) {
            UserPolicyConsent consent = consentRepository.findByUserIdAndPolicyDocumentId(userId, policy.getId())
                    .orElseGet(() -> UserPolicyConsent.agree(user, policy, ConsentSource.WEB_OAUTH_ONBOARDING));
            if (consent.getId() != null) consent.restore(ConsentSource.WEB_OAUTH_ONBOARDING);
            consentRepository.save(consent);
        }
        user.activateAfterConsent();
        return status(userId);
    }

    private record RankingState(AppUser user, PolicyDocument policy, List<UserPolicyConsent> active) {
        RankingPublicationResponse response(boolean agreed) {
            return new RankingPublicationResponse(user.isRankingEnabled(), agreed, policy.getVersion(), policy.getContentPath());
        }
    }

    private RankingState rankingState(Long userId, long authVersion, boolean lock) {
        AppUser user = (lock ? userRepository.lockById(userId) : userRepository.findById(userId))
                .filter(account -> account.getAuthVersion() == authVersion)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        if (user.getStatus() != UserStatus.ACTIVE) throw new IllegalStateException("이용할 수 없는 계정입니다.");
        var policies = currentPolicies();
        var active = consentRepository.findAllByUserIdAndWithdrawnAtIsNull(userId);
        if (!missingRequired(policies, active).isEmpty()) throw new PolicyConsentRequiredException();
        // During a rollback, allow a previous participant to view and withdraw an existing
        // choice. An inactive document can never authorize a new publication.
        var policy = rankingPolicy(policies).or(() -> active.stream()
                .filter(consent -> consent.getConsentSource() == ConsentSource.RANKING_SETTINGS)
                .map(UserPolicyConsent::getPolicyDocument)
                .filter(doc -> doc.getPolicyKey() == PolicyKey.RANKING_PUBLICATION && !doc.isActive())
                .max(Comparator.comparing(PolicyDocument::getId)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE));
        return new RankingState(user, policy, active);
    }

    @Transactional(readOnly = true)
    public RankingPublicationResponse ranking(Long userId, long authVersion) {
        var state = rankingState(userId, authVersion, false);
        return state.response(hasRankingConsent(state.active(), state.policy()));
    }

    /** This is the only path that can grant ranking publication. Serialize it with account withdrawal. */
    @Transactional
    public RankingPublicationResponse changeRanking(Long userId, long authVersion, boolean enabled, String version,
                                                     String expectedUserId, String expectedNickname) {
        if (!userId.toString().equals(expectedUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "로그인한 계정을 다시 확인해 주세요.");
        }
        var state = rankingState(userId, authVersion, true);
        var policy = state.policy();
        if (!policy.getVersion().equals(version) || (enabled &&
                !PublicGrowthRankingRepository.nickname(state.user().getDisplayName()).equals(expectedNickname))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "공개 동의 내용을 다시 확인해 주세요.");
        }
        if (enabled && (!policy.isActive() || !growthEnabled
                || policyRepository.countGrowthSnapshots(GrowthService.POLICY_VERSION) != 1)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE);
        }
        state.user().changeRankingPreference(enabled);
        if (!enabled) {
            state.active().stream().filter(consent ->
                    consent.getPolicyDocument().getPolicyKey() == PolicyKey.RANKING_PUBLICATION)
                    .forEach(UserPolicyConsent::withdraw);
        } else if (!hasRankingConsent(state.active(), policy)) {
            var existing = consentRepository.findByUserIdAndPolicyDocumentId(userId, policy.getId());
            existing.ifPresentOrElse(consent -> consent.restore(ConsentSource.RANKING_SETTINGS),
                    () -> consentRepository.save(UserPolicyConsent.agree(state.user(), policy, ConsentSource.RANKING_SETTINGS)));
        }
        return state.response(enabled);
    }

    @Transactional(readOnly = true)
    public void requireEligibleUser(Long userId) {
        activeUser(userId);
        if (status(userId).consentRequired()) throw new PolicyConsentRequiredException();
    }

    private AppUser activeUser(Long userId) {
        AppUser user = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalArgumentException("사용자를 찾을 수 없습니다."));
        if (user.getStatus() == UserStatus.SUSPENDED || user.getStatus() == UserStatus.WITHDRAWN) {
            throw new IllegalStateException("이용할 수 없는 계정입니다.");
        }
        return user;
    }
}
