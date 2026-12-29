package com.example.platform.payment.infrastructure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.platform.payment.app.PaymentTransactionAuthority;
import com.example.platform.payment.domain.ApplyWebhookCommand;
import com.example.platform.payment.domain.PaymentProvider;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.PaymentTransaction;
import com.example.platform.shared.commercial.Money;
import com.example.platform.shared.commercial.PrincipalRef;
import com.example.platform.shared.commercial.PrincipalType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaymentWebhookAdapterTest {
    private PaymentTransactionAuthority authority;
    private PaymentWebhookAdapter adapter;
    private StripePaymentProperties stripe;

    @BeforeEach
    void setUp() {
        authority = mock(PaymentTransactionAuthority.class);
        stripe = new StripePaymentProperties();
        stripe.setWebhookSecret("whsec_test");
        adapter = new PaymentWebhookAdapter(authority, stripe,
                new HyperswitchPaymentProperties());
    }

    @Test
    void invalidSignatureIsRejectedBeforeParsingOrWriting() {
        assertThrows(IllegalArgumentException.class,
                () -> adapter.handle("stripe", Map.of(), "{\"id\":\"evt_1\"}"));
        var refused = assertThrows(IllegalArgumentException.class,
                () -> adapter.handle("stripe", Map.of(), "not-json"));
        assertEquals("Webhook signature validation failed", refused.getMessage());
        org.mockito.Mockito.verifyNoInteractions(authority);
        verify(authority, never()).applyWebhook(any());
    }

    @Test
    void validSignatureUsesProviderEventIdentityAndDurableBinding() throws Exception {
        String body = """
                {"id":"evt_1","type":"payment.succeeded","version":7,"providerReference":"pi_1","status":"paid"}
                """;
        long timestamp = System.currentTimeMillis() / 1000L;
        Map<String, String> headers = Map.of("Stripe-Signature",
                "t=" + timestamp + ",v1=" + hmac("whsec_test", timestamp + "." + body));
        PaymentTransaction transaction = transaction();
        when(authority.findByProviderReference("stripe", "pi_1")).thenReturn(Optional.of(transaction));
        when(authority.applyWebhook(any(ApplyWebhookCommand.class))).thenReturn(transaction);

        assertEquals(transaction, adapter.handle("stripe", headers, body));
        verify(authority).applyWebhook(org.mockito.ArgumentMatchers.argThat(command ->
                command.signatureVerified() && command.eventId().equals("evt_1")
                        && command.eventCursor() == 7 && command.transactionId().equals(transaction.transactionId())
                        && command.principal().equals(transaction.principal())));
    }

    @Test
    void hyperswitchHistoryVerifiesTheExactBodyWithoutAnOutboundProvider() throws Exception {
        var properties = new HyperswitchPaymentProperties();
        properties.setWebhookSecret("fixture");
        var historical = new PaymentWebhookAdapter(authority, stripe, properties);
        String body = """
                {"event_id":"evt_h","type":"payment_succeeded","payment_id":"pay_h","status":"succeeded",
                 "metadata":{"tenant_id":"tenant-1","user_id":"user-1","checkout_session_id":"checkout-1"}}
                """;
        var headers = Map.of("x-hmac-sha256", hmac("fixture", body));
        assertThrows(IllegalArgumentException.class, () -> historical.handle("hyperswitch", headers, body + " "));
        org.mockito.Mockito.verifyNoInteractions(authority);
        var binding = transaction("hyperswitch", "pay_h");
        when(authority.findByProviderReference("hyperswitch", "pay_h")).thenReturn(Optional.of(binding));
        historical.handle("hyperswitch", headers, body);
        verify(authority).applyWebhook(org.mockito.ArgumentMatchers.argThat(command ->
                command.signatureVerified() && command.providerCode().equals("hyperswitch")
                        && command.providerReference().equals("pay_h") && command.principal().equals(binding.principal())
                        && command.eventId().equals("evt_h") && command.state() == PaymentState.SETTLED));
    }

    @Test
    void unknownProviderFailsClosed() {
        assertThrows(IllegalArgumentException.class,
                () -> adapter.handle("unknown", Map.of(), "{}"));
    }

    @Test
    void retainedChannelsLoadTheirProductionConstructorsWithoutSubmittingAnything() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withPropertyValues("platform.payment.stripe.enabled=true", "platform.payment.stripe.secret-key=test",
                        "platform.payment.hyperswitch.enabled=true", "platform.payment.hyperswitch.api-key=test")
                .withBean(PaymentTransactionAuthority.class, () -> authority)
                .withUserConfiguration(PaymentConfiguration.class, PaymentWebhookAdapter.class,
                        StripeHttpPaymentProvider.class, HyperswitchHttpPaymentProvider.class)
                .run(context -> {
                    assertEquals(null, context.getStartupFailure());
                    assertEquals(java.util.Set.of("stripe", "hyperswitch"),
                            context.getBeansOfType(PaymentProvider.class).values().stream()
                                    .map(provider -> provider.code().value()).collect(java.util.stream.Collectors.toSet()));
                    org.mockito.Mockito.verifyNoInteractions(authority);
                });
    }

    @Test
    void disabledChannelsHaveNoOutboundProviderAndUnsignedOptInCannotBypassVerification() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withPropertyValues("platform.payment.stripe.enabled=false",
                        "platform.payment.hyperswitch.enabled=false",
                        "platform.payment.webhook.allow-unsigned=true")
                .withBean(PaymentTransactionAuthority.class, () -> authority)
                .withUserConfiguration(PaymentConfiguration.class, PaymentWebhookAdapter.class,
                        StripeHttpPaymentProvider.class, HyperswitchHttpPaymentProvider.class)
                .run(context -> {
                    assertEquals(null, context.getStartupFailure());
                    assertEquals(0, context.getBeansOfType(PaymentProvider.class).size());
                    var receiver = context.getBean(PaymentWebhookAdapter.class);
                    for (String channel : List.of("stripe", "hyperswitch")) {
                        assertThrows(IllegalArgumentException.class,
                                () -> receiver.handle(channel, Map.of(), "{}"));
                    }
                    org.mockito.Mockito.verifyNoInteractions(authority);
                });
    }

    @Test
    void historicalCallbackRequiresAValidSignatureAndAnExistingBindingWithoutEchoingIt() throws Exception {
        var historical = new PaymentWebhookAdapter(authority, stripe, new HyperswitchPaymentProperties());
        String body = """
                {"id":"evt_1","type":"payment.succeeded","version":7,"providerReference":"pi_1","status":"paid"}
                """;
        long timestamp = Instant.now().getEpochSecond();
        var headers = Map.of("Stripe-Signature", "t=" + timestamp + ",v1=" +
                hmac("whsec_test", timestamp + "." + body));
        assertThrows(IllegalArgumentException.class, () -> historical.handle("stripe", headers, body + " "));
        org.mockito.Mockito.verifyNoInteractions(authority);
        assertThrows(IllegalStateException.class, () -> historical.handle("stripe", headers, body));
        verify(authority, never()).applyWebhook(any());
        when(authority.findByProviderReference("stripe", "pi_1")).thenReturn(Optional.of(transaction()));
        when(authority.applyWebhook(any())).thenReturn(transaction());
        var controller = new com.example.platform.payment.api.PaymentWebhookController(historical);
        var response = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/webhooks/payments/stripe")
                        .header("Stripe-Signature", headers.get("Stripe-Signature"))
                        .contentType("application/json").content(body)).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("", response.getContentAsString());
        var captor = org.mockito.ArgumentCaptor.forClass(ApplyWebhookCommand.class);
        verify(authority).applyWebhook(captor.capture());
        var applied = captor.getValue();
        assertEquals(transaction().principal(), applied.principal());
        assertEquals(transaction().transactionId(), applied.transactionId());
        assertEquals(PaymentState.SETTLED, applied.state());
        assertEquals("evt_1", applied.eventId());
        assertEquals(7, applied.eventCursor());
    }

    @Test
    void signedConflictingMetadataCannotRedirectAHistoricalBinding() throws Exception {
        var historical = new PaymentWebhookAdapter(authority, stripe, new HyperswitchPaymentProperties());
        when(authority.findByProviderReference("stripe", "pi_1")).thenReturn(Optional.of(transaction()));
        long timestamp = Instant.now().getEpochSecond();
        for (String key : List.of("tenant_id", "user_id", "checkout_session_id")) {
            String body = """
                    {"id":"evt_1","type":"payment.succeeded","providerReference":"pi_1","metadata":{"%s":"other"}}
                    """.formatted(key);
            var headers = Map.of("Stripe-Signature", "t=" + timestamp + ",v1=" +
                    hmac("whsec_test", timestamp + "." + body));
            assertThrows(IllegalStateException.class, () -> historical.handle("stripe", headers, body));
        }
        verify(authority, never()).applyWebhook(any());
    }

    private static PaymentTransaction transaction() {
        return transaction("stripe", "pi_1");
    }

    private static PaymentTransaction transaction(String provider, String reference) {
        PrincipalRef principal = PrincipalRef.tenantScoped("tenant-1", PrincipalType.USER, "user-1");
        return new PaymentTransaction("txn-1", principal, "order-1", "checkout-1", provider,
                reference, "https://pay", new Money(100, "USD"), PaymentState.PENDING,
                null, new Money(0, "USD"), new Money(0, "USD"), 2, "commerce", "trace",
                Instant.EPOCH, Instant.EPOCH);
    }

    static String hmac(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(
                payload.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
