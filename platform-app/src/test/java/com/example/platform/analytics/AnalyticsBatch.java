package com.example.platform.analytics;

import com.example.platform.analytics.app.*;
import com.example.platform.analytics.infrastructure.*;
import com.example.platform.analytics.scheduler.AnalyticsSchedule;
import java.util.Map;
import java.util.function.LongSupplier;
import org.springframework.context.ApplicationContext;
import static org.assertj.core.api.Assertions.assertThat;

public final class AnalyticsBatch {
    private AnalyticsBatch() {}
    public static void assertPersistence(ApplicationContext context) {
        assertThat(context.getBeansOfType(UserProfileRepository.class)).hasSize(1);
        assertThat(context.getBean(UserProfileRepository.class)).isInstanceOf(JdbcUserProfileRepository.class);
    }

    public static LongSupplier seed(ApplicationContext context) {
        var profiles = context.getBean(UserProfileService.class);
        profiles.getOrCreateProfile("batch-tenant", "actor");
        context.getBean(BehaviorEventService.class).ingestEvent("batch-tenant", "actor", "USE", "edit", null, null, Map.of());
        return () -> profiles.getOrCreateProfile("batch-tenant", "actor").totalActions();
    }

    public static String scheduler() { return AnalyticsSchedule.class.getName(); }
}
