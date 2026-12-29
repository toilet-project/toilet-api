package com.example.toiletapi.notification.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.toiletapi.notification.model.NotificationType;
import com.example.toiletapi.notification.model.UserNotification;
import com.example.toiletapi.notification.service.UserNotificationService;
import com.example.toiletapi.report.model.ToiletReport;
import com.example.toiletapi.toilet.model.Toilet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;

class NotificationVisibilityTest {
    @Test
    void privateReportDecisionsStayOutOfPagesCountsAndReadActionsWithoutLosingHistory() {
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(new DriverManagerDataSource(
                "jdbc:h2:mem:notification-visibility;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        factory.setPackagesToScan("com.example.toiletapi.notification.model", "com.example.toiletapi.report.model",
                "com.example.toiletapi.toilet.model");
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop"));
        factory.afterPropertiesSet();
        try (var em = factory.getObject().createEntityManager()) {
            var repository = new JpaRepositoryFactory(em).getRepository(UserNotificationRepository.class);
            var service = new UserNotificationService(repository);
            em.getTransaction().begin();
            var facility = Toilet.fromApprovedReport("가상 시설", null, null, null, null);
            em.persist(facility);
            var linked = ToiletReport.createOpenTimeCorrection(facility.getId(), 3L, "24시간", "가상 제보", "linked");
            var proposed = ToiletReport.quick(null, 3L, "NEW_FACILITY", "신규 시설", null, null, "가상 주소",
                    null, "가상 제보", "new", "submission", "fingerprint");
            em.persist(linked);
            em.persist(proposed);
            var decision = UserNotification.reportDecision(3L, linked.getId(), NotificationType.REPORT_APPROVED, facility.getName());
            em.persist(decision);
            em.persist(UserNotification.reportDecision(3L, proposed.getId(), NotificationType.REPORT_REJECTED, "신규 시설"));
            em.persist(UserNotification.reportDecision(4L, proposed.getId(), NotificationType.REPORT_REJECTED, "타인 시설"));
            em.flush();
            assertThat(repository.countByUserIdAndReadAtIsNull(3L)).isEqualTo(2);
            em.createQuery("update Toilet t set t.visibilityStatus='HIDDEN_PRIVATE' where t.id=:id")
                    .setParameter("id", facility.getId()).executeUpdate();
            em.clear();

            var page = service.mine(3L, false, 0, 1);
            assertThat(page.totalElements()).isEqualTo(1);
            assertThat(page.items()).singleElement().satisfies(item -> assertThat(item.message()).contains("신규 시설"));
            assertThat(repository.countByUserIdAndReadAtIsNull(3L)).isEqualTo(1);
            assertThatThrownBy(() -> service.markRead(3L, decision.getId())).isInstanceOf(IllegalArgumentException.class);
            service.markAllRead(3L);
            assertThat(service.mine(3L, true, 0, 10).items()).isEmpty();
            assertThat(repository.countByUserIdAndReadAtIsNull(4L)).isEqualTo(1);

            em.createQuery("update Toilet t set t.visibilityStatus='VISIBLE' where t.id=:id")
                    .setParameter("id", facility.getId()).executeUpdate();
            assertThat(service.mine(3L, true, 0, 10).items()).singleElement()
                    .satisfies(item -> assertThat(item.id()).isEqualTo(decision.getId()));
            em.getTransaction().rollback();
        } finally {
            factory.destroy();
        }
    }
}
