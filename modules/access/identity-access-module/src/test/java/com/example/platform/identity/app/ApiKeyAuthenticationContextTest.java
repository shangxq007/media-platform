package com.example.platform.identity.app;

import com.example.platform.identity.authorization.ApiKeyCanonicalActorResolver;
import com.example.platform.shared.authorization.ActorType;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.observability.context.TraceKeys;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.*;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import static org.junit.jupiter.api.Assertions.*;

/** Real database/key validation and actual filter/resolver; no mocked authentication success. */
class ApiKeyAuthenticationContextTest extends IdentityPostgresFixture {
    IdentityAccessService identity;
    ApiKeyAuthFilter filter;
    ApiKeyCanonicalActorResolver resolver = new ApiKeyCanonicalActorResolver();
    MockHttpServletRequest request;
    MockHttpServletResponse response;

    @BeforeEach void setup() {
        var properties = new IdentityProperties();
        properties.setApiKeyAuthEnabled(true);
        properties.setApiKeys(Map.of());
        identity = new IdentityAccessService(properties, new ApiKeyRepository(dsl));
        identity.storeRecord(new ApiKeyRecord("key-1", "tenant-a", identity.fingerprint("isolated-key"), identity.hashApiKey("isolated-key"), "principal-a", Instant.now(), null, null));
        filter = new ApiKeyAuthFilter(identity, properties);
        request = new MockHttpServletRequest("GET", "/api/identity/overview");
        response = new MockHttpServletResponse();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }
    @AfterEach void clear() { RequestContextHolder.resetRequestAttributes(); TenantContext.clear(); MDC.clear(); }

    @Test void authenticatedKeyEstablishesActorButDiagnosticMutationDoesNotChangeIt() throws Exception {
        request.addHeader("X-API-Key", "isolated-key");
        request.addHeader("X-Tenant-ID", "foreign-tenant");
        filter.doFilter(request, response, (req, res) -> {
            var actor = resolver.resolveCurrentActor().orElseThrow();
            assertEquals("principal-a", actor.actorId());
            assertEquals("tenant-a", actor.tenantId());
            assertEquals(ActorType.API_KEY_PRINCIPAL, actor.actorType());
            MDC.put(TraceKeys.PRINCIPAL, "forged-admin");
            MDC.put(TraceKeys.TENANT_ID, "foreign-tenant");
            assertEquals(actor, resolver.resolveCurrentActor().orElseThrow());
        });
        assertEquals(200, response.getStatus());
        assertTrue(resolver.resolveCurrentActor().isEmpty());
        assertNull(TenantContext.get());
        assertNull(MDC.get(TraceKeys.PRINCIPAL));
    }
    @Test void incompleteBindingsNeverReachApplication() throws Exception {
        for (String update : java.util.List.of("update identity.api_key set principal=' ' where id='key-1'",
                "update identity.api_key set tenant_id=' ' where id='key-1'")) {
            assertEquals(1, dsl.execute(update));
            var invalid = new MockHttpServletRequest("GET", "/api/identity/overview");
            invalid.addHeader("X-API-Key", "isolated-key");
            var refused = new MockHttpServletResponse();
            filter.doFilter(invalid, refused, (a,b) -> fail("Unbound identity reached application"));
            assertEquals(401, refused.getStatus());
            assertNull(TenantContext.get());
            assertEquals(1, dsl.execute("update identity.api_key set principal='principal-a', tenant_id='tenant-a' where id='key-1'"));
        }
        assertEquals(1, dsl.execute("update identity.api_key set tenant_id=null where id='key-1'"));
        request.addHeader("X-API-Key", "isolated-key");
        filter.doFilter(request, response, (a,b) -> fail("Unassigned key reached application"));
        assertEquals(401, response.getStatus());
    }

    @Test void oneLiveObservationPerRequestAndRecheckAfterRevocation() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        var repository = new ApiKeyRepository(dsl) {
            @Override public java.util.Optional<ApiKeyRecord> findByHashedKey(String key) {
                reads.incrementAndGet();
                return super.findByHashedKey(key);
            }
        };
        var enabled = new IdentityProperties();
        enabled.setApiKeyAuthEnabled(true);
        enabled.setApiKeys(Map.of());
        filter = new ApiKeyAuthFilter(new IdentityAccessService(enabled, repository), enabled);
        request.addHeader("X-API-Key", "isolated-key");
        filter.doFilter(request, response, (a,b) -> {
            assertEquals("tenant-a", TenantContext.get());
            assertEquals("principal-a", resolver.resolveCurrentActor().orElseThrow().actorId());
            assertTrue(identity.revoke("isolated-key"));
        });
        assertEquals(1, reads.get());
        response = new MockHttpServletResponse();
        filter.doFilter(request, response, (a,b) -> fail("Revoked binding reused"));
        assertEquals(401, response.getStatus());
        assertEquals(2, reads.get());
        assertNull(TenantContext.get());
        assertTrue(resolver.resolveCurrentActor().isEmpty());
    }

    @Test void diagnosticPrincipalAloneNeverAuthenticates() {
        MDC.put(TraceKeys.PRINCIPAL, "forged-admin");
        MDC.put(TraceKeys.TENANT_ID, "tenant-a");
        assertTrue(resolver.resolveCurrentActor().isEmpty());
    }
    @Test void missingInvalidAndRevokedKeysRejectBeforeApplication() throws Exception {
        filter.doFilter(request, response, (a,b) -> fail("Missing key reached application"));
        assertEquals(401, response.getStatus());
        request.addHeader("X-API-Key", "invalid-key"); response = new MockHttpServletResponse();
        filter.doFilter(request, response, (a,b) -> fail("Invalid key reached application"));
        assertEquals(401, response.getStatus());
        assertTrue(identity.revoke("isolated-key"));
        request.removeHeader("X-API-Key"); request.addHeader("X-API-Key", "isolated-key");
        response = new MockHttpServletResponse();
        filter.doFilter(request, response, (a,b) -> fail("Revoked key reached application"));
        assertEquals(401, response.getStatus());
        assertTrue(resolver.resolveCurrentActor().isEmpty());
    }
    @Test void exceptionAndWorkerThreadCannotLeakAuthentication() throws Exception {
        request.addHeader("X-API-Key", "isolated-key");
        try (var executor = Executors.newSingleThreadExecutor()) {
            assertThrows(jakarta.servlet.ServletException.class, () -> filter.doFilter(request, response, (a,b) -> {
                assertTrue(resolver.resolveCurrentActor().isPresent());
                try { assertTrue(executor.submit(() -> resolver.resolveCurrentActor().isEmpty()).get()); }
                catch (Exception e) { throw new RuntimeException(e); }
                throw new jakarta.servlet.ServletException("isolated downstream failure");
            }));
            assertTrue(executor.submit(() -> resolver.resolveCurrentActor().isEmpty()).get());
        }
        assertTrue(resolver.resolveCurrentActor().isEmpty());
        assertNull(TenantContext.get());
        assertNull(MDC.get(TraceKeys.TENANT_ID));
    }
}
