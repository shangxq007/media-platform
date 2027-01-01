@org.springframework.modulith.ApplicationModule(
        displayName = "Notification",
        allowedDependencies = {
            "artifact :: events", "audit-ports :: api", "outbox :: events",
            "outbox :: app", // OutboxBackedNotificationEventPublisher in platform-app
            "render :: events", "render :: domain", "shared :: web", "timeline :: events",
            "typedschema :: jooq-tables", "typedschema :: records",
            // NotificationInboxReadTest and persistence fixtures only. Enforced by ModularityTest.
            "shared :: postgres", "audit :: app", "observability :: context"
        })
package com.example.platform.notification;
