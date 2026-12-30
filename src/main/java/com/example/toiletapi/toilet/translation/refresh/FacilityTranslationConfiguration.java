package com.example.toiletapi.toilet.translation.refresh;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "facility-translation", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(FacilityTranslationSettings.class)
class FacilityTranslationConfiguration {
    private static final Logger log = LoggerFactory.getLogger(FacilityTranslationConfiguration.class);
    private static final ZoneId PACIFIC = ZoneId.of("America/Los_Angeles");
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("facility-translation").factory());
    private final FacilityTranslationQueue queue;
    private final FacilityTranslationRefresh refresh;
    private final MeterRegistry metrics;
    private final boolean externalEnabled;
    private final boolean configured;
    private final boolean cacheEnabled;
    private final TranslationCharacterBudget budget;
    private final BooleanSupplier callsRemaining;
    // Accessed only by the single-threaded poller. Never pause local work or display groups.
    private Instant externalResumeAt = Instant.MIN;

    FacilityTranslationConfiguration(JdbcTemplate jdbc, PlatformTransactionManager manager,
            ToiletTranslationRepository repository, ToiletTranslationService service,
            Optional<FacilityTranslationProvider> provider, FacilityTranslationSettings settings,
            @Value("${web-cache.enabled:false}") boolean cacheEnabled, MeterRegistry metrics,
            TranslationCharacterBudget budget) {
        this.queue = new FacilityTranslationQueue(jdbc, new TransactionTemplate(manager), repository, service, settings);
        this.refresh = new FacilityTranslationRefresh(queue, provider.orElse(null), budget);
        this.budget = budget;
        this.metrics = metrics;
        this.externalEnabled = provider.isPresent();
        this.configured = settings.configured();
        this.cacheEnabled = cacheEnabled;
        // Only checked after LIMIT. ready(true) also requires another due job, which
        // may not exist when the last job failed to reserve its remaining characters.
        this.callsRemaining = () -> Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM facility_translation_usage
                               WHERE id=1 AND total_calls<? AND (budget_day<>UTC_DATE() OR day_calls<?))
                """, Boolean.class, settings.totalCalls(), settings.dailyCalls()));
    }

    boolean canStart() {
        return cacheEnabled && (!externalEnabled || configured);
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!canStart()) {
            log.warn("Facility translation paused: check provider configuration, call limits and cache delivery");
            return;
        }
        // Keep slow translation calls off Spring's shared cache and notification scheduler.
        executor.scheduleWithFixedDelay(this::poll, 5, 5, TimeUnit.SECONDS);
    }

    void poll() {
        poll(Instant.now());
    }

    void poll(Instant now) {
        try {
            boolean external = externalEnabled && !now.isBefore(externalResumeAt)
                    && queue.ready(true) && budget.available();
            if (!external && !queue.ready(false)) return;
            if (!queue.installed()) {
                metrics.counter("facility.translation.paused", "reason", "triggers").increment();
                return;
            }
            // Empty the local backlog in small batches. Never make a second provider
            // attempt on the same tick, even if the first request was deferred.
            int limit = external ? 1 : 5;
            for (int i = 0; i < limit; i++) {
                var result = refresh.runOne(external);
                if (result.isEmpty()) break;
                // A small positive balance can still be too short for one language.
                // Avoid spending address lookups on each next job until Pacific reset.
                // UTC call exhaustion stays governed by queue.ready(true).
                if (external && result.get() == FacilityTranslationQueue.Outcome.LIMIT
                        && callsRemaining.getAsBoolean() && budget.available()) {
                    externalResumeAt = now.atZone(PACIFIC).toLocalDate().plusDays(1)
                            .atStartOfDay(PACIFIC).toInstant().plusSeconds(60);
                }
                metrics.counter("facility.translation.jobs", "result", result.get().name()).increment();
            }
        } catch (RuntimeException failed) {
            // A lease expires automatically. Never log input, SQL parameters or provider errors.
            metrics.counter("facility.translation.errors").increment();
            log.warn("Facility translation postponed ({})", failed.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() { executor.shutdownNow(); }
}
