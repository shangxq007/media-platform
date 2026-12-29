package com.example.platform.payment.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Historical callback signatures. Each channel keeps its own wire format. */
final class PaymentWebhookSignatures {
    private static final long MAX_CLOCK_SKEW_SECONDS = 300;

    private PaymentWebhookSignatures() {}

    static boolean hyperswitch(Map<String, String> headers, String body, String webhookSecret) {
        if (webhookSecret == null || webhookSecret.isBlank() || body == null) {
            return false;
        }
        String signatureHeader = headerValue(headers, "X-Hmac-SHA256");
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        try {
            String expected = hmacHex(webhookSecret, body);
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    signatureHeader.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    static boolean stripe(Map<String, String> headers, String body, String webhookSecret) {
        if (webhookSecret == null || webhookSecret.isBlank() || body == null) {
            return false;
        }
        String signatureHeader = headerValue(headers, "Stripe-Signature");
        if (signatureHeader == null || signatureHeader.isBlank()) {
            return false;
        }
        String timestamp = null;
        String v1 = null;
        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                timestamp = trimmed.substring(2);
            } else if (trimmed.startsWith("v1=")) {
                v1 = trimmed.substring(3);
            }
        }
        if (timestamp == null || v1 == null) {
            return false;
        }
        try {
            long ts = Long.parseLong(timestamp);
            long now = System.currentTimeMillis() / 1000L;
            if (ts < now - MAX_CLOCK_SKEW_SECONDS || ts > now + MAX_CLOCK_SKEW_SECONDS) {
                return false;
            }
            String payload = timestamp + "." + body;
            String expected = hmacHex(webhookSecret, payload);
            return MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8),
                    v1.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static String headerValue(Map<String, String> headers, String name) {
        if (headers == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String hmacHex(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
