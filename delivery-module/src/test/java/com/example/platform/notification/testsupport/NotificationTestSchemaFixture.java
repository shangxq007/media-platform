package com.example.platform.notification.testsupport;

import org.jooq.DSLContext;

/** Test cleanup in a disposable database migrated by the controlled application owner. */
public final class NotificationTestSchemaFixture {
    private NotificationTestSchemaFixture() {}

    public static void truncate(DSLContext dsl) {
        dsl.execute("""
            TRUNCATE TABLE
                notification.notification_user_inbox,
                notification.notification_delivery_record,
                notification.notification_preference,
                notification.notification_delivery,
                notification.notification_record,
                notification.notification_channel_binding,
                notification.notification_subscription,
                notification.notification_template,
                notification.notification_event_definition,
                notification.notification_event
            RESTART IDENTITY
        """);
    }
}
