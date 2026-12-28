package com.example.toiletapi.growth;

import com.example.toiletapi.policy.service.PolicyConsentService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PublicGrowthRankingTest {
    private JdbcTemplate jdbc;
    private GrowthService growth;
    private PolicyConsentService policies;

    @BeforeEach void setup() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:h2:mem:ranking_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY, status VARCHAR(24), display_name VARCHAR(100), auth_version BIGINT, ranking_enabled BOOLEAN DEFAULT TRUE)");
        jdbc.execute("CREATE TABLE policy_document(policy_document_id BIGINT PRIMARY KEY, policy_key VARCHAR(40), active BOOLEAN, required BOOLEAN, effective_at DATE)");
        jdbc.execute("CREATE TABLE user_policy_consent(user_id BIGINT, policy_document_id BIGINT, withdrawn_at TIMESTAMP, consent_source VARCHAR(30))");
        jdbc.update("INSERT INTO policy_document VALUES(1,'RANKING_PUBLICATION',TRUE,FALSE,CURRENT_DATE),(2,'SERVICE_TERMS',TRUE,TRUE,CURRENT_DATE)");
        jdbc.execute("CREATE TABLE growth_account(user_id BIGINT PRIMARY KEY, total_xp BIGINT)");
        jdbc.execute("CREATE TABLE growth_policy_snapshot(policy_version VARCHAR(40) PRIMARY KEY)");
        jdbc.update("INSERT INTO growth_policy_snapshot VALUES(?)", GrowthService.POLICY_VERSION);
        policies = mock(PolicyConsentService.class);
        growth = new GrowthService(jdbc, policies, true, Clock.systemUTC());
    }

    private void user(int id, String status, String name, Integer xp) {
        jdbc.update("INSERT INTO app_user VALUES(?,?,?,7,TRUE)", id, status, name);
        jdbc.update("INSERT INTO user_policy_consent VALUES(?,1,NULL,'RANKING_SETTINGS'),(?,2,NULL,'WEB_OAUTH_ONBOARDING')", id, id);
        if (xp != null) jdbc.update("INSERT INTO growth_account VALUES(?,?)", id, xp);
    }

    @Test void publicListIsActiveOnlyAndSuppressesContactInformation() {
        user(1, "ACTIVE", "김민수", 80);
        user(2, "ACTIVE", "hello@example.org", 80);
        user(3, "ACTIVE", "010-1111-2222", 30);
        user(4, "ACTIVE", " ", null);
        user(5, "ACTIVE", "A", 0);
        user(6, "SUSPENDED", "Tester", 900);
        user(7, "WITHDRAWN", "Tester", 900);
        user(8, "PENDING_CONSENT", "Tester", 900);
        var result = growth.ranking(null);
        assertNull(result.me());
        assertEquals(List.of(1L,2L,3L,4L,5L), result.items().stream().map(i -> i.rank()).toList());
        assertEquals(List.of(3,3,2,1,1), result.items().stream().map(i -> i.level()).toList());
        assertEquals(List.of("김민수","사용자","사용자","사용자","사용자"),
                result.items().stream().map(i -> i.nickname()).toList());
        assertTrue(result.items().stream().noneMatch(i -> i.isMe()));
        assertEquals(7, jdbc.queryForObject("SELECT COUNT(*) FROM growth_account", Integer.class));
        verifyNoInteractions(policies);
    }

    @Test void identicalNamesAndTiedCutoffStillIdentifyExactlyTheAuthenticatedMember() {
        for (int id = 1; id <= 11; id++) user(id, "ACTIVE", "토몽", id < 3 ? 240 : 80);
        user(12, "ACTIVE", "토몽", null);
        user(13, "SUSPENDED", "토몽", 1000);
        var inside = growth.ranking(new GrowthService.Actor(10, 7));
        assertEquals(10, inside.items().size());
        assertEquals(1, inside.items().stream().filter(i -> i.isMe()).count());
        assertTrue(inside.items().get(9).isMe());
        assertNull(inside.me());
        var outside = growth.ranking(new GrowthService.Actor(11, 7));
        assertTrue(outside.items().stream().noneMatch(i -> i.isMe()));
        assertEquals(new PublicGrowthRankingRepository.Item(11, 3, "토몽", true), outside.me());
        assertEquals(12, growth.ranking(new GrowthService.Actor(12, 7)).me().rank());
        var empty = growth.ranking(new GrowthService.Actor(10, 7), PublicGrowthRankingRepository.Range.LOWER);
        assertTrue(empty.items().isEmpty());
        assertEquals(10, empty.me().rank());
        verify(policies).requireEligibleUser(11L);
    }

    @Test void exclusionPrecedesRankingAndAlsoExcludesHiddenViewersAndSupersededAgreements() {
        for (int id = 1; id <= 7; id++) user(id, "ACTIVE", "참여자" + id, 100 - id);
        jdbc.update("DELETE FROM user_policy_consent WHERE user_id = 1 AND policy_document_id = 1");
        jdbc.update("UPDATE app_user SET ranking_enabled = FALSE WHERE user_id = 2");
        jdbc.update("UPDATE user_policy_consent SET withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = 3");
        jdbc.update("UPDATE user_policy_consent SET consent_source = 'WEB_OAUTH_ONBOARDING' WHERE user_id = 4");
        jdbc.update("UPDATE user_policy_consent SET withdrawn_at = CURRENT_TIMESTAMP WHERE user_id = 5 AND policy_document_id = 2");
        var result = growth.ranking(new GrowthService.Actor(1, 7));
        assertEquals(List.of("참여자6", "참여자7"), result.items().stream().map(i -> i.nickname()).toList());
        assertEquals(1L, result.items().getFirst().rank());
        assertNull(result.me());
        jdbc.update("INSERT INTO policy_document VALUES(3,'RANKING_PUBLICATION',TRUE,FALSE,CURRENT_DATE)");
        assertTrue(growth.ranking(null).items().isEmpty());
        jdbc.update("UPDATE policy_document SET active = FALSE WHERE policy_document_id = 1");
        assertTrue(growth.ranking(null).items().isEmpty());
        jdbc.update("INSERT INTO user_policy_consent VALUES(6,3,NULL,'RANKING_SETTINGS')");
        assertEquals(1, growth.ranking(null).items().size());
    }

    @Test void eachRangeUsesGlobalRanksAndOwnRowWhenNotVisible() {
        for (int id = 1; id <= 102; id++) user(id, "ACTIVE", "이름 " + id, 103 - id);
        var viewer = new GrowthService.Actor(51, 7);
        var top = growth.ranking(viewer);
        assertEquals(10, top.items().size());
        assertEquals(51, top.me().rank());
        var middle = growth.ranking(viewer, PublicGrowthRankingRepository.Range.MIDDLE);
        assertEquals(40, middle.items().size());
        assertEquals(11, middle.items().getFirst().rank());
        assertEquals(50, middle.items().getLast().rank());
        assertEquals(51, middle.me().rank());
        var lower = growth.ranking(viewer, PublicGrowthRankingRepository.Range.LOWER);
        assertEquals(50, lower.items().size());
        assertEquals(51, lower.items().getFirst().rank());
        assertTrue(lower.items().getFirst().isMe());
        assertEquals(100, lower.items().getLast().rank());
        assertNull(lower.me());
    }

    @Test void identicalXpAcrossAllRangesHasNoGapsOrDuplicatesAndKeepsTheSameOwnRank() {
        for (int id = 102; id >= 1; id--) user(id, "ACTIVE", "이름 " + id, id == 102 ? 10 : 0);
        var viewer = new GrowthService.Actor(100, 7);
        for (var range : PublicGrowthRankingRepository.Range.values()) {
            var result = growth.ranking(viewer, range);
            assertEquals(range.last - range.first + 1, result.items().size());
            for (int index = 0; index < result.items().size(); index++) {
                var item = result.items().get(index);
                int expected = range.first + index;
                assertEquals(expected, item.rank());
                assertEquals("이름 " + (expected == 1 ? 102 : expected - 1), item.nickname());
                assertFalse(item.isMe());
            }
            assertEquals(new PublicGrowthRankingRepository.Item(101, 1, "이름 100", true), result.me());
        }
        for (int rank : List.of(10, 11, 50, 51, 100)) {
            var range = rank <= 10 ? PublicGrowthRankingRepository.Range.TOP
                    : rank <= 50 ? PublicGrowthRankingRepository.Range.MIDDLE : PublicGrowthRankingRepository.Range.LOWER;
            var result = growth.ranking(new GrowthService.Actor(rank - 1, 7), range);
            assertTrue(result.items().get(rank - range.first).isMe());
            assertNull(result.me());
        }
    }

    @Test void userControlledNamesArePlainTextOnly() {
        assertEquals("별이_2", PublicGrowthRankingRepository.nickname(" 별이_2 "));
        for (String name : List.of("01012345678", "연락 010-1111-2222", "n@example.net", "https://example.test",
                "홈페이지.net", "안녕\u202E해", "숨은\n문자", "\n제어", "*", "나".repeat(31))) {
            assertEquals("사용자", PublicGrowthRankingRepository.nickname(name));
        }
        assertEquals("사용자", PublicGrowthRankingRepository.nickname(null));
    }

    @Test void cachedCandidatesExpireAcrossRangesWithoutSharingIdentityOrNames() {
        for (int id = 1; id <= 102; id++) user(id, "ACTIVE", "회원 " + id, 200 - id);
        var time = mock(Clock.class);
        var start = Instant.parse("2026-12-28T00:00:00Z");
        when(time.instant()).thenReturn(start);
        var repository = new PublicGrowthRankingRepository(jdbc, time);
        var first = repository.read(1L, PublicGrowthRankingRepository.Range.TOP);
        assertTrue(first.items().getFirst().isMe());
        assertNull(first.me());
        jdbc.update("UPDATE app_user SET display_name = '새 이름' WHERE user_id = 1");
        jdbc.update("UPDATE growth_account SET total_xp = 900 WHERE user_id = 102");
        when(time.instant()).thenReturn(start.plusSeconds(59));
        var anonymous = repository.read(null, PublicGrowthRankingRepository.Range.TOP);
        assertEquals("새 이름", anonymous.items().getFirst().nickname());
        assertTrue(anonymous.items().stream().noneMatch(PublicGrowthRankingRepository.Item::isMe));
        assertNull(anonymous.me());
        var other = repository.read(null, PublicGrowthRankingRepository.Range.MIDDLE);
        assertEquals("회원 11", other.items().getFirst().nickname());
        assertNull(other.me());
        when(time.instant()).thenReturn(start.plusSeconds(60));
        var after = repository.read(1L, PublicGrowthRankingRepository.Range.TOP);
        assertEquals("회원 102", after.items().getFirst().nickname());
        assertTrue(after.items().get(1).isMe());
        assertEquals(2, after.items().get(1).rank());
        jdbc.update("UPDATE growth_account SET total_xp = 600 WHERE user_id = 101");
        var moved = repository.read(2L, PublicGrowthRankingRepository.Range.MIDDLE);
        assertEquals(4, moved.me().rank());
        assertEquals("회원 2", moved.me().nickname());
        assertEquals("회원 9", moved.items().getFirst().nickname());
    }

    @Test void liveConsentAndStatusChecksRefillEveryRangeAndCannotLeakFromAnEarlierRequest() {
        for (int id = 1; id <= 105; id++) user(id, "ACTIVE", "회원 " + id, 110 - id);
        var viewer = new GrowthService.Actor(1, 7);
        assertTrue(growth.ranking(viewer).items().getFirst().isMe());
        jdbc.update("UPDATE user_policy_consent SET withdrawn_at = CURRENT_TIMESTAMP WHERE user_id=1 AND policy_document_id=1");
        jdbc.update("UPDATE app_user SET status='SUSPENDED' WHERE user_id=2");
        jdbc.update("UPDATE app_user SET ranking_enabled=FALSE WHERE user_id=3");
        jdbc.update("UPDATE user_policy_consent SET withdrawn_at = CURRENT_TIMESTAMP WHERE user_id=4 AND policy_document_id=2");
        jdbc.update("UPDATE app_user SET status='WITHDRAWN' WHERE user_id=5");
        var hidden = growth.ranking(viewer);
        assertEquals("회원 6", hidden.items().getFirst().nickname());
        assertEquals(1, hidden.items().getFirst().rank());
        assertNull(hidden.me());
        var lower = growth.ranking(new GrowthService.Actor(105, 7), PublicGrowthRankingRepository.Range.LOWER);
        assertEquals(100, lower.items().getLast().rank());
        assertTrue(lower.items().getLast().isMe());
        jdbc.update("UPDATE policy_document SET active = FALSE WHERE policy_document_id = 1");
        assertTrue(growth.ranking(null).items().isEmpty());
        jdbc.update("UPDATE policy_document SET active = TRUE WHERE policy_document_id = 1");
        assertEquals(10, growth.ranking(null).items().size());
        jdbc.update("DELETE FROM growth_policy_snapshot");
        assertTrue(growth.ranking(null).items().isEmpty());
    }

    @Test void viewerEnteringFromOutsideTheCacheAndMovingPastAnotherViewerIsNotDuplicated() {
        for (int id = 1; id <= 103; id++) user(id, "ACTIVE", "회원 " + id, 0);
        var viewer = new GrowthService.Actor(103, 7);
        assertEquals(103, growth.ranking(viewer).me().rank());
        jdbc.update("UPDATE app_user SET ranking_enabled = FALSE WHERE user_id = 102");
        assertEquals(102, growth.ranking(viewer).me().rank());
        jdbc.update("UPDATE growth_account SET total_xp = 80 WHERE user_id = 103");
        var promoted = growth.ranking(viewer);
        assertNull(promoted.me());
        assertEquals(new PublicGrowthRankingRepository.Item(1, 3, "회원 103", true), promoted.items().getFirst());
        assertEquals(1, promoted.items().stream().filter(PublicGrowthRankingRepository.Item::isMe).count());
        var other = growth.ranking(new GrowthService.Actor(100, 7), PublicGrowthRankingRepository.Range.LOWER);
        assertEquals(101, other.me().rank());
        assertFalse(other.items().stream().anyMatch(PublicGrowthRankingRepository.Item::isMe));
    }

    @Test void staleOrInactiveCredentialsNeverEnablePersonalization() {
        user(1, "ACTIVE", "토몽", 10);
        user(2, "SUSPENDED", "토몽", 10);
        assertEquals(401, assertThrows(GrowthFailure.class, () -> growth.ranking(new GrowthService.Actor(1, 6))).status());
        assertEquals(403, assertThrows(GrowthFailure.class, () -> growth.ranking(new GrowthService.Actor(2, 7))).status());
        verifyNoInteractions(policies);
        doThrow(new IllegalStateException()).when(policies).requireEligibleUser(1L);
        assertThrows(IllegalStateException.class, () -> growth.ranking(new GrowthService.Actor(1, 7)));
    }

    @Test void disabledOrUninitializedGrowthNeverExposesBalances() {
        user(1, "ACTIVE", "토몽", 240);
        assertTrue(new GrowthService(jdbc, policies, false, Clock.systemUTC()).ranking(null).items().isEmpty());
        jdbc.update("DELETE FROM growth_policy_snapshot");
        assertTrue(growth.ranking(null).items().isEmpty());
        assertNull(growth.ranking(new GrowthService.Actor(1, 7)).me());
    }
}
