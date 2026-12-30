package com.example.toiletapi.toilet.translation;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

/** A shared, expiring allocation of verified free NMT usage. No allocation is created automatically. */
@Component
public class TranslationCharacterBudget {
    static final int DAILY_MAX = 15_000;
    static final int MONTHLY_MAX = 450_000;
    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    // The preview and the conditional write must use the very same admission rules.
    private static final String ELIGIBLE = """
             WHERE budget_month=:month AND allocation BETWEEN 1 AND :monthlyMax
               AND EXISTS (SELECT 1 FROM translation_month_control verified
                            WHERE verified.budget_month=:month
                              AND verified.character_limit BETWEEN 1 AND :monthlyMax
                              AND allocation <= verified.character_limit)
               AND reserved >= 0 AND reserved + :units <= allocation
               AND budget_day BETWEEN :firstDay AND :today
               AND day_reserved BETWEEN 0 AND :dailyMax AND day_reserved <= reserved
               AND (budget_day < :today OR day_reserved + :units <= :dailyMax)
            """;
    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final TransactionTemplate independent;

    @Autowired
    public TranslationCharacterBudget(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this(jdbc, manager, Clock.systemUTC());
    }

    TranslationCharacterBudget(JdbcTemplate jdbc, PlatformTransactionManager manager, Clock clock) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
        this.clock = clock;
        this.independent = new TransactionTemplate(manager);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        independent.setTimeout(4);
    }

    // Do not dispatch across Pacific midnight or while UTC and Pacific months differ.
    private LocalDate day() {
        Instant now = clock.instant();
        LocalDate pacific = now.minusSeconds(60).atZone(PACIFIC).toLocalDate();
        Instant latest = now.plusSeconds(60);
        return pacific.equals(latest.atZone(PACIFIC).toLocalDate())
                && YearMonth.from(pacific).equals(YearMonth.from(latest.atZone(ZoneOffset.UTC)))
                ? pacific : null;
    }

    private static Map<String, Object> parameters(LocalDate date, int units) {
        return Map.of("month", YearMonth.from(date).toString(), "firstDay", date.withDayOfMonth(1),
                "today", date, "units", units, "dailyMax", DAILY_MAX, "monthlyMax", MONTHLY_MAX);
    }

    public boolean available() {
        LocalDate today = day();
        if (today == null) return false;
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS(SELECT 1 FROM translation_nmt_allowance " + ELIGIBLE + ")",
                    parameters(today, 1), Boolean.class));
        } catch (DataAccessException unavailable) {
            return false;
        }
    }

    public boolean reserve(List<String> fields) {
        if (fields == null || fields.isEmpty()) return false;
        int units = 0;
        for (String field : fields) {
            if (field == null || field.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(field))
                return false;
            // NMT counts Unicode code points, including whitespace. Existing reservations
            // may have been measured in bytes and must never be reduced or rebased.
            int size = field.codePointCount(0, field.length());
            if (size > DAILY_MAX - units) return false;
            units += size;
        }
        LocalDate today = day();
        if (today == null) return false;
        var params = parameters(today, units);
        // One row and one write for both ceilings. Evaluate the old day before assigning
        // budget_day (MySQL evaluates SET left to right). Never refund a timeout.
        try {
            return Boolean.TRUE.equals(independent.execute(status -> jdbc.update("""
                    UPDATE translation_nmt_allowance
                       SET day_reserved=CASE WHEN budget_day=:today THEN day_reserved+:units ELSE :units END,
                           budget_day=:today, reserved=reserved+:units
                    """ + ELIGIBLE, params) == 1)) && today.equals(day());
        } catch (DataAccessException | TransactionException unavailable) {
            // Even an ambiguous commit must not lead to an unaccounted Google request.
            return false;
        }
    }
}
