package com.example.toiletapi.toilet.translation;

import static org.junit.jupiter.api.Assertions.*;

import com.example.toiletapi.auth.support.NativeMySqlFixture;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "ACCOUNT_RETENTION_MYSQL_MARKER", matches = "[a-f0-9]{10}")
class TranslationCharacterBudgetMySqlTest {
    private JdbcTemplate jdbc;
    private TranslationCharacterBudget budget;
    private DataSourceTransactionManager manager;

    @BeforeEach void setUp() {
        var db = NativeMySqlFixture.create();
        jdbc = new JdbcTemplate(db);
        manager = new DataSourceTransactionManager(db);
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V57__translation_nmt_allowance.sql"),
                new ClassPathResource("db/migration/V59__verified_translation_month.sql"))
                .execute(db);
        budget = at("2026-12-28T12:00:00Z");
    }

    private TranslationCharacterBudget at(String time) {
        return new TranslationCharacterBudget(jdbc, manager, Clock.fixed(Instant.parse(time), ZoneOffset.UTC));
    }

    private void allocate(int limit) {
        jdbc.update("""
                INSERT INTO translation_nmt_allowance(budget_month,allocation,budget_day,day_reserved)
                 VALUES('2026-12',?,'2026-12-01',0)
                """, limit);
        jdbc.update("INSERT INTO translation_month_control VALUES('2026-12',2190,3000,30000,UTC_TIMESTAMP(6))");
    }

    private int used() {
        return jdbc.queryForObject("SELECT reserved FROM translation_nmt_allowance", Integer.class);
    }

    private void migrateLimits() {
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V60__translation_month_limits.sql"))
                .execute(jdbc.getDataSource());
    }

    @Test void migrationPreservesStoppedRowsAndEnforcesBothNewCeilings() {
        allocate(0);
        jdbc.update("UPDATE translation_nmt_allowance SET reserved=22222,day_reserved=123");
        String ledger = "SELECT * FROM translation_nmt_allowance JOIN translation_month_control USING (budget_month)";
        var before = jdbc.queryForMap(ledger);
        migrateLimits();
        assertEquals(before, jdbc.queryForMap(ledger));
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        for (String invalid : List.of("call_limit=0", "call_limit=15001",
                "character_limit=0", "character_limit=450001")) {
            var failure = assertThrows(DataAccessException.class,
                    () -> jdbc.update("UPDATE translation_month_control SET " + invalid));
            assertInstanceOf(java.sql.SQLException.class, failure.getMostSpecificCause());
            assertEquals(3819, ((java.sql.SQLException) failure.getMostSpecificCause()).getErrorCode());
        }
        assertEquals(before, jdbc.queryForMap(ledger));
    }

    @Test void fullMonthlyApprovalStillReservesTheLastCharacterOnlyOnce() throws Exception {
        migrateLimits();
        allocate(450_000);
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        jdbc.update("UPDATE translation_month_control SET character_limit=450000,call_limit=15000");
        jdbc.update("UPDATE translation_nmt_allowance SET reserved=449999,day_reserved=14999");
        assertTrue(budget.available());
        try (var pool = Executors.newFixedThreadPool(4)) {
            var calls = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(i -> pool.submit(() -> budget.reserve(List.of("가")))).toList();
            int permitted = 0;
            for (var call : calls) if (call.get()) permitted++;
            assertEquals(1, permitted);
        }
        assertEquals(450_000, used());
        assertFalse(budget.available());
        assertFalse(at("2026-12-29T08:02:00Z").reserve(List.of("x")));
        assertEquals(450_000, used());
    }

    @Test void closedByDefaultAndNeverAutomaticallyReplenished() {
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        allocate(10);
        assertTrue(budget.available());
        assertFalse(at("2026-12-01T05:00:00Z").reserve(List.of("a")));
        assertFalse(at("2026-12-31T23:59:45Z").reserve(List.of("a")));
        assertFalse(at("2027-01-01T08:05:00Z").reserve(List.of("a")));
        assertEquals(0, used());
    }

    @Test void countsUnicodeCodePointsIncludingWhitespaceAndAllFields() {
        allocate(3);
        assertFalse(budget.reserve(List.of("")));
        assertFalse(budget.reserve(List.of("가\uD83C")));
        assertFalse(budget.reserve(List.of("가 ", "🌲a")));
        assertTrue(budget.reserve(List.of("가 ", "🌲")));
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        assertEquals(3, used());
    }

    @Test void adminRollbackDoesNotRefundDispatchedRequests() {
        allocate(3);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            assertTrue(budget.reserve(List.of("한글명")));
            status.setRollbackOnly();
        });
        assertEquals(3, used());
        assertFalse(budget.reserve(List.of("a")));
    }

    @Test void simultaneousRequestsShareOneCeiling() throws Exception {
        allocate(6);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<Boolean>> calls = java.util.stream.IntStream.range(0, 8)
                    .mapToObj(i -> pool.submit(() -> budget.reserve(List.of("한글명")))).toList();
            int permitted = 0;
            for (var call : calls) if (call.get()) permitted++;
            assertEquals(2, permitted);
        }
        assertEquals(6, used());
    }

    @Test void simultaneousDayChangeResetsOnlyDailyUsageAndOnlyOnce() throws Exception {
        allocate(30_000);
        jdbc.update("UPDATE translation_nmt_allowance SET reserved=15000, day_reserved=15000");
        try (var pool = Executors.newFixedThreadPool(5)) {
            List<Future<Boolean>> calls = java.util.stream.IntStream.range(0, 10)
                    .mapToObj(i -> pool.submit(() -> budget.reserve(List.of("가".repeat(3000))))).toList();
            int permitted = 0;
            for (var call : calls) if (call.get()) permitted++;
            assertEquals(5, permitted);
        }
        assertFalse(budget.available());
        assertEquals(30_000, used());
        assertEquals(15_000, jdbc.queryForObject("SELECT day_reserved FROM translation_nmt_allowance", Integer.class));
        assertFalse(at("2026-12-29T08:02:00Z").reserve(List.of("abc")));
        assertEquals(30_000, used());
        assertEquals(15_000, jdbc.queryForObject("SELECT day_reserved FROM translation_nmt_allowance", Integer.class));
    }

    @Test void unverifiedLegacyMonthIsNotAutomaticallyGrantedANewDay() {
        jdbc.update("INSERT INTO translation_nmt_allowance VALUES('2026-12',400000,2000,NULL,NULL)");
        assertFalse(budget.available());
        assertFalse(budget.reserve(List.of("a")));
        assertEquals(2_000, used());
    }
}
