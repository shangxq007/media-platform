package com.example.platform.payment.infrastructure;

import com.example.platform.payment.app.PaymentTransactionAuthority;
import com.example.platform.payment.domain.ApplyWebhookCommand;
import com.example.platform.payment.domain.PaymentProvider;
import com.example.platform.payment.domain.PaymentTransaction;
import com.example.platform.payment.domain.WebhookParseResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** Provider edge: verifies signatures and parses raw bodies before any Payment mutation. */
@Component
public class PaymentWebhookAdapter {
    private final Map<String, PaymentProvider> providers;
    private final PaymentTransactionAuthority authority;
    private final StripePaymentProperties stripeProperties;
    private final HyperswitchPaymentProperties hyperswitchProperties;

    public PaymentWebhookAdapter(List<PaymentProvider> providers, PaymentTransactionAuthority authority,
                                 StripePaymentProperties stripeProperties,
                                 HyperswitchPaymentProperties hyperswitchProperties) {
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(
                provider -> provider.code().value(), provider -> provider));
        this.authority = authority;
        this.stripeProperties = stripeProperties;
        this.hyperswitchProperties = hyperswitchProperties;
    }

    public PaymentTransaction handle(String providerCode, Map<String, String> headers, String body) {
        if (!verifySignature(providerCode, headers, body)) {
            throw new IllegalArgumentException("Webhook signature validation failed");
        }
        // Both channels use the same parser for signed callbacks on historical bindings.
        // Disabling outbound payments does not discard those callbacks.
        PaymentProvider provider = providers.get(providerCode);
        WebhookParseResult parsed = provider == null
                ? WebhookPayloadSupport.parseCommerceWebhook(body) : provider.parseWebhook(headers, body);
        PaymentTransaction transaction = authority.findByProviderReference(
                        providerCode, parsed.providerReference())
                .orElseThrow(() -> new IllegalStateException("Webhook payment transaction binding not found"));
        if (parsed.tenantId() != null && !transaction.principal().tenantId().equals(parsed.tenantId())
                || parsed.userId() != null && !transaction.principal().principalId().equals(parsed.userId())
                || parsed.checkoutSessionId() != null && !transaction.checkoutSessionId().equals(parsed.checkoutSessionId())) {
            throw new IllegalStateException("Webhook metadata conflicts with the payment binding");
        }
        Instant receivedAt = Instant.now();
        Instant occurredAt = parsed.occurredAt() == null ? receivedAt : parsed.occurredAt();
        return authority.applyWebhook(new ApplyWebhookCommand(
                transaction.principal(), transaction.transactionId(), providerCode,
                parsed.eventId(), parsed.providerReference(), parsed.eventType(), parsed.eventCursor(),
                parsed.canonicalState(), sha256(body), transaction.version(), "provider-webhook",
                "verified provider event", "webhook:" + providerCode + ":" + parsed.eventId(),
                occurredAt, receivedAt, true));
    }

    private boolean verifySignature(String providerCode, Map<String, String> headers, String body) {
        if ("stripe".equals(providerCode)) {
            return StripeWebhookSignatureVerifier.verify(headers, body, stripeProperties.getWebhookSecret());
        }
        if ("hyperswitch".equals(providerCode)) {
            return HyperswitchWebhookSignatureVerifier.verify(headers, body,
                    hyperswitchProperties.getWebhookSecret());
        }
        return false;
    }

    private static String sha256(String body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(body.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
