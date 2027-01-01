package com.example.platform.notification.domain;

/** Internal transport evidence. An accepted trigger is not proof of recipient delivery. */
public record DeliveryResult(String status, String responsePayload, String providerMessageId) {
    public DeliveryResult(String status, String responsePayload) {
        this(status, responsePayload, null);
    }
}
