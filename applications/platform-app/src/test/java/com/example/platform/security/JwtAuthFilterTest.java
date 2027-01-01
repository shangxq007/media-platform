package com.example.platform.security;

import com.example.platform.shared.web.TenantContext;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;

import javax.crypto.SecretKey;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JwtAuthFilterTest {

    private JwtAuthFilter filter;
    private JwtProperties jwtProperties;
    private SecretKey key;
    private FilterChain filterChain;

    @BeforeEach
    void setUp() {
        jwtProperties = new JwtProperties("test-secret-key-that-is-at-least-256-bits-long-for-hmac!", 3600000);
        var memberships=mock(com.example.platform.identity.api.account.AccountIdentityQueries.class);
        when(memberships.resolve(eq("urn:media-platform:local-hmac"),anyString(),anyString()))
                .thenAnswer(i->new com.example.platform.identity.api.account.AccountMembership("account-test",i.getArgument(1),i.getArgument(2),"MEMBER"));
        filter = new JwtAuthFilter(jwtProperties,memberships);
        key = Keys.hmacShaKeyFor(jwtProperties.secretKey().getBytes(StandardCharsets.UTF_8));
        filterChain = mock(FilterChain.class);
    }

    // --- Fail-fast construction tests ---

    @Test
    void constructorRejectsEmptySecret() {
        JwtProperties emptySecret = new JwtProperties("", 3600000);
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtAuthFilter(emptySecret, org.mockito.Mockito.mock(com.example.platform.identity.api.account.AccountIdentityQueries.class)));
        assertTrue(ex.getMessage().contains("APP_JWT_SECRET"),
                "Error message must mention APP_JWT_SECRET");
    }

    @Test
    void constructorRejectsBlankSecret() {
        JwtProperties blankSecret = new JwtProperties("   ", 3600000);
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtAuthFilter(blankSecret, org.mockito.Mockito.mock(com.example.platform.identity.api.account.AccountIdentityQueries.class)));
        assertTrue(ex.getMessage().contains("APP_JWT_SECRET"),
                "Error message must mention APP_JWT_SECRET");
    }

    @Test
    void constructorRejectsInsecureDevDefault() {
        JwtProperties devDefault = new JwtProperties(JwtProperties.INSECURE_DEV_DEFAULT, 3600000);
        IllegalStateException ex = assertThrows(
                IllegalStateException.class,
                () -> new JwtAuthFilter(devDefault, org.mockito.Mockito.mock(com.example.platform.identity.api.account.AccountIdentityQueries.class)));
        assertTrue(ex.getMessage().contains("APP_JWT_SECRET"),
                "Error message must mention APP_JWT_SECRET");
    }

    @Test
    void constructorAcceptsStrongSecret() {
        JwtProperties strong = new JwtProperties(
                "a-sufficiently-long-and-strong-secret-key-for-hmac256-signing!!", 3600000);
        assertDoesNotThrow(() -> new JwtAuthFilter(strong, org.mockito.Mockito.mock(com.example.platform.identity.api.account.AccountIdentityQueries.class)));
    }

    private String createToken(String subject, String tenantId, List<String> roles) {
        return Jwts.builder()
                .subject(subject)
                .claim("tenantId", tenantId)
                .claim("roles", roles)
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 3600000))
                .signWith(key)
                .compact();
    }

    @Test
    void shouldSkipNonWebPaths() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/mcp/render/jobs");

        assertTrue(filter.shouldNotFilter(request));
    }

    @Test
    void shouldNotSkipWebPaths() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");

        assertFalse(filter.shouldNotFilter(request));
    }

    @Test
    void shouldNotSkipPromptPaths() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/prompts/templates");

        assertFalse(filter.shouldNotFilter(request));
    }

    @Test
    void shouldNotSkipSocialPaths() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/social/posts");

        assertFalse(filter.shouldNotFilter(request));
    }

    @Test
    void shouldNotSkipCompositionAndFeatureFlagPaths() {
        for (String path : List.of(
                "/api/composition/scope",
                "/api/semantic/explain/job",
                "/api/semantic/explain/job/ai",
                "/api/semantic/status/job",
                "/api/semantic/cost/job",
                "/dev/tenants/t/projects/p/ingest/preflight/safe-reports",
                "/api/composition/capabilities",
                "/api/feature-flags/evaluate",
                "/api/feature-flags/batch-evaluate",
                "/api/admin/feature-flags")) {
            HttpServletRequest request = mock(HttpServletRequest.class);
            when(request.getRequestURI()).thenReturn(path);
            assertFalse(filter.shouldNotFilter(request), "protected route must authenticate: " + path);
        }
    }

    @Test
    void shouldKeepUnrelatedApiPathsOutsideThisFilterBoundary() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/public-discovery/example");
        assertTrue(filter.shouldNotFilter(request));
    }

    @Test
    void shouldNotSkipProjectDiscoveryPaths() {
        HttpServletRequest meRequest = mock(HttpServletRequest.class);
        when(meRequest.getRequestURI()).thenReturn("/api/me/projects");
        HttpServletRequest identityRequest = mock(HttpServletRequest.class);
        when(identityRequest.getRequestURI()).thenReturn("/api/identity/projects/project-1");

        assertFalse(filter.shouldNotFilter(meRequest));
        assertFalse(filter.shouldNotFilter(identityRequest));
    }

    @Test
    void shouldRejectMissingToken() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");
        when(request.getHeader("Authorization")).thenReturn(null);

        StringWriter sw = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(sw));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
        assertTrue(sw.toString().contains("Missing or malformed JWT token"));
    }

    @Test
    void shouldRejectMissingTokenOnCompositionRoute() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/composition/scope");
        when(request.getHeader("Authorization")).thenReturn(null);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void shouldAuthenticateFeatureFlagRouteWithValidToken() throws Exception {
        String token = createToken("user-1", "tenant-1", List.of("USER"));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/feature-flags/evaluate");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request).setAttribute("jwt.tenantId", "tenant-1");
    }

    @Test
    void shouldRejectMalformedToken() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");
        when(request.getHeader("Authorization")).thenReturn("NotBearer token123");

        StringWriter sw = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(sw));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void shouldRejectEmptyBearerToken() throws Exception {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/me/projects");
        when(request.getHeader("Authorization")).thenReturn("Bearer ");
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void shouldRejectInvalidSignature() throws Exception {
        SecretKey otherKey = Keys.hmacShaKeyFor(
                "another-secret-key-that-is-at-least-256-bits-long-for-hmac!".getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder().subject("user-1").claim("tenantId", "tenant-1")
                .claim("roles", List.of("USER")).signWith(otherKey).compact();
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/me/projects");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void shouldRejectCrossTenantHeaderScope() throws Exception {
        String token = createToken("user-1", "tenant-1", List.of("USER"));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/me/projects");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);
        when(request.getHeader("X-Tenant-ID")).thenReturn("tenant-2");
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(403);
        verify(filterChain, never()).doFilter(any(), any());
    }

    @Test
    void shouldAcceptValidToken() throws Exception {
        String token = createToken("user-1", "tenant-1", List.of("USER"));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);

        StringWriter sw = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(sw));

        doAnswer(invocation -> {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertNotNull(authentication);
            assertTrue(authentication.isAuthenticated());
            assertEquals("user-1", authentication.getName());
            assertTrue(authentication.getAuthorities().stream()
                    .anyMatch(authority -> authority.getAuthority().equals("ROLE_MEMBER")));
            return null;
        }).when(filterChain).doFilter(request, response);

        filter.doFilterInternal(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        verify(request).setAttribute("jwt.subject", "user-1");
        verify(request).setAttribute("jwt.tenantId", "tenant-1");
        verify(request).setAttribute("jwt.roles", List.of("MEMBER"));
        verify(request).setAttribute("auth.subject", "user-1");
        verify(request).setAttribute("request.source", "WEB");
        assertNull(TenantContext.get());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void shouldRejectExpiredToken() throws Exception {
        String expiredToken = Jwts.builder()
                .subject("user-1")
                .issuedAt(new Date(System.currentTimeMillis() - 7200000))
                .expiration(new Date(System.currentTimeMillis() - 3600000))
                .signWith(key)
                .compact();

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + expiredToken);

        StringWriter sw = new StringWriter();
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(sw));

        filter.doFilterInternal(request, response, filterChain);

        verify(response).setStatus(401);
        verify(filterChain, never()).doFilter(any(), any());
        assertTrue(sw.toString().contains("Invalid or expired JWT token"));
    }

    @Test
    void shouldClearTenantContextAfterFilter() throws Exception {
        String token = createToken("user-1", "tenant-1", List.of("USER"));
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURI()).thenReturn("/api/render/jobs");
        when(request.getHeader("Authorization")).thenReturn("Bearer " + token);

        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));

        filter.doFilterInternal(request, response, filterChain);

        assertNull(TenantContext.get());
    }

    @Test
    void devDiagnosticsResolvePersistedMembershipWithoutTrustingClaimedAdministrator() throws Exception {
        for (String path : List.of("/dev/storage-delivery-profiles", "/dev/storage-delivery-profiles/validation",
                "/dev/ingest/preflight-policy", "/dev/ingest/preflight-policy/decision-semantics")) {
            var request = new org.springframework.mock.web.MockHttpServletRequest("GET", path);
            assertTrue(filter.shouldNotFilter(request));
            request.addHeader("Authorization", "Bearer " + createToken("member", "t", List.of("ADMIN")));
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            var chain = new org.springframework.mock.web.MockFilterChain();
            filter.doFilter(request, response, chain);
            assertSame(request, chain.getRequest());
            assertEquals(Boolean.FALSE, request.getAttribute("identity.platformAdministrator"));
            assertEquals(List.of("MEMBER"), request.getAttribute("jwt.roles"));
            assertNull(TenantContext.get());
        }
    }

    @Test
    void authenticatedEntryPointsResolveMembershipBeforeDispatch() {
        for (String path : List.of("/api/entitlements/subjects/member", "/api/admin/entitlements/grants",
                "/api/admin/entitlements/grants/grant/revoke", "/api/entitlements/access-check", "/api/render-jobs", "/api/incremental-render/plans",
                "/api/audit/admin/records", "/api/audit/compliance/records",
                "/api/admin/tenants/t/ai/litellm-key", "/api/admin/platform/readiness",
                "/api/admin/platform/migrate/litellm-keys-to-vault",
                "/api/outbox/overview", "/api/internal/outbox/events",
                "/api/render/export/validate", "/api/entitlements/me/capabilities")) {
            var request = mock(HttpServletRequest.class);
            when(request.getRequestURI()).thenReturn(path);
            assertFalse(filter.shouldNotFilter(request), path);
        }
    }
}
