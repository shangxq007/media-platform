package com.example.platform.notification.infrastructure;

import com.example.platform.notification.app.NotificationDeliveryRepository;
import com.example.platform.notification.domain.*;
import com.example.platform.notification.app.NotificationQueryService.SentNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

public class MockNotificationProvider implements NotificationProvider {
    private static final Logger log = LoggerFactory.getLogger(MockNotificationProvider.class);

    private final NotificationDeliveryRepository deliveryRepository;

    public MockNotificationProvider(NotificationDeliveryRepository deliveryRepository) {
        this.deliveryRepository = deliveryRepository;
    }

    @Override
    public String channel() {
        return "MOCK";
    }

    @Override
    public String providerCode() {
        return "mock-notification";
    }

    @Override
    public DeliveryResult send(DeliveryCommand command) {
        log.info("MockNotificationProvider: sending notification eventId={}, channel={}", command.eventId(), command.channel());
        SentNotification sent = new SentNotification(
                command.eventId(), command.channel(), command.subject(), command.body(),
                java.time.Instant.now());
        deliveryRepository.recordDelivery(sent);
        return new DeliveryResult("SENT", "{\"accepted\":true,\"channel\":\"MOCK\"}");
    }

    public List<SentNotification> getSentNotifications() {
        return deliveryRepository.recentDeliveries(100);
    }
}
