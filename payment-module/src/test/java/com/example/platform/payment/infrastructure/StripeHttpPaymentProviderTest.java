package com.example.platform.payment.infrastructure;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.payment.domain.PaymentVerificationResult;
import com.example.platform.payment.domain.ProviderRefundRequest;
import com.example.platform.payment.domain.PaymentProvider;
import com.example.platform.shared.commercial.Money;
import com.example.platform.payment.domain.PaymentState;
import com.example.platform.payment.domain.ProviderVerificationRequest;
import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import org.junit.jupiter.api.Test;

class StripeHttpPaymentProviderTest {

    // -------------------------------------------------------------------------
    // Stub infrastructure — avoids live network calls in unit tests
    // -------------------------------------------------------------------------

    /**
     * Minimal {@link HttpClient} skeleton. Subclass only needs to override {@link #send}.
     * All async/config methods throw UnsupportedOperationException or return empty defaults.
     */
    private abstract static class StubHttpClientBase extends HttpClient {
        @Override public Optional<CookieHandler> cookieHandler() { return Optional.empty(); }
        @Override public Optional<Duration> connectTimeout() { return Optional.empty(); }
        @Override public Redirect followRedirects() { return Redirect.NORMAL; }
        @Override public Optional<ProxySelector> proxy() { return Optional.empty(); }
        @Override public SSLContext sslContext() {
            try { return SSLContext.getDefault(); } catch (Exception e) { throw new RuntimeException(e); }
        }
        @Override public SSLParameters sslParameters() { return new SSLParameters(); }
        @Override public Optional<Authenticator> authenticator() { return Optional.empty(); }
        @Override public Version version() { return Version.HTTP_1_1; }
        @Override public Optional<Executor> executor() { return Optional.empty(); }
        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest req, BodyHandler<T> h) {
            throw new UnsupportedOperationException("stub");
        }
        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest req, BodyHandler<T> h, PushPromiseHandler<T> p) {
            throw new UnsupportedOperationException("stub");
        }
    }

    private static final class StubHttpResponse<T> implements HttpResponse<T> {
        private final int statusCode;
        private final T body;
        private final URI uri;

        StubHttpResponse(int statusCode, T body, URI uri) {
            this.statusCode = statusCode;
            this.body = body;
            this.uri = uri;
        }

        @Override public int statusCode() { return statusCode; }
        @Override public T body() { return body; }
        @Override public URI uri() { return uri; }
        @Override public HttpRequest request() { throw new UnsupportedOperationException("stub"); }
        @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(java.util.Map.of(), (a, b) -> true); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }

    /** Returns a stub HttpClient that always replies with the given status and body string. */
    private static HttpClient stubClient(int status, String responseBody) {
        return new StubHttpClientBase() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> handler)
                    throws IOException, InterruptedException {
                return (HttpResponse<T>) new StubHttpResponse<>(status, responseBody, request.uri());
            }
        };
    }

    /** Returns a stub HttpClient that always throws IOException on send. */
    private static HttpClient failingClient(String message) {
        return new StubHttpClientBase() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, BodyHandler<T> handler)
                    throws IOException {
                throw new IOException(message);
            }
        };
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static StripePaymentProperties propsWithKey(String secretKey) {
        StripePaymentProperties props = new StripePaymentProperties();
        props.setEnabled(true);
        props.setSecretKey(secretKey);
        return props;
    }

    private static ProviderVerificationRequest request(String reference) {
        return new ProviderVerificationRequest(reference, "verify-key", "trace-verify");
    }

    private static final String PAID_SESSION_JSON = """
            {"id":"cs_live_abc","object":"checkout.session",\
            "status":"complete","payment_status":"paid",\
            "client_reference_id":"chk_1"}""";

    private static final String UNPAID_SESSION_JSON = """
            {"id":"cs_live_abc","object":"checkout.session",\
            "status":"open","payment_status":"unpaid",\
            "client_reference_id":"chk_1"}""";

    private static final String EXPIRED_SESSION_JSON = """
            {"id":"cs_live_abc","object":"checkout.session",\
            "status":"expired","payment_status":"unpaid",\
            "client_reference_id":"chk_1"}""";

    private static final String NO_PAYMENT_REQUIRED_JSON = """
            {"id":"cs_live_abc","object":"checkout.session",\
            "status":"complete","payment_status":"no_payment_required"}""";

    // -------------------------------------------------------------------------
    // verifyPayment — early-return guards
    // -------------------------------------------------------------------------

    @Test
    void verifyPaymentReturnsFalseForNullReference() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, PAID_SESSION_JSON));

        assertThrows(IllegalArgumentException.class, () -> provider.verifyPayment(request(null)));
    }

    @Test
    void verifyPaymentReturnsFalseForBlankReference() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, PAID_SESSION_JSON));

        assertThrows(IllegalArgumentException.class, () -> provider.verifyPayment(request("   ")));
    }

    // -------------------------------------------------------------------------
    // verifyPayment — successful paid session
    // -------------------------------------------------------------------------

    @Test
    void verifyPaymentReturnsTrueWhenStatusCompleteAndPaymentStatusPaid() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, PAID_SESSION_JSON));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertTrue(result.verified());
        assertEquals("paid", result.externalState());
        assertEquals(PaymentState.SETTLED, result.canonicalState());
    }

    // -------------------------------------------------------------------------
    // verifyPayment — failure / unpaid / partial states all fail closed
    // -------------------------------------------------------------------------

    @Test
    void verifyPaymentReturnsFalseWhenPaymentStatusUnpaid() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, UNPAID_SESSION_JSON));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
        assertEquals("unpaid", result.externalState());
        assertEquals(PaymentState.PENDING, result.canonicalState());
    }

    @Test
    void verifyPaymentReturnsFalseWhenSessionExpired() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, EXPIRED_SESSION_JSON));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
        assertEquals(PaymentState.PENDING, result.canonicalState());
    }

    @Test
    void verifyPaymentReturnsFalseForNoPaymentRequiredStatus() {
        // "no_payment_required" is not a valid paid state — fail closed
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, NO_PAYMENT_REQUIRED_JSON));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
    }

    // -------------------------------------------------------------------------
    // verifyPayment — HTTP error codes
    // -------------------------------------------------------------------------

    @Test
    void verifyPaymentReturnsFalseOnHttp404() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"),
                stubClient(404, "{\"error\":{\"message\":\"No such checkout.session\"}}"));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_notfound"));

        assertFalse(result.verified());
        assertEquals("http_404", result.externalState());
        assertEquals(PaymentState.PENDING, result.canonicalState());
    }

    @Test
    void verifyPaymentReturnsFalseOnHttp401() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"),
                stubClient(401, "{\"error\":{\"message\":\"Invalid API key\"}}"));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
        assertEquals("http_401", result.externalState());
    }

    @Test
    void verifyPaymentReturnsFalseOnHttp500() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(500, "{\"error\":{\"message\":\"Server error\"}}"));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
        assertEquals("http_500", result.externalState());
    }

    // -------------------------------------------------------------------------
    // verifyPayment — network and parse failures
    // -------------------------------------------------------------------------

    @Test
    void verifyPaymentReturnsFalseOnNetworkException() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), failingClient("Connection refused"));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
        assertEquals("error", result.externalState());
        assertEquals(PaymentState.PENDING, result.canonicalState());
    }

    @Test
    void verifyPaymentReturnsFalseOnMalformedResponseBody() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, "not-json-at-all"));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        // payment_status will be null → not "paid" → verified=false, canonicalStatus="pending"
        assertFalse(result.verified());
        assertEquals(PaymentState.PENDING, result.canonicalState());
    }

    @Test
    void verifyPaymentReturnsFalseWhenPaymentStatusMissingFromResponse() {
        // status=complete but payment_status field absent — should not be treated as paid
        String incompleteJson = """
                {"id":"cs_live_abc","object":"checkout.session","status":"complete"}""";
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, incompleteJson));

        PaymentVerificationResult result = provider.verifyPayment(
                request("cs_live_abc"));

        assertFalse(result.verified());
    }

    // -------------------------------------------------------------------------
    // provider code
    // -------------------------------------------------------------------------

    private static PaymentProvider channel(boolean stripe, int status, String response) {
        HttpClient client = stubClient(status, response);
        if (stripe) return new StripeHttpPaymentProvider(propsWithKey("sk_test"), client);
        var properties = new HyperswitchPaymentProperties();
        properties.setApiKey("test");
        return new HyperswitchHttpPaymentProvider(properties, client);
    }

    @Test
    void onlyTheBoundTopLevelPaymentCanVerifyOnEitherChannel() {
        for (boolean stripe : new boolean[]{true, false}) {
            String outcome = stripe ? """
                    {"id":"pay","status":"complete","payment_status":"paid"}
                    """ : """
                    {"payment_id":"pay","status":"charged"}
                    """;
            assertTrue(channel(stripe, 200, outcome).verifyPayment(request("pay")).verified());
            assertFalse(channel(stripe, 200, outcome).verifyPayment(request("other")).verified());
            assertFalse(channel(stripe, 302, outcome).verifyPayment(request("pay")).verified());
            assertFalse(channel(stripe, 200, "{\"data\":" + outcome + "}").verifyPayment(request("pay")).verified());
        }
    }

    @Test
    void refundConfirmationRequiresPositiveStatusAndExactPaymentMoneyAndReference() {
        var refund = new ProviderRefundRequest("capture", "capture", new Money(50, "USD"), "key", "trace");
        for (boolean stripe : new boolean[]{true, false}) {
            String body = """
                    {"%s":"r1","%s":"capture","status":"succeeded","currency":"usd","amount":50}
                    """.formatted(stripe ? "id" : "refund_id", stripe ? "payment_intent" : "payment_id");
            var result = channel(stripe, 200, body).refund(refund);
            assertTrue(result.succeeded());
            assertEquals("r1", result.providerRefundReference());
            for (String status : java.util.List.of("pending", "failed", "cancelled")) {
                assertFalse(channel(stripe, 200, body.replace("succeeded", status)).refund(refund).succeeded());
            }
            for (int code : new int[]{302, 400, 503}) {
                assertFalse(channel(stripe, code, body).refund(refund).succeeded());
            }
            for (String invalid : java.util.List.of(body.replace("r1", ""), body.replace("50", "51"),
                    body.replace("50", "50.1"), body.replace("usd", "eur"), body.replace("capture", "other"),
                    "{\"metadata\":" + body + "}", body + body)) {
                assertThrows(IllegalStateException.class, () -> channel(stripe, 200, invalid).refund(refund));
            }
        }
    }

    @Test
    void codeReturnsStripe() {
        var provider = new StripeHttpPaymentProvider(
                propsWithKey("sk_test"), stubClient(200, "{}"));
        assertEquals("stripe", provider.code().value());
    }
}
