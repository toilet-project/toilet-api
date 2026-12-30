package com.example.toiletapi.toilet.translation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

class TranslationCharacterBudgetTest {
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager manager;
    private TranslationCharacterBudget budget;

    @BeforeEach void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1");
        jdbc = new JdbcTemplate(db);
        manager = new DataSourceTransactionManager(db);
        jdbc.execute("""
                CREATE TABLE translation_nmt_allowance (
                    budget_month CHAR(7) PRIMARY KEY, allocation INT NOT NULL, reserved INT NOT NULL,
                    budget_day DATE, day_reserved INT)
                """);
        jdbc.execute("CREATE TABLE translation_month_control(budget_month CHAR(7) PRIMARY KEY,character_limit INT)");
        budget = at("2026-12-28T12:00:00Z");
    }

    private TranslationCharacterBudget at(String timestamp) {
        return new TranslationCharacterBudget(jdbc, manager, Clock.fixed(Instant.parse(timestamp), ZoneOffset.UTC));
    }

    private void allocate(int allowance, int total, String date, Integer prior) {
        jdbc.update("INSERT INTO translation_nmt_allowance VALUES('2026-12',?,?,?,?)", allowance, total, date, prior);
        jdbc.update("INSERT INTO translation_month_control VALUES('2026-12',30000)");
    }

    private void assertTotals(int total, int day) {
        assertEquals(total, jdbc.queryForObject("SELECT reserved FROM translation_nmt_allowance", Integer.class));
        assertEquals(day, jdbc.queryForObject("SELECT day_reserved FROM translation_nmt_allowance", Integer.class));
    }

    @Test void missingUnverifiedOverallocatedOrInconsistentBudgetBlocksAllCalls() {
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        allocate(30_000, 200, null, null);
        for (String update : List.of("day_reserved=NULL",
                "budget_day='2026-12-28',day_reserved=NULL",
                "day_reserved=201", "day_reserved=0,budget_day='2026-11-30'",
                "budget_day='2026-12-29'", "budget_day='2026-12-28',allocation=450001", "allocation=0")) {
            jdbc.execute("UPDATE translation_nmt_allowance SET " + update);
            assertFalse(budget.available(), update);
            assertFalse(budget.reserve(List.of("a")), update);
        }
        jdbc.execute("DROP TABLE translation_nmt_allowance");
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
    }

    @Test void dailyResetSurvivesRestartAndCannotMoveBackwards() {
        allocate(30_000, 20_000, "2026-12-28", 14_997);
        assertFalse(budget.reserve(List.of("x".repeat(15_001))));
        assertFalse(budget.reserve(List.of("가\uD83C")));
        assertFalse(budget.reserve(List.of("\uDF32x")));
        assertFalse(budget.reserve(List.of(" ")));
        assertFalse(budget.reserve(List.of("abc", "")));
        assertFalse(budget.reserve(List.of("가 ", "🌲a")));
        assertTrue(budget.reserve(List.of("가 ", "🌲")));
        assertFalse(budget.available());
        assertFalse(at("2026-12-29T07:30:00Z").reserve(List.of("a")));
        assertTotals(20_003, 15_000);
        var tomorrow = at("2026-12-29T08:02:00Z");
        assertTrue(tomorrow.available());
        assertTrue(tomorrow.reserve(List.of("가\t🌲")));
        assertFalse(budget.reserve(List.of("b")));
        assertTotals(20_006, 3);
    }

    @Test void verifiedMonthlyUsageAndApprovedAllocationAreNeverReplenished() {
        allocate(30_000, 29_999, "2026-12-28", 0);
        assertFalse(budget.reserve(List.of("ab")));
        assertTrue(budget.reserve(List.of("a")));
        assertFalse(at("2026-12-29T22:00:00Z").available());
        assertFalse(at("2026-12-29T22:00:00Z").reserve(List.of("a")));
        assertFalse(at("2027-01-01T12:00:00Z").reserve(List.of("a")));
        assertTotals(30_000, 1);
    }

    @Test void fullMonthlyCeilingRequiresApprovalAndNeverBypassesTheDailyLimit() {
        allocate(450_000, 449_998, "2026-12-28", 14_999);
        // Migration cannot increase a smaller approval. Reject broken control rows too.
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        jdbc.update("UPDATE translation_month_control SET character_limit=450001");
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        jdbc.update("UPDATE translation_month_control SET character_limit=450000");
        assertTrue(budget.available());
        assertFalse(budget.reserve(List.of("ab")));
        assertTrue(budget.reserve(List.of("a")));
        assertFalse(budget.available());
        assertTotals(449_999, 15_000);
        var tomorrow = at("2026-12-29T08:02:00Z");
        assertTrue(tomorrow.reserve(List.of("b")));
        assertFalse(tomorrow.available());
        assertFalse(tomorrow.reserve(List.of("c")));
        assertTotals(450_000, 1);
    }

    @Test void monthlyAndDailyBoundaryProtectionUsesPacificAndUtc() {
        allocate(100, 0, "2026-12-01", 0);
        for (String timestamp : List.of("2026-12-01T05:00:00Z", "2026-12-01T08:00:10Z",
                "2026-12-20T07:59:20Z", "2026-12-20T08:00:45Z", "2026-12-31T23:59:45Z", "2027-01-01T07:00:00Z")) {
            assertFalse(at(timestamp).reserve(List.of("a")), timestamp);
        }
        assertTotals(0, 0);
        jdbc.update("UPDATE translation_nmt_allowance SET budget_month='2026-07',budget_day='2026-07-01'");
        assertFalse(at("2026-07-02T07:02:00Z").reserve(List.of("a")));
        jdbc.update("INSERT INTO translation_month_control VALUES('2026-07',100)");
        assertFalse(at("2026-07-02T07:00:20Z").reserve(List.of("a")));
        assertTrue(at("2026-07-02T07:02:00Z").reserve(List.of("a")));
        assertTotals(1, 1);
    }

    @Test void crossingDispatchBoundaryOrRollingBackNeverRefundsAReservation() {
        allocate(6, 0, "2026-12-28", 0);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(Instant.parse("2026-12-29T07:58:58Z"), Instant.parse("2026-12-29T07:59:02Z"));
        assertFalse(new TranslationCharacterBudget(jdbc, manager, clock).reserve(List.of("abc")));
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertTrue(budget.reserve(List.of("시설명")));
            status.setRollbackOnly();
        });
        assertTotals(6, 6);
        assertFalse(budget.reserve(List.of("z")));
    }

    @Test void simultaneousReservationsCanNeverOversubscribeEitherCounter() throws Exception {
        allocate(20_000, 10_000, "2026-12-27", 1000);
        try (var pool = Executors.newFixedThreadPool(6)) {
            var calls = IntStream.range(0, 16).mapToObj(i -> pool.submit(
                    () -> budget.reserve(List.of("a".repeat(2000))))).toList();
            int accepted = 0;
            for (var call : calls) if (call.get()) accepted++;
            assertEquals(5, accepted);
        }
        assertTotals(20_000, 10_000);
    }
}
