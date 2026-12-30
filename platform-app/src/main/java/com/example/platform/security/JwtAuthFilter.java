package com.example.platform.security;

import com.example.platform.observability.context.TraceKeys;
import com.example.platform.shared.web.CommonErrorCode;
import com.example.platform.shared.web.TenantContext;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

@Configuration
@Profile("!prod")
@ConditionalOnProperty(name = "app.security.enabled", havingValue = "true", matchIfMissing = false)
@ConditionalOnProperty(name = "app.security.oauth2.enabled", havingValue = "false", matchIfMissing = true)
@ConditionalOnProperty(name = "platform.runtime.production-checks-enabled", havingValue = "false", matchIfMissing = true)
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtProperties jwtProperties;
    private final com.example.platform.identity.api.account.AccountIdentityQueries memberships;

    public JwtAuthFilter(JwtProperties jwtProperties, com.example.platform.identity.api.account.AccountIdentityQueries memberships) {
        if (jwtProperties.usesInsecureDefault()) {
            throw new IllegalStateException(
                    "JWT authentication is enabled (app.security.enabled=true, app.security.oauth2.enabled=false) "
                    + "but APP_JWT_SECRET is empty, blank, or set to the insecure dev placeholder. "
                    + "Set APP_JWT_SECRET to a strong random secret of at least 256 bits before starting the application. "
                    + "To disable JWT validation locally, set app.security.enabled=false (dev/preview profiles only).");
        }
        this.jwtProperties = jwtProperties;
        this.memberships = memberships;
    }

    @Bean
    @Order(3)
    FilterRegistrationBean<JwtAuthFilter> jwtAuthFilterRegistration() {
        FilterRegistrationBean<JwtAuthFilter> registration = new FilterRegistrationBean<>(this);
        registration.addUrlPatterns("/api/*", "/metrics/summary");
        registration.setOrder(3);
        registration.setEnabled(true);
        return registration;
    }

    private static final String AUTHORIZATION_HEADER = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> WEB_API_PREFIXES = Set.of(
            "/api/render/jobs",
            "/api/semantic/",
            "/api/render/projects",
            "/api/prompts",
            "/api/tenants",
            "/dev/tenants/",
            "/api/admin/delivery",
            "/api/admin/feature-flags",
            "/api/admin/navigation/",
            "/api/navigation/preview",
            "/api/composition",
            "/api/feature-flags",
            "/api/artifacts",
            "/api/identity",
            "/api/billing",
            "/api/audit/",
            "/api/outbox/",
            "/api/internal/outbox/",

            "/api/workspaces",
            "/api/product/workspace",
            "/api/me",
            "/api/social",
            "/api/web/"
    );

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.matches("/api/entitlements/subjects/[^/]+")
                || path.matches("/api/admin/entitlements/grants(?:/[^/]+(?:/(?:extend|revoke))?)?")
                || path.equals("/api/entitlements/access-check") || path.equals("/api/render-jobs") || path.equals("/api/incremental-render/plans")
                || path.equals("/api/render/export/validate")
                || path.equals("/api/entitlements/me/capabilities")) return false;
        if (path.equals("/metrics/summary") || path.equals("/api/configs")
                || path.equals("/api/datasources")) return false;
        if (path.matches("/api/assets/[^/]+/workspace")
                || path.matches("/api/admin/tenants/[^/]+/ai/litellm-key")
                || path.equals("/api/admin/platform/readiness")
                || path.equals("/api/admin/platform/migrate/litellm-keys-to-vault")) return false;
        // Keep absent dev controllers absent in other profiles. The controllers also
        // require a persisted platform grant if the request reaches them without a token.
        if (path.matches("/dev/(storage-delivery-profiles|ingest/preflight-policy)(/.*)?")) {
            return request.getHeader(AUTHORIZATION_HEADER) == null;
        }
        // Existing Media HTTP contracts use owner authorization after authentication.
        if (path.matches("/api/projects/[^/]+/assets(?:/.*)?")
                || path.equals("/api/render/media-probe")
                || path.startsWith("/api/render/media-probe/")) return false;
        for (String prefix : WEB_API_PREFIXES) {
            if (path.startsWith(prefix)) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                     FilterChain filterChain) throws ServletException, IOException {
        String authHeader = request.getHeader(AUTHORIZATION_HEADER);

        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)
                || authHeader.substring(BEARER_PREFIX.length()).isBlank()) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/problem+json");
            response.getWriter().write(
                    "{\"type\":\"about:blank\",\"title\":\"Authentication Required\",\"status\":401,"
                            + "\"detail\":\"Missing or malformed JWT token\",\"code\":\""
                            + CommonErrorCode.AUTHENTICATION_REQUIRED.code() + "\"}");
            return;
        }

        String token = authHeader.substring(BEARER_PREFIX.length());
        try {
            SecretKey key = Keys.hmacShaKeyFor(jwtProperties.secretKey().getBytes(StandardCharsets.UTF_8));
            Claims claims = Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String subject = claims.getSubject();
            String tenantId = claims.get("tenantId", String.class);

            if (subject == null || subject.isBlank() || tenantId == null || tenantId.isBlank()) {
                throw new JwtException("JWT subject and tenantId are required");
            }

            String tenantHint=request.getHeader("X-Tenant-ID");
            if(tenantHint!=null&&!tenantHint.isBlank()&&!tenantId.equals(tenantHint))
                throw new com.example.platform.shared.web.PlatformException(CommonErrorCode.INSUFFICIENT_PERMISSION,"Stale tenant scope hint");
            var membership = memberships.resolve("urn:media-platform:local-hmac", subject, tenantId);
            request.setAttribute("auth.subject", subject);
            request.setAttribute("identity.accountId", membership.accountId());
            request.setAttribute("identity.platformAdministrator", membership.platformAdministrator());
            subject = membership.membershipId();
            var roles = List.of(membership.role());
            // This filter verifies the platform HMAC identity namespace, not an arbitrary external issuer.
            request.setAttribute("jwt.issuer", "urn:media-platform:local-hmac");
            request.setAttribute("jwt.subject", subject);
            request.setAttribute("jwt.tenantId", tenantId);
            request.setAttribute("jwt.roles", roles);
            request.setAttribute("request.source", "WEB");

            if (tenantId != null) {
                TenantContext.set(tenantId);
                MDC.put(TraceKeys.TENANT_ID, tenantId);
            }
            MDC.put("principal", subject != null ? subject : "anonymous");

            var authorities = roles.stream()
                    .filter(role -> role != null && !role.isBlank())
                    .map(role -> role.startsWith("ROLE_") ? role : "ROLE_" + role)
                    .distinct()
                    .map(SimpleGrantedAuthority::new)
                    .toList();
            var securityContext = SecurityContextHolder.createEmptyContext();
            securityContext.setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(subject, null, authorities));
            SecurityContextHolder.setContext(securityContext);

            try {
                filterChain.doFilter(request, response);
            } finally {
                SecurityContextHolder.clearContext();
                TenantContext.clear();
                MDC.remove(TraceKeys.TENANT_ID);
                MDC.remove("principal");
            }
        } catch (com.example.platform.shared.web.PlatformException e) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType("application/problem+json");
            response.getWriter().write("{\"status\":403,\"title\":\"Tenant membership unavailable\"}");
        } catch (JwtException e) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/problem+json");
            response.getWriter().write(
                    "{\"type\":\"about:blank\",\"title\":\"Authentication Required\",\"status\":401,"
                            + "\"detail\":\"Invalid or expired JWT token\",\"code\":\""
                            + CommonErrorCode.AUTHENTICATION_REQUIRED.code() + "\"}");
        }
    }
}
