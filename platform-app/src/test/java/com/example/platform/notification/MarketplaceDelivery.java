package com.example.platform.notification;

import com.example.platform.notification.domain.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;

/** Participating SQL effect and explicit failure control for replay tests. */
public final class MarketplaceDelivery {
    private final AtomicBoolean failOnce = new AtomicBoolean();

    public void failNext(boolean enabled) {
        failOnce.set(enabled);
    }

    @Bean
    NotificationProvider marketplaceDatabaseNotificationProvider(JdbcTemplate jdbc) {
        return new DatabaseNotificationProvider(jdbc);
    }

    /** Participating database effect; deliberately not proof of external provider execution. */
    private class DatabaseNotificationProvider implements NotificationProvider {
        private final JdbcTemplate jdbc;
        DatabaseNotificationProvider(JdbcTemplate jdbc){this.jdbc=jdbc;}
        public String channel(){return "MARKETPLACE_TEST";}
        public String providerCode(){return "marketplace-test-database";}
        public DeliveryResult send(DeliveryCommand c) {
            jdbc.update("insert into ep29c_notification_effect(event_id,attempts) values (?,1) on conflict(event_id) do update set attempts=ep29c_notification_effect.attempts+1",c.eventId());
            if(failOnce.compareAndSet(true,false))throw new IllegalStateException("Injected consumer failure after participating DB effect");
            return new DeliveryResult("SENT","{}");
        }
    }
}
