package com.example.platform.runtime.shot;

import com.example.platform.runtime.PlatformRuntimeRoleGuard;
import com.example.platform.workflow.run.WorkflowRunProjections;
import com.example.platform.workflow.run.WorkflowRunStore;
import com.example.platform.workflow.temporal.ShotResultActivities;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;

@Configuration(proxyBeanMethods = false)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="platform.runtime.role", havingValue="WORKFLOW_WORKER")
@EnableAutoConfiguration
@Import({WorkflowRunStore.class, PlatformRuntimeRoleGuard.class})
public class ShotWorkflowWorker {
    public static void main(String[] args) {
        new SpringApplicationBuilder(ShotWorkflowWorker.class).profiles("temporal", "workflow-worker")
                .web(WebApplicationType.NONE).run(args);
    }

    @Bean
    com.example.platform.workflow.run.CreativeResults creativeResults(WorkflowRunStore store) {
        return new com.example.platform.workflow.run.CreativeResults(store);
    }

    @Bean
    ShotResults shotResults(WorkflowRunStore store) { return new ShotResults(store); }

    public static class ShotResults extends WorkflowRunProjections implements ShotResultActivities {
        public ShotResults(WorkflowRunStore store) { super(store); }
    }
}
