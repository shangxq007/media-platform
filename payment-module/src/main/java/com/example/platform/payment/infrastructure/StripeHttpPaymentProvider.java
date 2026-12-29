package com.example.platform.payment.infrastructure;

import com.example.platform.payment.domain.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Historical Stripe session verification, callbacks and refund reconciliation. Active when {@code platform.payment.stripe.enabled=true}.
 */
@Component
@ConditionalOnProperty(prefix = "platform.payment.stripe", name = "enabled", havingValue = "true")
public class StripeHttpPaymentProvider implements PaymentProvider {


    private final StripePaymentProperties properties;
    private final HttpClient httpClient;

    @org.springframework.beans.factory.annotation.Autowired
    public StripeHttpPaymentProvider(StripePaymentProperties properties) {
        this(properties, HttpClient.newHttpClient());
    }

    /** Package-private constructor for testing — allows injecting a mock/stub HttpClient. */
    StripeHttpPaymentProvider(StripePaymentProperties properties, HttpClient httpClient) {
        this.properties = properties;
        this.httpClient = httpClient;
    }

    @Override
    public ProviderCode code() {
        return new ProviderCode("stripe");
    }

    @Override
    public PaymentVerificationResult verifyPayment(ProviderVerificationRequest command) {
        String ref = command.providerReference();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.stripe.com/v1/checkout/sessions/" + ref))
                    .header("Authorization", "Bearer " + properties.getSecretKey())
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                return new PaymentVerificationResult(false, "http_" + response.statusCode(), PaymentState.PENDING);
            }
            var session = WebhookPayloadSupport.readObject(response.body());
            String paymentStatus = session.path("payment_status").textValue();
            boolean paid = ref.equals(session.path("id").textValue())
                    && "paid".equalsIgnoreCase(paymentStatus)
                    && "complete".equalsIgnoreCase(session.path("status").textValue());
            return new PaymentVerificationResult(paid,
                    paymentStatus != null ? paymentStatus : "unknown",
                    paid ? PaymentState.SETTLED : PaymentState.PENDING);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return new PaymentVerificationResult(false, "error", PaymentState.PENDING);
        }
    }

    @Override
    public ProviderRefundResult refund(ProviderRefundRequest command) {
        try {
            String encoded = "payment_intent=" + encode(command.originalCaptureReference())
                    + "&amount=" + command.amount().amountMinor();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.stripe.com/v1/refunds"))
                    .header("Authorization", "Bearer " + properties.getSecretKey())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .header("Idempotency-Key", command.idempotencyKey())
                    .POST(HttpRequest.BodyPublishers.ofString(encoded)).build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) return new ProviderRefundResult(false, null, "http_" + response.statusCode());
            return WebhookPayloadSupport.refundResult(command, response.body(), "payment_intent", "id");
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("Stripe refund failed", failure);
        }
    }

    @Override
    public WebhookParseResult parseWebhook(Map<String, String> headers, String body) {
        return WebhookPayloadSupport.parseCommerceWebhook(body);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
