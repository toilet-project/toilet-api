package com.example.toiletapi.toilet.translation.refresh;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class FacilityTranslationConfigurationTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(FacilityTranslationConfiguration.class, FacilityTranslationProvider.class)
            .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
            .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
            .withBean(ToiletTranslationRepository.class, () -> mock(ToiletTranslationRepository.class))
            .withBean(ToiletTranslationService.class, () -> mock(ToiletTranslationService.class))
            .withBean(TranslationCharacterBudget.class, () -> mock(TranslationCharacterBudget.class))
            .withBean(ObjectMapper.class, () -> new ObjectMapper())
            .withBean(SimpleMeterRegistry.class, () -> new SimpleMeterRegistry());

    private final ApplicationContextRunner enabled = context.withPropertyValues(
            "facility-translation.enabled=true", "web-cache.enabled=true",
            "facility-translation.external-enabled=true",
            "facility-translation.google-key=google-sample", "facility-translation.juso-key=juso-sample",
            "facility-translation.daily-calls=5",
            "facility-translation.total-calls=10");

    @Test void noProviderOrWorkerByDefault() {
        context.run(app -> assertThat(app).hasNotFailed().doesNotHaveBean(FacilityTranslationConfiguration.class)
                .doesNotHaveBean(FacilityTranslationProvider.class));
    }

    @Test void localWorkerHasNoProviderEvenIfKeysAndBudgetsArePresent() {
        enabled.withPropertyValues("facility-translation.external-enabled=false").run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(FacilityTranslationProvider.class);
            assertThat(app.getBean(FacilityTranslationConfiguration.class).canStart()).isTrue();
        });
        context.withPropertyValues("facility-translation.enabled=true", "web-cache.enabled=true").run(app -> {
            assertThat(app).hasNotFailed().doesNotHaveBean(FacilityTranslationProvider.class);
            assertThat(app.getBean(FacilityTranslationConfiguration.class).canStart()).isTrue();
        });
    }

    @Test void optInRequiresExplicitBudgetsAndRedactsProviderCredentials() {
        enabled.run(app -> {
            assertThat(app).hasNotFailed().hasSingleBean(FacilityTranslationProvider.class);
            assertThat(app.getBean(FacilityTranslationConfiguration.class).canStart()).isTrue();
            var settings = app.getBean(FacilityTranslationSettings.class);
            assertThat(settings.dailyCalls()).isEqualTo(5);
            assertThat(settings.totalCalls()).isEqualTo(10);
            assertThat(settings.toString()).doesNotContain("google-sample", "juso-sample");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"web-cache.enabled=false", "facility-translation.daily-calls=0",
            "facility-translation.total-calls=2",
            "facility-translation.google-key=", "facility-translation.juso-key="})
    void incompleteSetupKeepsWorkerPaused(String override) {
        enabled.withPropertyValues(override).run(app -> {
            assertThat(app).hasNotFailed();
            assertThat(app.getBean(FacilityTranslationConfiguration.class).canStart()).isFalse();
        });
    }

    @ParameterizedTest
    @CsvSource({
            "2026-12-30T23:30:00Z,2026-12-31T08:01:00Z",
            "2026-03-08T09:00:00Z,2026-03-09T07:01:00Z"
    })
    void insufficientPositiveCharacterBalanceDefersOnlyExternalJobsUntilPacificReset(
            String firstTick, String reset) {
        try (var queues = mockConstruction(FacilityTranslationQueue.class);
             var workers = mockConstruction(FacilityTranslationRefresh.class)) {
            enabled.run(app -> {
                var worker = app.getBean(FacilityTranslationConfiguration.class);
                var queue = queues.constructed().getFirst();
                var refresh = workers.constructed().getFirst();
                when(queue.ready(true)).thenReturn(true);
                when(queue.ready(false)).thenReturn(true);
                when(queue.installed()).thenReturn(true);
                when(app.getBean(TranslationCharacterBudget.class).available()).thenReturn(true);
                when(app.getBean(JdbcTemplate.class).queryForObject(
                        anyString(),eq(Boolean.class),eq(10L),eq(5))).thenReturn(true);
                when(refresh.runOne(true)).thenReturn(Optional.of(FacilityTranslationQueue.Outcome.LIMIT))
                        .thenReturn(Optional.of(FacilityTranslationQueue.Outcome.DONE));
                when(refresh.runOne(false)).thenReturn(Optional.of(FacilityTranslationQueue.Outcome.WAITING))
                        .thenReturn(Optional.empty());

                worker.poll(Instant.parse(firstTick));
                worker.poll(Instant.parse(reset).minusSeconds(1));
                verify(refresh).runOne(true);
                verify(refresh,times(2)).runOne(false);
                worker.poll(Instant.parse(reset));
                verify(refresh,times(2)).runOne(true);
            });
        }
    }

    @Test void exhaustedFacilityCallsResumeAtUtcResetWithoutWaitingForPacificMidnight() {
        try (var queues = mockConstruction(FacilityTranslationQueue.class);
             var workers = mockConstruction(FacilityTranslationRefresh.class)) {
            enabled.run(app -> {
                var worker = app.getBean(FacilityTranslationConfiguration.class);
                var queue = queues.constructed().getFirst();
                var refresh = workers.constructed().getFirst();
                when(queue.ready(true)).thenReturn(true,false,true);
                when(queue.installed()).thenReturn(true);
                when(app.getBean(TranslationCharacterBudget.class).available()).thenReturn(true);
                when(app.getBean(JdbcTemplate.class).queryForObject(
                        anyString(),eq(Boolean.class),eq(10L),eq(5))).thenReturn(false);
                when(refresh.runOne(true)).thenReturn(Optional.of(FacilityTranslationQueue.Outcome.LIMIT))
                        .thenReturn(Optional.of(FacilityTranslationQueue.Outcome.DONE));

                worker.poll(Instant.parse("2026-12-30T23:58:00Z"));
                worker.poll(Instant.parse("2026-12-30T23:59:00Z"));
                verify(refresh).runOne(true);
                worker.poll(Instant.parse("2026-12-31T00:00:00Z"));
                verify(refresh,times(2)).runOne(true);
            });
        }
    }
}
