package com.example.platform.notification;

import com.example.platform.notification.app.NotificationRenderingService;
import com.example.platform.notification.app.NotificationEventHandler;
import com.example.platform.notification.domain.*;
import java.util.List;
import org.jooq.DSLContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import static org.mockito.Mockito.*;

/** Isolate external delivery only. The event handler and its writes are real. */
public final class OutputNotifications {
    private final NotificationProvider provider = mock(NotificationProvider.class);

    public OutputNotifications(AnnotationConfigApplicationContext context) {
        context.registerBean(NotificationRenderingService.class);
        context.registerBean(NotificationEventHandler.class, () -> new NotificationEventHandler(
                context.getBean(DSLContext.class), List.of(provider), context.getBean(NotificationRenderingService.class), null));
    }

    public void resetDelivery() {
        reset(provider);
        when(provider.channel()).thenReturn("TEST");
        when(provider.providerCode()).thenReturn("test");
        when(provider.send(any())).thenReturn(new DeliveryResult("SENT", "accepted"));
    }
}
