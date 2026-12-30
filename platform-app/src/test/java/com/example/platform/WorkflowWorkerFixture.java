package com.example.platform;

import com.example.platform.runtime.shot.ShotWorkflowWorker;
import java.util.Map;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

/** Boot the production entry point independently of the API and its bean factory. */
public final class WorkflowWorkerFixture {
    private WorkflowWorkerFixture() {}

    public static ConfigurableApplicationContext start(
            String url, String user, String password, int capacity, String target, String namespace) {
        var env = new StandardEnvironment();
        env.getPropertySources().addFirst(new MapPropertySource("isolatedWorker", Map.of(
                "spring.datasource.url", url,
                "spring.datasource.username", user,
                "spring.datasource.password", password,
                "spring.datasource.hikari.maximum-pool-size", capacity,
                "spring.datasource.hikari.minimum-idle", 0,
                "TEMPORAL_NAMESPACE", namespace,
                "TEMPORAL_TARGET", target)));
        return ShotWorkflowWorker.application().environment(env).registerShutdownHook(false).run();
    }
}
