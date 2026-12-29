package com.example.platform.payment.infrastructure;

import com.example.platform.payment.domain.WebhookParseResult;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.ProviderRefundRequest;
import com.example.platform.payment.domain.ProviderRefundResult;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.time.Instant;
import java.util.Locale;

public final class WebhookPayloadSupport {
    private static final ObjectReader READER = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build().readerFor(JsonNode.class);

    private WebhookPayloadSupport() {}

    static JsonNode readObject(String body) {
        if (body == null || body.isBlank()) throw new IllegalArgumentException("Webhook body is required");
        JsonNode event;
        try {
            event = READER.readValue(body);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("Malformed payment webhook");
        }
        if (event == null || !event.isObject()) throw new IllegalArgumentException("Expected a webhook object");
        return event;
    }

    static ProviderRefundResult refundResult(ProviderRefundRequest request, String body,
                                             String paymentField, String refundField) {
        JsonNode result = readObject(body);
        String status = required("refund status", result.get("status"));
        String reference = consistent(result.get(refundField), result.get("id"));
        if (!"succeeded".equalsIgnoreCase(status)) {
            return new ProviderRefundResult(false, reference, status);
        }
        JsonNode amount = result.path("amount");
        if (!amount.isIntegralNumber() || !amount.canConvertToLong()
                || amount.longValue() != request.amount().amountMinor()
                || !request.amount().currency().equalsIgnoreCase(result.path("currency").textValue())
                || !request.originalCaptureReference().equals(result.path(paymentField).textValue())) {
            throw new IllegalStateException("Refund result does not match capture and money");
        }
        return new ProviderRefundResult(true, reference, status);
    }

    public static WebhookParseResult parseCommerceWebhook(String body) {
        JsonNode event = readObject(body);
        JsonNode nested = event.path("data").path("object");
        JsonNode object = nested.isObject() ? nested : event;
        JsonNode metadata = object.path("metadata");
        String id = required("provider event ID", event.get("eventId"), event.get("event_id"), event.get("id"));
        String type = required("event type", event.get("type"), event.get("eventType"));
        // A flat event's own ID never identifies the payment.
        String reference = required("provider reference", event.get("providerReference"),
                event.get("externalReference"), event.get("payment_id"), nested.get("payment_id"), nested.get("id"));
        long cursor = cursor(event);
        String payment = consistent(event.get("canonicalStatus"), event.get("status"), object.get("payment_status"));
        PaymentState state = canonicalState(type, payment, consistent(object.get("status")));
        return new WebhookParseResult(id, type, cursor, reference, state,
                cursor > 1_000_000_000L ? Instant.ofEpochSecond(cursor) : Instant.EPOCH,
                consistent(event.get("checkoutSessionId"), event.get("checkout_session_id"),
                        object.get("client_reference_id"), metadata.get("checkout_session_id")),
                consistent(event.get("tenantId"), event.get("tenant_id"), metadata.get("tenant_id")),
                consistent(event.get("userId"), event.get("user_id"), metadata.get("user_id")));
    }

    private static PaymentState canonicalState(String type, String payment, String detail) {
        String event = type.toLowerCase(Locale.ROOT);
        if (event.contains("refund")) return PaymentState.REFUNDED;
        PaymentState indicated = switch (event) {
            case "payment.succeeded", "payment_succeeded", "payment_intent.succeeded",
                    "checkout.session.async_payment_succeeded", "charge.succeeded",
                    "payment.paid", "payment.charged" -> PaymentState.SETTLED;
            case "payment.authorized", "payment_authorized" -> PaymentState.AUTHORIZED;
            case "payment.failed", "payment_failed", "payment_intent.payment_failed",
                    "checkout.session.async_payment_failed", "charge.failed" -> PaymentState.FAILED;
            case "payment.canceled", "payment.cancelled", "payment_cancelled",
                    "payment_intent.canceled", "checkout.session.expired" -> PaymentState.CANCELLED;
            default -> PaymentState.PENDING;
        };
        // A completed checkout can still be unpaid. Only a payment outcome can confirm it.
        String status = payment == null ? detail : payment;
        if (status == null) return indicated;
        return switch (status.toLowerCase(Locale.ROOT)) {
            case "unpaid", "pending", "processing", "open", "requires_payment_method",
                    "complete", "completed" -> PaymentState.PENDING;
            case "authorized", "authorised" -> PaymentState.AUTHORIZED;
            case "failed", "failure" -> PaymentState.FAILED;
            case "canceled", "cancelled", "expired" -> PaymentState.CANCELLED;
            case "paid", "succeeded", "charged", "settled" -> {
                boolean checkout = event.equals("checkout.session.completed")
                        || event.equals("checkout.session.async_payment_succeeded");
                if ((!checkout && indicated != PaymentState.SETTLED)
                        || (detail != null && !detail.equalsIgnoreCase(status)
                            && !(checkout && detail.equalsIgnoreCase("complete")))) {
                    throw new IllegalArgumentException("Inconsistent payment event");
                }
                yield PaymentState.SETTLED;
            }
            default -> throw new IllegalArgumentException("Unknown payment state");
        };
    }

    private static long cursor(JsonNode event) {
        for (String field : new String[]{"eventVersion", "version", "created", "timestamp"}) {
            JsonNode value = event.get(field);
            if (value == null || value.isNull()) continue;
            if (value.isIntegralNumber() || value.isTextual()) {
                try {
                    long cursor = Long.parseLong(value.asText());
                    if (cursor >= 0) return cursor;
                } catch (NumberFormatException invalid) {
                    // Do not fall back to an unrelated timestamp on a malformed version.
                }
            }
            throw new IllegalArgumentException("Invalid payment event cursor");
        }
        return 0L;
    }

    private static String required(String name, JsonNode... values) {
        String value = consistent(values);
        if (value == null) throw new IllegalArgumentException(name + " is required");
        return value;
    }

    private static String consistent(JsonNode... values) {
        String result = null;
        for (JsonNode value : values) {
            if (value == null || value.isNull()) continue;
            if (!value.isTextual() || value.textValue().isBlank()
                    || result != null && !result.equals(value.textValue())) {
                throw new IllegalArgumentException("Invalid or conflicting webhook field");
            }
            result = value.textValue();
        }
        return result;
    }
}
