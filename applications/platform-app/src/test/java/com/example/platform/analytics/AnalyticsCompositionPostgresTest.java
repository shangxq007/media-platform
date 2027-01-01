package com.example.platform.analytics;

import com.example.platform.analytics.nlq.infrastructure.NlqJdbcRepository;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.*;

class AnalyticsCompositionPostgresTest extends PostgresTestContainerSupport {
    static JdbcTemplate jdbc;
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(jdbcUrl(), username(), password()).schemas("public").defaultSchema("public")
                .locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(jdbcUrl(), username(), password()));
        assertThat(jdbc.queryForObject("SELECT to_regclass('analytics.user_profile') IS NOT NULL", Boolean.class)).isTrue();
    }
    @Test void reportReadsPreserveHistoricalProfilesAndCannotRestartProfiling() {
        for (String type : java.util.List.of("AnalyticsConfiguration", "api.AnalyticsController",
                "scheduler.AnalyticsRebuildJob", "scheduler.AnalyticsSchedule", "app.UserProfileService",
                "app.UserSegmentService", "app.UserHabitsService", "app.BehaviorEventService")) {
            assertThatThrownBy(() -> Class.forName("com.example.platform.analytics." + type))
                    .isInstanceOf(ClassNotFoundException.class);
        }
        jdbc.update("""
                insert into analytics.user_profile(profile_id, tenant_id, user_id, total_actions)
                values ('retained-profile', 'other-tenant', 'actor', 17)
                """);
        var before = snapshot();
        var repository = new NlqJdbcRepository(jdbc);
        assertThat(repository.activeReports("tenant")).isEmpty();
        assertThat(repository.findReport("tenant", "retained-profile")).isEmpty();
        assertThat(snapshot()).isEqualTo(before);
    }

    private java.util.List<String> snapshot() {
        return java.util.stream.Stream.of("user_behavior_event", "user_profile", "user_habits", "user_segment")
                .map(table -> jdbc.queryForObject("select coalesce(jsonb_agg(to_jsonb(t) order by to_jsonb(t)),"
                        + " '[]'::jsonb)::text from analytics." + table + " t", String.class)).toList();
    }
}
