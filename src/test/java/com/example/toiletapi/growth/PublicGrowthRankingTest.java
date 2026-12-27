package com.example.toiletapi.growth;

import com.example.toiletapi.policy.service.PolicyConsentService;
import java.time.Clock;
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
        jdbc.execute("CREATE TABLE app_user(user_id BIGINT PRIMARY KEY, status VARCHAR(24), display_name VARCHAR(100), auth_version BIGINT)");
        jdbc.execute("CREATE TABLE growth_account(user_id BIGINT PRIMARY KEY, total_xp BIGINT)");
        jdbc.execute("CREATE TABLE growth_policy_snapshot(policy_version VARCHAR(40) PRIMARY KEY)");
        jdbc.update("INSERT INTO growth_policy_snapshot VALUES(?)", GrowthService.POLICY_VERSION);
        policies = mock(PolicyConsentService.class);
        growth = new GrowthService(jdbc, policies, true, Clock.systemUTC());
    }

    private void user(int id, String status, String name, Integer xp) {
        jdbc.update("INSERT INTO app_user VALUES(?,?,?,7)", id, status, name);
        if (xp != null) jdbc.update("INSERT INTO growth_account VALUES(?,?)", id, xp);
    }

    @Test void publicListIsActiveOnlyAndMasksProfileNamesWithoutExposingContacts() {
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
        assertEquals(List.of(1L,1L,3L,4L,4L), result.items().stream().map(i -> i.rank()).toList());
        assertEquals(List.of(3,3,2,1,1), result.items().stream().map(i -> i.level()).toList());
        assertEquals(List.of("김**","사용자","사용자","사용자","사용자"),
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
        assertTrue(inside.items().getLast().isMe());
        assertNull(inside.me());
        var outside = growth.ranking(new GrowthService.Actor(11, 7));
        assertTrue(outside.items().stream().noneMatch(i -> i.isMe()));
        assertEquals(new PublicGrowthRankingRepository.Item(3, 3, "토**", true), outside.me());
        assertEquals(12, growth.ranking(new GrowthService.Actor(12, 7)).me().rank());
        verify(policies).requireEligibleUser(11L);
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
