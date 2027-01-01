package com.example.platform.observability;

import com.example.platform.observability.app.PlatformTraceCorrelationFilter;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.*;
import org.slf4j.MDC;
import com.example.platform.shared.web.TenantContext;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.assertThat;

public final class PlatformTraceCorrelationFilterAssembly {
    private PlatformTraceCorrelationFilterAssembly() {}
    public static void assertSingle(ApplicationContext context) {
        assertThat(context.getBeansOfType(PlatformTraceCorrelationFilter.class)).hasSize(1);
    }
    public static void requestFilterIsSingleRegisteredOuterBoundaryAndReusedThreadCannotInheritContext() throws Exception {
        try (var executor = Executors.newSingleThreadExecutor()) {
            new ApplicationContextRunner().withUserConfiguration(PlatformTraceCorrelationFilter.class).run(c -> {
                assertThat(c).hasSingleBean(PlatformTraceCorrelationFilter.class).hasSingleBean(FilterRegistrationBean.class);
                var registration = c.getBean(FilterRegistrationBean.class);
                assertThat(registration.getOrder()).isLessThan(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 20);
                var filter = c.getBean(PlatformTraceCorrelationFilter.class);
                for (boolean fail : new boolean[]{false, true, false}) {
                    executor.submit(() -> {
                        MDC.put("workspaceId", "previous-workspace");
                        MDC.put("principal", "previous-actor");
                        TenantContext.set("previous-tenant");
                        var request = new MockHttpServletRequest("GET", "/api/social/posts");
                        request.addHeader("X-Tenant-Id", "spoofed");
                        request.addHeader("X-Workspace-Id", "spoofed");
                        request.addHeader("X-Request-Id", "request");
                        try {
                            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                                assertThat(MDC.get("requestId")).isEqualTo("request");
                                assertThat(MDC.get("traceId")).isNotBlank();
                                assertThat(MDC.get("workspaceId")).isNull();
                                assertThat(MDC.get("principal")).isNull();
                                assertThat(TenantContext.get()).isNull();
                                assertThat(req.getAttribute("jwt.subject")).isNull();
                                TenantContext.set("authenticated-tenant");
                                MDC.put("principal", "actor"); MDC.put("workspaceId", "workspace");
                                if (fail) throw new jakarta.servlet.ServletException("controlled failure");
                            });
                            assertThat(fail).isFalse();
                        } catch (jakarta.servlet.ServletException e) { assertThat(fail).isTrue(); }
                        assertThat(TenantContext.get()).isNull();
                        assertThat(MDC.getCopyOfContextMap()).isNullOrEmpty();
                        return null;
                    }).get(10, TimeUnit.SECONDS);
                }
            });
        }
    }
}
