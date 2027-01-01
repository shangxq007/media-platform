package com.example.platform.runtime.shot;

import com.example.platform.production.PlatformReadinessHealthIndicator;
import com.example.platform.runtime.PlatformRuntimeRoleGuard;
import com.example.platform.workflow.ShotWorkerConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="platform.runtime.role", havingValue="WORKFLOW_WORKER")
@EnableAutoConfiguration
@Import({ShotWorkerConfiguration.class, PlatformRuntimeRoleGuard.class, PlatformReadinessHealthIndicator.class})
public class ShotWorkflowWorker {
    public static void main(String[] args) {
        application().run(args);
    }

    public static SpringApplicationBuilder application() {
        return new SpringApplicationBuilder(ShotWorkflowWorker.class)
                .profiles("temporal", "workflow-worker").web(WebApplicationType.NONE);
    }
}
