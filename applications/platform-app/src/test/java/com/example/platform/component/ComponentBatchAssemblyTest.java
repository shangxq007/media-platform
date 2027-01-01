package com.example.platform.component;

import com.example.platform.PlatformApplication;
import com.example.platform.BuiltinDataBootstrapRunner;
import com.example.platform.billing.BillingCatalogBootstrap;
import com.example.platform.lifecycle.PlatformGracefulShutdownCoordinator;
import com.example.platform.observability.PlatformTraceCorrelationFilterAssembly;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.social.app.*;
import com.example.platform.social.PlatformAdapterAssembly;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@org.springframework.context.annotation.Import(PlatformAdapterAssembly.class)
@SpringBootTest(classes = PlatformApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.social-publish.enabled=true", "app.social-publish.scheduler.enabled=true",
        "app.analytics.enabled=true", "app.analytics.persistence=jdbc", "app.analytics.scheduler.enabled=true",
        "app.analytics.scheduler.tenants=batch-tenant", "render.providers.natron.enabled=false"})
@ActiveProfiles({"dev", "test", "preview"})
class ComponentBatchAssemblyTest extends PostgresTestContainerSupport {
    @Autowired ApplicationContext context;
    @Autowired JdbcTemplate jdbc;
    @LocalServerPort int port;
    @MockitoBean(name = "taskScheduler") TaskScheduler scheduler;

    @Test void retainedServicesAssembleOnceWithoutBootstrapAndControlledJobsUseCanonicalOwners() throws Exception {
        PlatformAdapterAssembly.assertSingle(context);
        assertThat(context.getBeansOfType(PostSchedulerService.class)).hasSize(1);
        assertThat(context.getBeansOfType(SocialPostReadService.class)).hasSize(1);
        assertThat(context.getBeansOfType(PlatformGracefulShutdownCoordinator.class)).hasSize(1);
        PlatformTraceCorrelationFilterAssembly.assertSingle(context);
        assertThat(context.getBeansOfType(BuiltinDataBootstrapRunner.class)).isEmpty();
        assertThat(context.getBeansOfType(BillingCatalogBootstrap.class)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.usage_meter", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM identity.role", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_behavior_event", Long.class)).isZero();
        var mappings = context.getBeansOfType(
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        assertThat(mappings).isNotEmpty();
        var urls = mappings.values().stream().flatMap(m -> m.getHandlerMethods().keySet().stream())
                .flatMap(m -> m.getPatternValues().stream()).toList();
        assertThat(urls).contains("/api/analytics/nlq/datasets", "/api/analytics/reports");
        assertThat(urls).filteredOn(path -> path.startsWith("/api/analytics/"))
                .allMatch(path -> path.startsWith("/api/analytics/nlq/") || path.equals("/api/analytics/reports")
                        || path.startsWith("/api/analytics/reports/"));
        assertThat(urls).noneMatch(path -> path.startsWith("/api/cloud-resources")
                || path.startsWith("/api/internal/scheduler/") || path.equals("/api/scheduler/overview"));
        var client = HttpClient.newHttpClient();
        for (String path : List.of("/api/cloud-resources/providers", "/api/internal/scheduler/run/test",
                "/api/scheduler/overview")) {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
            if (path.contains("/run/")) request.POST(HttpRequest.BodyPublishers.noBody());
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isIn(401, 403, 404, 405);
            assertThat(response.body()).doesNotContain("TRIGGERED");
        }
        var tasks = context.getBean(ScheduledAnnotationBeanPostProcessor.class).getScheduledTasks();
        // Spring 7 exposes an outcome-tracking runnable around the method task.
        assertThat(tasks).noneMatch(task -> task.toString().contains("analytics."));
        var selected = tasks.stream().filter(task -> task.toString().equals(
                PostSchedulerService.class.getName() + ".processScheduledPosts")).toList();
        assertThat(selected).as("Registered tasks: %s", tasks).hasSize(1);
        selected.forEach(task -> task.getTask().getRunnable().run());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM analytics.user_segment WHERE tenant_id='batch-tenant'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM publication.social_post", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM billing.usage_meter", Long.class)).isZero();
    }
}
