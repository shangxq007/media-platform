package com.example.platform.payment.infrastructure;

import com.example.platform.payment.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Historical Hyperswitch payment verification, callbacks and refund reconciliation.
 * Active when {@code platform.payment.hyperswitch.enabled=true}.
 */
@Component
@ConditionalOnProperty(prefix = "platform.payment.hyperswitch", name = "enabled", havingValue = "true")
public class HyperswitchHttpPaymentProvider implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(HyperswitchHttpPaymentProvider.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final HyperswitchPaymentProperties properties;
    private final HttpClient httpClient = HttpClient.newHttpClient();

    public HyperswitchHttpPaymentProvider(HyperswitchPaymentProperties properties) {
        this.properties = properties;
    }

    @Override
    public ProviderCode code() {
        return new ProviderCode("hyperswitch");
    }

    @Override
    public PaymentVerificationResult verifyPayment(ProviderVerificationRequest command) {
        String ref = command.providerReference();
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("providerReference is required");
        }
        try {
            String endpoint = trimTrailingSlash(properties.getBaseUrl()) + "/payments/" + ref;
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .header("api-key", properties.getApiKey())
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) {
                return new PaymentVerificationResult(false, "http_" + response.statusCode(), PaymentState.PENDING);
            }
            String status = extractJsonField(response.body(), "status");
            boolean paid = "succeeded".equalsIgnoreCase(status) || "charged".equalsIgnoreCase(status);
            return new PaymentVerificationResult(paid, status != null ? status : "unknown",
                    paid ? PaymentState.SETTLED : PaymentState.PENDING);
        } catch (Exception e) {
            log.warn("Hyperswitch verifyPayment failed for {}: {}", ref, e.getMessage());
            return new PaymentVerificationResult(false, "error", PaymentState.PENDING);
        }
    }

    @Override
    public ProviderRefundResult refund(ProviderRefundRequest command) {
        try {
            ObjectNode body = MAPPER.createObjectNode();
            body.put("payment_id", command.providerReference());
            body.put("refund_id", command.idempotencyKey());
            body.put("amount", command.amount().amountMinor());
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(trimTrailingSlash(properties.getBaseUrl()) + "/refunds"))
                    .header("Content-Type", "application/json")
                    .header("api-key", properties.getApiKey())
                    .header("x-idempotency-key", command.idempotencyKey())
                    .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body))).build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 400) return new ProviderRefundResult(false, null, "http_" + response.statusCode());
            String reference = extractJsonField(response.body(), "refund_id");
            if (reference == null) reference = extractJsonField(response.body(), "id");
            return new ProviderRefundResult(true, reference, extractJsonField(response.body(), "status"));
        } catch (Exception failure) {
            throw new IllegalStateException("Hyperswitch refund failed", failure);
        }
    }

    @Override
    public WebhookParseResult parseWebhook(Map<String, String> headers, String body) {
        return WebhookPayloadSupport.parseCommerceWebhook(body);
    }

    private static String trimTrailingSlash(String url) {
        if (url == null || url.isBlank()) {
            return "https://sandbox.hyperswitch.io";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String extractJsonField(String json, String field) {
        if (json == null) {
            return null;
        }
        String pattern = "\"" + field + "\":\"";
        int idx = json.indexOf(pattern);
        if (idx < 0) {
            pattern = "\"" + field + "\": \"";
            idx = json.indexOf(pattern);
        }
        if (idx < 0) {
            return null;
        }
        int start = idx + pattern.length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : null;
    }
}
