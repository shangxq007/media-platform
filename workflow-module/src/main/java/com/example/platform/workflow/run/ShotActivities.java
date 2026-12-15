package com.example.platform.workflow.run;

import com.example.platform.workflow.temporal.ShotResultActivities;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** Imported only by the workflow worker. Never scanned into the API. */
@Import(WorkflowRunStore.class)
public class ShotActivities {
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
