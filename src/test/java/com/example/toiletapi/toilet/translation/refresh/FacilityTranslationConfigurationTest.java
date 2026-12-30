package com.example.toiletapi.toilet.translation.refresh;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.example.toiletapi.toilet.translation.ToiletTranslationRepository;
import com.example.toiletapi.toilet.translation.ToiletTranslationService;
import com.example.toiletapi.toilet.translation.TranslationCharacterBudget;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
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
}
