package com.example.platform.analytics;

import com.example.platform.analytics.api.AnalyticsController;
import com.example.platform.analytics.app.*;
import com.example.platform.analytics.infrastructure.*;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.*;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AnalyticsCompositionPostgresTest extends PostgresTestContainerSupport {
    static JdbcTemplate jdbc;
    @EnableScheduling static class Scheduling {}
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(jdbcUrl(), username(), password()).schemas("public").defaultSchema("public")
                .locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl(), username(), password()));
        assertThat(jdbc.queryForObject("SELECT to_regclass('analytics.user_profile') IS NOT NULL", Boolean.class)).isTrue();
    }
    @BeforeEach void clean() {
        for (String table : new String[]{"user_behavior_event", "user_profile", "user_segment", "user_habits"}) jdbc.update("DELETE FROM analytics." + table + " WHERE tenant_id = ?", "tenant");
    }
    ApplicationContextRunner runner() {
        return new ApplicationContextRunner().withUserConfiguration(AnalyticsConfiguration.class, Scheduling.class)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withBean(com.example.platform.identity.api.authorization.CanonicalActorResolver.class,
                        () -> java.util.Optional::empty)
                .withBean(TaskScheduler.class, () -> mock(TaskScheduler.class));
    }
    ApplicationContextRunner persistent() {
        return runner().withPropertyValues("app.analytics.enabled=true").withBean(JdbcTemplate.class, () -> jdbc);
    }
    @Test void defaultAndDisabledDoNotWriteOrScheduleEvenWithOtherFlags() {
        for (String flag : new String[]{"", "app.analytics.enabled=false"}) {
            runner().withPropertyValues(flag, "app.analytics.scheduler.enabled=true", "app.analytics.persistence=invalid")
                    .withBean(JdbcTemplate.class, () -> jdbc).run(c -> {
                        assertThat(c).hasNotFailed().doesNotHaveBean(AnalyticsController.class).doesNotHaveBean(BehaviorEventService.class);
                        assertThat(c.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
                        assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_behavior_event", Long.class)).isZero();
                    });
        }
    }
    @Test void jdbcIsTheSingleDefaultAndTimedRebuildUsesSameDurableBackend() {
        persistent().withPropertyValues("app.analytics.scheduler.enabled=true", "app.analytics.scheduler.tenants=tenant").run(c -> {
            assertThat(c).hasNotFailed().hasSingleBean(UserProfileRepository.class).hasSingleBean(UserBehaviorEventRepository.class)
                    .hasSingleBean(UserHabitsRepository.class).hasSingleBean(UserSegmentRepository.class);
            assertThat(c.getBean(UserProfileRepository.class)).isInstanceOf(JdbcUserProfileRepository.class);
            var profiles = c.getBean(UserProfileService.class);
            profiles.getOrCreateProfile("tenant", "actor");
            var events = c.getBean(BehaviorEventService.class);
            events.ingestEvent("tenant", "actor", "USE", "edit", "timeline", "resource", Map.of());
            assertThat(events.findEventsByTenantAndUser("tenant", "actor", 10)).hasSize(1);
            var tasks = c.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
            assertThat(tasks).hasSize(2);
            tasks.forEach(task -> task.getTask().getRunnable().run());
            assertThat(jdbc.queryForObject("SELECT total_actions FROM analytics.user_profile WHERE tenant_id='tenant'", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_segment", Integer.class)).isEqualTo(6);
            assertThat(c.getBean(UserProfileRepository.class).findByTenantIdAndUserId("tenant", "actor").orElseThrow().totalActions()).isEqualTo(1);
        });
        persistent().run(c -> {
            assertThat(c.getBean(BehaviorEventService.class).findEventsByTenantAndUser("tenant", "actor", 10)).hasSize(1);
            assertThat(c.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks()).isEmpty();
        });
    }
    @Test void memoryRequiresExplicitSupportedProfileAndNeverWritesDatabase() {
        for (String profile : new String[]{"dev", "test"}) {
            persistent().withPropertyValues("app.analytics.persistence=memory", "spring.profiles.active=" + profile).run(c -> {
                assertThat(c).hasNotFailed().hasSingleBean(UserProfileRepository.class).doesNotHaveBean(JdbcUserProfileRepository.class);
                c.getBean(BehaviorEventService.class).ingestEvent("tenant", "actor", "USE", "edit", null, null, Map.of());
                assertThat(c.getBean(BehaviorEventService.class).findEventsByTenantAndUser("tenant", "actor", 10)).hasSize(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_behavior_event", Long.class)).isZero();
            });
        }
        for (String profile : new String[]{"prod", "dev,prod", ""}) {
            runner().withPropertyValues("app.analytics.enabled=true", "app.analytics.persistence=memory", "spring.profiles.active=" + profile)
                    .run(c -> assertThat(c).hasFailed());
        }
    }
    @Test void missingInvalidAndConflictingBackendFailWithoutFallback() {
        runner().withPropertyValues("app.analytics.enabled=true", "spring.profiles.active=test").run(c -> assertThat(c).hasFailed());
        persistent().withPropertyValues("app.analytics.persistence=unknown").run(c -> assertThat(c).hasFailed());
        persistent().withBean("competingProfile", UserProfileRepository.class, InMemoryUserProfileRepository::new,
                definition -> definition.setPrimary(true)).run(c -> assertThat(c).hasFailed());
        // An unrelated search_path cannot hide V2's explicitly qualified analytics tables.
        var alternate = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl() + (jdbcUrl().contains("?") ? "&" : "?")
                + "currentSchema=missing_analytics_schema", username(), password()));
        runner().withPropertyValues("app.analytics.enabled=true").withBean(JdbcTemplate.class, () -> alternate)
                .run(c -> assertThat(c).hasNotFailed());
        var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("ALTER TABLE analytics.user_segment RENAME TO unavailable_user_segment");
            persistent().run(c -> {
                assertThat(c).hasFailed();
                assertThat(c.getStartupFailure()).hasRootCauseInstanceOf(java.sql.SQLException.class);
            });
        });
        persistent().run(c -> assertThat(c).hasNotFailed().hasSingleBean(JdbcUserSegmentRepository.class));
    }
    @Test void segmentIdentityCannotBeReassignedAcrossTenants() {
        persistent().run(c -> {
            var repo = c.getBean(UserSegmentRepository.class);
            var before = new com.example.platform.analytics.domain.UserSegment("one", "tenant", "active",
                    "description", Map.of(), java.util.List.of("member"), 1, java.time.Instant.EPOCH);
            repo.save(before);
            var stored = repo.findByTenantIdAndSegmentId("tenant", "one").orElseThrow();
            var conflict = new com.example.platform.analytics.domain.UserSegment("one", "other", "foreign",
                    "other", Map.of(), java.util.List.of(), 0, java.time.Instant.EPOCH);
            assertThatThrownBy(() -> repo.save(conflict)).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThat(repo.findByTenantIdAndSegmentId("tenant", "one")).contains(stored);
            assertThat(repo.findByTenantIdAndSegmentId("other", "one")).isEmpty();
        });
    }
    @Test void persistenceFailureRollsBackAndRecoveryKeepsSameBackend() {
        persistent().withPropertyValues("app.analytics.scheduler.enabled=false").run(c -> {
            var events = c.getBean(BehaviorEventService.class);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                events.ingestEvent("tenant", "actor", "USE", "edit", null, null, Map.of());
                jdbc.update("INSERT INTO analytics.user_behavior_event(event_id,tenant_id,user_id,event_type) VALUES ('invalid',null,'actor','USE')");
            })).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(events.findEventsByTenantAndUser("tenant", "actor", 10)).isEmpty();
            events.ingestEvent("tenant", "actor", "USE", "edit", null, null, Map.of());
            assertThat(events.findEventsByTenantAndUser("tenant", "actor", 10)).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_behavior_event", Long.class)).isEqualTo(1);
        });
    }
}
