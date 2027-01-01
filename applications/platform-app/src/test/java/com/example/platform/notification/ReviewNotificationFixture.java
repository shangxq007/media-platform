package com.example.platform.notification;

import com.example.platform.notification.app.NotificationEventHandler;
import org.jooq.DSLContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Installs the real review collaborators without exposing their persistence classes. */
@org.springframework.modulith.NamedInterface("review-tests")
public final class ReviewNotificationFixture {
    private ReviewNotificationFixture() {}

    public static void install(AnnotationConfigApplicationContext context) {
        context.registerBean(NotificationEventHandler.class, () ->
                new NotificationEventHandler(context.getBean(DSLContext.class)));
    }
}
