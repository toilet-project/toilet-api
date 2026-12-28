package com.example.toiletapi.auth.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.toiletapi.auth.model.*;
import com.example.toiletapi.auth.model.Role;
import com.example.toiletapi.auth.repository.*;
import com.example.toiletapi.policy.repository.UserPolicyConsentRepository;
import com.example.toiletapi.policy.service.PolicyConsentService;
import com.example.toiletapi.policy.model.PolicyKey;
import com.example.toiletapi.growth.GrowthService;
import com.example.toiletapi.growth.PublicGrowthRankingRepository;
import com.example.toiletapi.global.time.KoreanTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDateTime;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.TestPropertySource;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** H2 by default; opt-in native MySQL requires the guarded, synthetic-only local test instance. */
@SpringJUnitConfig(AccountLifecycleIntegrationTest.Config.class)
@TestPropertySource(properties = "growth.enabled=true")
class AccountLifecycleIntegrationTest {
    @Configuration @EnableTransactionManagement
    @EnableJpaRepositories(basePackages = {"com.example.toiletapi.auth.repository", "com.example.toiletapi.policy.repository"})
    @Import({AccountService.class, AccountRecoveryService.class, AccountErasureService.class, AuditLogService.class, PolicyConsentService.class})
    static class Config {
        @Bean com.example.toiletapi.photo.PhotoService photoService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
            return new com.example.toiletapi.photo.PhotoService(new com.example.toiletapi.photo.PhotoSettings(true,null,null,null,null,null,null),
                    jdbc,manager,mock(com.example.toiletapi.photo.PhotoStore.class),
                    mock(com.example.toiletapi.photo.PhotoMetrics.class),new com.example.toiletapi.photo.PhotoCdnPurgeRepository(jdbc));
        }
        @Bean AccountLifecycleGate accountLifecycleGate() { return new AccountLifecycleGate(false, true, true); }
        @Bean DataSource dataSource() throws java.io.IOException {
            var ds = com.example.toiletapi.auth.support.NativeMySqlFixture.enabled()
                    ? com.example.toiletapi.auth.support.NativeMySqlFixture.create()
                    : new DriverManagerDataSource("jdbc:h2:mem:withdrawal;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
            new JdbcTemplate(ds).execute("CREATE TABLE toilet(toilet_id BIGINT PRIMARY KEY)");
            for (String file : new String[]{"V1__create_auth_data_model.sql", "V2__create_toilet_report_and_coordinate_revision.sql",
                    "V4__create_user_notification.sql", "V5__create_coordinate_quality_review.sql",
                    "V7__create_policy_consent_model.sql", "V11__account_withdrawal_retention.sql", "V12__create_location_reviews.sql", "V13__social_profile_photos.sql",
                    "V14__profile_photo_cdn_purge.sql", "V34__prepare_email_encryption.sql", "V40__member_growth.sql",
                    "V46__ranking_publication.sql"}) {
                String ddl=new ClassPathResource("db/migration/"+file).getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
                if(!com.example.toiletapi.auth.support.NativeMySqlFixture.enabled())
                    ddl=ddl.replace("CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci","").replace("BOOLEAN","TINYINT");
                new ResourceDatabasePopulator(new org.springframework.core.io.ByteArrayResource(ddl.getBytes(java.nio.charset.StandardCharsets.UTF_8))).execute(ds);
            }
            return ds;
        }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
            var factory = new LocalContainerEntityManagerFactoryBean(); factory.setDataSource(ds);
            factory.setPackagesToScan("com.example.toiletapi.auth.model", "com.example.toiletapi.policy.model");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none")); return factory;
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory emf) { return new JpaTransactionManager(emf); }
        @Bean AccountMaintenanceTransactions maintenanceTransactions(PlatformTransactionManager manager) {
            return new AccountMaintenanceTransactions(manager,()->()->{});
        }
        @Bean JdbcTemplate jdbcTemplate(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper(); }
        @Bean RefreshTokenStore refreshTokenStore() { return mock(RefreshTokenStore.class); }
        @Bean RecoveryChallengeStore recoveryChallengeStore() { return mock(RecoveryChallengeStore.class); }
        @Bean com.geupddong.account.ErasureLedger erasureLedger() { return mock(com.geupddong.account.ErasureLedger.class); }
    }
    @Autowired AppUserRepository users;
    @Autowired UserSocialAccountRepository socials;
    @Autowired UserRoleAssignmentRepository roles;
    @Autowired AccountWithdrawalRepository withdrawals;
    @Autowired AccountService accounts;
    @Autowired PolicyConsentService policies;
    @Autowired AccountRecoveryService recovery;
    @Autowired AccountErasureService erasure;
    @Autowired RefreshTokenStore refresh;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired com.geupddong.account.ErasureLedger ledger;

    @BeforeEach void resetRefresh() { reset(refresh, ledger); }
    Long fixture() {
        Long id = new TransactionTemplate(transactionManager).execute(tx -> {
            AppUser user = users.saveAndFlush(AppUser.create("원래 닉네임", "private@example.test", true));
            user.activateAfterConsent();
            socials.save(UserSocialAccount.link(user, SocialProvider.GOOGLE, String.format("%064d", user.getId()), "private@example.test"));
            roles.save(UserRoleAssignment.grant(user.getId(), Role.ADMIN, null));
            return user.getId();
        });
        jdbc.update("INSERT INTO toilet(toilet_id) VALUES(?)", id);
        jdbc.update("INSERT INTO toilet_report(toilet_id,reporter_user_id,report_type,reason,proposed_road_address) VALUES(?,?,'COORDINATE_CORRECTION','전화 private@example.test','대전광역시 유성구 공공시설')", id, id);
        jdbc.update("INSERT INTO user_notification(user_id,notification_type,reference_type,reference_id,title,message) VALUES(?,'REPORT_APPROVED','TOILET_REPORT',?,'결과','알림')", id, id);
        jdbc.update("INSERT INTO user_policy_consent(user_id,policy_document_id,consent_source) VALUES(?,1,'WEB_OAUTH_ONBOARDING')", id);
        seedGrowth(id);
        return id;
    }
    void seedGrowth(Long id) {
        var now=KoreanTime.now();String reviewKey=java.util.UUID.randomUUID().toString();
        jdbc.update("INSERT INTO toilet_review(review_key,toilet_id,author_user_id,satisfaction,cleanliness,paper_available,wait_minutes,comment,created_at,updated_at) VALUES(?,?,?,4,5,TRUE,0,'보관 또는 익명 보존할 리뷰',?,?)",reviewKey,id,id,now,now);
        jdbc.update("INSERT INTO growth_account(user_id,total_xp,updated_at) VALUES(?,30,?)",id,now);
        for(var award:java.util.List.of(new Object[]{"REVIEW_FIRST","T:"+id,10},new Object[]{"DISTRICT","D:30110",20})) {
            jdbc.update("INSERT INTO growth_award(user_id,award_kind,award_key,policy_version,xp_amount,active,awarded_at) VALUES(?,?,?,'v1',?,TRUE,?)",id,award[0],award[1],award[2],now);
            Long awardId=jdbc.queryForObject("SELECT award_id FROM growth_award WHERE user_id=? AND award_kind=?",Long.class,id,award[0]);
            jdbc.update("INSERT INTO growth_xp_event(user_id,award_id,delta_xp,event_kind,reason,happened_at) VALUES(?,?,?,'EARN','REVIEW_CREATED',?)",id,awardId,award[2],now);
        }
        jdbc.update("INSERT INTO growth_review_evidence(review_key,user_id,toilet_id,created_at) VALUES(?,?,?,?)",reviewKey,id,id,now);
    }
    void assertGrowthRetained(Long id) {
        assertThat(jdbc.queryForObject("SELECT total_xp FROM growth_account WHERE user_id=?",Long.class,id)).isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM growth_award WHERE user_id=?",Integer.class,id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT SUM(delta_xp) FROM growth_xp_event WHERE user_id=?",Long.class,id)).isEqualTo(30);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM growth_review_evidence WHERE user_id=?",Integer.class,id)).isEqualTo(1);
    }
    @Test void calendarMonthsNotNinetyDaysAndBoundaryIsExclusive() {
        var user = AppUser.create("회원", null, false);
        var start = LocalDateTime.of(2026, 1, 31, 12, 0);
        var w = AccountWithdrawal.create(user, true, start);
        assertThat(w.getPurgeAfter()).isEqualTo(LocalDateTime.of(2026, 4, 30, 12, 0));
        assertThat(w.canRecover(w.getPurgeAfter().minusNanos(1))).isTrue();
        assertThat(w.canRecover(w.getPurgeAfter())).isFalse();
    }
    @Test void encryptedAccountSearchAndWithdrawalPreserveRolesAndClearEveryEmailColumn() {
        Long id = fixture();
        var env = new org.springframework.mock.env.MockEnvironment().withProperty("AUTH_EMAIL_ENCRYPTION_ENABLED","true")
                .withProperty("AUTH_EMAIL_KEY_V1",java.util.Base64.getEncoder().encodeToString(new byte[32]))
                .withProperty("AUTH_EMAIL_SEARCH_KEY",java.util.Base64.getEncoder().encodeToString(new byte[32]));
        var protection = new com.example.toiletapi.auth.privacy.EmailProtection(env);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            protection.protect(users.findById(id).orElseThrow());
            socials.findAllByUserId(id).forEach(protection::protect);
        });
        var results = users.searchAdminUsers("PRIVATE@EXAMPLE.TEST", protection.lookupHash("PRIVATE@EXAMPLE.TEST"),
                UserStatus.ACTIVE, Role.ADMIN, org.springframework.data.domain.PageRequest.of(0,50));
        assertThat(results.getContent()).extracting(AppUser::getId).contains(id);
        assertThat(jdbc.queryForObject("SELECT email FROM app_user WHERE user_id=?",String.class,id)).isNull();
        assertThat(users.findById(id).orElseThrow().getMaskedEmail()).isEqualTo("pr***@example.test");
        accounts.withdraw(id,true,AccountWithdrawal.CONSENT_VERSION);
        var user = users.findById(id).orElseThrow();
        assertThat(user.getEmailCiphertext()).isNull();
        assertThat(user.getEmailLookupHash()).isNull();
        assertThat(user.getEmailMasked()).isNull();
        assertThat(socials.findAllByUserId(id)).singleElement().satisfies(s -> assertThat(s.getProviderEmailCiphertext()).isNull());
    }
    @Test void rankingPublicationRequiresAnIndependentCurrentChoiceAndDoesNotSurviveRestoration() {
        Long id = fixture();
        String account = id.toString();
        var ranking = new PublicGrowthRankingRepository(jdbc);
        var top = PublicGrowthRankingRepository.Range.TOP;
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "1.0", account, "원래 닉네임"))
                .isInstanceOf(com.example.toiletapi.policy.service.PolicyConsentRequiredException.class);
        var required = java.util.Set.of(PolicyKey.SERVICE_TERMS, PolicyKey.AGE_14_PLUS,
                PolicyKey.PRIVACY_COLLECTION, PolicyKey.RANKING_PUBLICATION);
        var initial = policies.agree(id, required);
        assertThat(initial.consentRequired()).isFalse();
        assertThat(initial.rankingConsentMissing()).isFalse();
        assertThat(initial.agreedPolicies()).hasSize(3);
        assertThat(policies.activePolicies()).noneMatch(p -> p.key() == PolicyKey.RANKING_PUBLICATION);
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "1.0", account, "원래 닉네임"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        var activation = new ResourceDatabasePopulator(new FileSystemResource("scripts/activate-ranking-publication.sql"));
        activation.execute(dataSource);
        assertThat(policies.status(id).rankingConsentMissing()).isFalse();
        jdbc.update("INSERT INTO growth_policy_snapshot VALUES(?,CURRENT_TIMESTAMP,0,10,2,20,30,50,100,3,5,10,50,100)",
                GrowthService.POLICY_VERSION);
        jdbc.update("INSERT INTO policy_document(policy_key, version, title, required, effective_at, content_path, active) "
                + "VALUES('RANKING_PUBLICATION','0.9','시험',FALSE,CURRENT_DATE,'/policies/privacy#ranking',TRUE)");
        activation.execute(dataSource);
        assertThat(policies.ranking(id, 0).version()).isEqualTo("0.9");
        jdbc.update("UPDATE policy_document SET active=FALSE WHERE policy_key='RANKING_PUBLICATION' AND version='0.9'");
        activation.execute(dataSource);
        assertThat(policies.status(id).rankingConsentMissing()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_document WHERE policy_key='RANKING_PUBLICATION' "
                + "AND active=TRUE AND effective_at=CURRENT_DATE", Integer.class)).isOne();
        jdbc.update("UPDATE policy_document SET effective_at='2020-01-01' WHERE policy_key='RANKING_PUBLICATION' AND version='1.0'");
        activation.execute(dataSource);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM policy_document WHERE policy_key='RANKING_PUBLICATION' "
                + "AND active=TRUE AND effective_at='2020-01-01'", Integer.class)).isOne();
        var preference = policies.ranking(id, 0);
        assertThat(preference.enabled()).isTrue();
        assertThat(preference.agreed()).isFalse();
        assertThat(preference.contentPath()).isEqualTo("/policies/privacy#ranking");
        assertThat(ranking.read(null, top).items()).isEmpty();
        assertThatThrownBy(() -> policies.changeRanking(id, 1, true, "1.0", account, "원래 닉네임"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "old", account, "원래 닉네임"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        for (boolean enable : new boolean[] {true, false}) {
            assertThatThrownBy(() -> policies.changeRanking(id, 0, enable, "1.0", "0", "원래 닉네임"))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        }
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "1.0", account, "이전 이름"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(policies.ranking(id, 0)).isEqualTo(preference);
        assertThat(policies.changeRanking(id, 0, false, "1.0", account, "이전 이름").enabled()).isFalse();
        assertThat(policies.ranking(id, 0).enabled()).isFalse();
        assertThat(policies.status(id).agreedPolicies()).hasSize(3);
        assertThat(policies.changeRanking(id, 0, true, "1.0", account, "원래 닉네임").agreed()).isTrue();
        assertThat(policies.status(id).rankingConsentMissing()).isFalse();
        assertThat(policies.ranking(id, 0).agreed()).isTrue();
        assertThat(ranking.read(null, top).items())
                .containsExactly(new PublicGrowthRankingRepository.Item(1, 2, "원래 닉네임", false));
        accounts.updateNickname(id, "변경된 이름");
        assertThat(ranking.read(id, top).items())
                .containsExactly(new PublicGrowthRankingRepository.Item(1, 2, "변경된 이름", true));
        assertThat(policies.changeRanking(id, 0, true, "1.0", account, "변경된 이름").agreed()).isTrue();
        assertThat(policies.status(id).agreedPolicies()).hasSize(4);
        jdbc.update("UPDATE policy_document SET active=FALSE WHERE policy_key='RANKING_PUBLICATION'");
        assertThat(ranking.read(null, top).items()).isEmpty();
        assertThat(policies.ranking(id, 0).enabled()).isTrue();
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "1.0", account, "변경된 이름"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        policies.changeRanking(id, 0, false, "1.0", account, "원래 닉네임");
        activation.execute(dataSource);
        assertThat(policies.ranking(id, 0).agreed()).isFalse();
        assertThat(ranking.read(id, top).items()).isEmpty();
        assertThat(ranking.read(id, top).me()).isNull();
        assertThat(policies.status(id).consentRequired()).isFalse();
        assertThat(policies.status(id).agreedPolicies()).hasSize(3);
        accounts.updateNickname(id, "masked@example.test");
        policies.changeRanking(id, 0, true, "1.0", account, "사용자");
        assertThat(ranking.read(id, top).items().getFirst().nickname()).isEqualTo("사용자");
        assertThat(policies.ranking(id, 0).agreed()).isTrue();
        accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        var withdrawal = withdrawals.findById(id).orElseThrow();
        recovery.confirm(new RecoveryChallengeStore.Proof(id, withdrawal.getWithdrawalKey()));
        assertThatThrownBy(() -> policies.changeRanking(id, 0, true, "1.0", account, "사용자"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        policies.agree(id, required);
        assertThat(policies.ranking(id, 2).agreed()).isFalse();
        assertThat(ranking.read(null, top).items()).isEmpty();
    }

    @Test void retentionIsOptionalAndUnknownConsentVersionCannotWithdraw() {
        Long id = fixture();
        assertThatThrownBy(() -> accounts.withdraw(id, true, "old")).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(users.findById(id).orElseThrow().getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(withdrawals.existsById(id)).isFalse();
    }
    @Test void keepsOnlyRecoveryIdentityAndDoesNotRenewDeadlineOnRepeat() {
        Long id = fixture(); accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        var w = withdrawals.findById(id).orElseThrow();
        var user = users.findById(id).orElseThrow();
        assertThat(user.getStatus()).isEqualTo(UserStatus.WITHDRAWN);
        assertThat(user.getDisplayName()).isEqualTo("탈퇴한 사용자");
        assertThat(user.getEmail()).isNull(); assertThat(user.getLastLoginAt()).isNull();
        assertThat(user.getAuthVersion()).isEqualTo(1);
        assertThat(socials.findAllByUserId(id)).singleElement().satisfies(s -> assertThat(s.getProviderEmail()).isNull());
        assertThat(roles.findAllByUserId(id)).isEmpty();
        accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        assertThat(withdrawals.findById(id).orElseThrow().getPurgeAfter()).isEqualTo(w.getPurgeAfter());
        assertGrowthRetained(id);
        verify(refresh).deleteAllForUser(id);
    }
    @Test void restoresSameIdReportsNicknameButOnlyUserRoleAndFreshConsent() {
        Long id = fixture(); accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        var w = withdrawals.findById(id).orElseThrow();
        var proof = new RecoveryChallengeStore.Proof(id, w.getWithdrawalKey());
        assertThat(recovery.confirm(proof)).isEqualTo(id);
        var user = users.findById(id).orElseThrow();
        assertThat(user.getStatus()).isEqualTo(UserStatus.PENDING_CONSENT);
        assertThat(user.getDisplayName()).isEqualTo("원래 닉네임");
        assertThat(user.getAuthVersion()).isEqualTo(2);
        assertThat(roles.findAllByUserId(id)).extracting(UserRoleAssignment::getRole).containsExactly(Role.USER);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM toilet_report WHERE reporter_user_id=?", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_policy_consent WHERE user_id=? AND withdrawn_at IS NULL", Integer.class, id)).isZero();
        assertGrowthRetained(id);
        assertThatThrownBy(() -> recovery.confirm(proof)).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
    }
    @Test void noConsentErasesAccountButPreservesStructuredReport() {
        Long id = fixture(); accounts.withdraw(id, false, null);
        assertThat(erasure.eraseIfDue(id, KoreanTime.now())).isTrue();
        assertErased(id);
        assertThat(erasure.eraseIfDue(id, KoreanTime.now())).isFalse();
    }
    @Test void expiredAccountsCannotRecoverAndAreErasedAfterSchedulerDowntime() {
        Long id = fixture(); accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        var w = withdrawals.findById(id).orElseThrow();
        var now = KoreanTime.now();
        jdbc.update("UPDATE account_withdrawal SET purge_after=?,next_attempt_at=? WHERE user_id=?", now.minusDays(1), now.minusDays(1), id);
        assertThatThrownBy(() -> recovery.confirm(new RecoveryChallengeStore.Proof(id, w.getWithdrawalKey()))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(withdrawals.findDue(now, org.springframework.data.domain.PageRequest.of(0, 50))).contains(id);
        assertThat(erasure.eraseIfDue(id, now)).isTrue(); assertErased(id);
    }
    @Test void earlyErasureRequiresValidFreshProof() {
        Long id = fixture(); accounts.withdraw(id, true, AccountWithdrawal.CONSENT_VERSION);
        assertThat(erasure.eraseIfDue(id, KoreanTime.now())).isFalse();
        assertThatThrownBy(() -> recovery.requestImmediateErasure(new RecoveryChallengeStore.Proof(id, "wrong"))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        var w = withdrawals.findById(id).orElseThrow();
        recovery.requestImmediateErasure(new RecoveryChallengeStore.Proof(id, w.getWithdrawalKey()));
        assertThat(withdrawals.findById(id).orElseThrow().isRecoveryAllowed()).isFalse();
        assertThat(erasure.eraseIfDue(id, KoreanTime.now())).isTrue(); assertErased(id);
    }
    @Test void unknownForeignKeyRollsBackEntireErasureAndCheckpointsRetry() {
        Long id = fixture(); accounts.withdraw(id, false, null);
        jdbc.execute("CREATE TABLE erasure_blocker(user_id BIGINT, FOREIGN KEY(user_id) REFERENCES app_user(user_id))");
        try {
            jdbc.update("INSERT INTO erasure_blocker VALUES(?)", id);
            assertThatThrownBy(() -> erasure.eraseIfDue(id, KoreanTime.now())).isInstanceOf(RuntimeException.class);
            assertThat(users.existsById(id)).isTrue();
            assertThat(jdbc.queryForObject("SELECT reason FROM toilet_report WHERE reporter_user_id=?", String.class, id)).contains("private@example.test");
            assertGrowthRetained(id);
            erasure.recordFailure(id);
            assertThat(withdrawals.findById(id).orElseThrow().getAttempts()).isEqualTo(1);
            assertThat(withdrawals.findById(id).orElseThrow().getNextAttemptAt()).isAfter(KoreanTime.now());
        } finally { jdbc.execute("DROP TABLE erasure_blocker"); }
        assertThat(erasure.eraseIfDue(id, KoreanTime.now())).isTrue(); assertErased(id);
    }
    @Test void redisFailureDoesNotDeleteDatabaseInformation() {
        Long id = fixture(); accounts.withdraw(id, false, null);
        doThrow(new IllegalStateException("Redis unavailable")).when(refresh).deleteAllForUser(id);
        assertThatThrownBy(() -> erasure.eraseIfDue(id, KoreanTime.now())).isInstanceOf(IllegalStateException.class);
        assertThat(users.existsById(id)).isTrue(); assertThat(withdrawals.existsById(id)).isTrue();
    }
    @Test void oldWithdrawnUsersAreNotSilentlyEnrolled() {
        Long id = fixture();
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> users.findById(id).orElseThrow().withdraw());
        assertThat(withdrawals.existsById(id)).isFalse();
        assertThat(erasure.eraseIfDue(id, KoreanTime.now().plusYears(1))).isFalse();
    }
    @Test void externalLedgerFailurePreventsRedisAndDatabaseErasure() {
        Long id = fixture(); accounts.withdraw(id, false, null);
        reset(refresh);
        doThrow(new IllegalStateException("ERASURE_LEDGER_UNAVAILABLE")).when(ledger).ensureRecorded(any());
        assertThatThrownBy(() -> erasure.eraseIfDue(id, KoreanTime.now())).isInstanceOf(IllegalStateException.class);
        assertThat(users.existsById(id)).isTrue();
        assertThat(withdrawals.existsById(id)).isTrue();
        verifyNoInteractions(refresh);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM toilet_report WHERE reporter_user_id=?", Integer.class, id)).isEqualTo(1);
    }
    @Test void backupReplayDryRunThenApplyErasesOnlyRecordedOriginalIdentity() {
        Long erasedId = fixture(), retainedId = fixture();
        var entry = new com.geupddong.account.ErasureRecord(1, "production", erasedId,
                jdbc.queryForObject("SELECT created_at FROM app_user WHERE user_id=?", java.time.LocalDateTime.class, erasedId).toString(),
                java.util.UUID.randomUUID().toString(), KoreanTime.now().minusDays(1).toString());
        var restore = new com.geupddong.account.AccountErasureRestore(jdbc, transactionManager);
        var plan = restore.replay(java.util.List.of(entry), "production", KoreanTime.now(), false);
        assertThat(plan.matched()).isEqualTo(1); assertThat(plan.erased()).isZero();
        assertThat(users.findById(erasedId).orElseThrow().getStatus()).isEqualTo(UserStatus.ACTIVE);
        var result = restore.replay(java.util.List.of(entry), "production", KoreanTime.now(), true);
        assertThat(result.erased()).isEqualTo(1); assertErased(erasedId);
        assertThat(users.existsById(retainedId)).isTrue();
        assertThat(restore.replay(java.util.List.of(entry), "production", KoreanTime.now(), true).absent()).isEqualTo(1);
    }
    @Test void backupReplayIdentityConflictRejectsWholeTransactionBeforeErasure() {
        Long first = fixture(), second = fixture();
        String created = jdbc.queryForObject("SELECT created_at FROM app_user WHERE user_id=?", java.time.LocalDateTime.class, first).toString();
        var firstEntry = new com.geupddong.account.ErasureRecord(1, "production", first, created,
                java.util.UUID.randomUUID().toString(), KoreanTime.now().minusDays(1).toString());
        var conflicting = new com.geupddong.account.ErasureRecord(1, "production", second, "2000-01-01T00:00",
                java.util.UUID.randomUUID().toString(), KoreanTime.now().minusDays(1).toString());
        var restore = new com.geupddong.account.AccountErasureRestore(jdbc, transactionManager);
        assertThatThrownBy(() -> restore.replay(java.util.List.of(firstEntry, conflicting), "production", KoreanTime.now(), true))
                .isInstanceOf(IllegalStateException.class);
        assertThat(users.existsById(first)).isTrue(); assertThat(users.existsById(second)).isTrue();
    }
    void assertErased(Long id) {
        assertThat(users.existsById(id)).isFalse(); assertThat(withdrawals.existsById(id)).isFalse();
        for (String table : new String[]{"user_social_account", "user_role", "user_notification", "user_policy_consent",
                "growth_account", "growth_award", "growth_xp_event", "growth_review_evidence"}) {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE user_id=?", Integer.class, id)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT reason FROM toilet_report WHERE toilet_id=?", String.class, id)).isEqualTo("탈퇴한 사용자 — 사유 파기");
        assertThat(jdbc.queryForObject("SELECT reporter_user_id FROM toilet_report WHERE toilet_id=?", Long.class, id)).isNull();
        assertThat(jdbc.queryForObject("SELECT proposed_road_address FROM toilet_report WHERE toilet_id=?", String.class, id)).isEqualTo("대전광역시 유성구 공공시설");
    }
}
