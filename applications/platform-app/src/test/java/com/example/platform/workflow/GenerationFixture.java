package com.example.platform.workflow;

import com.example.platform.workflow.run.JdbcShotGeneration;
import org.springframework.jdbc.core.JdbcTemplate;

/** Exercise the actual durable transition owner against the controlled schema. */
public final class GenerationFixture {
    private GenerationFixture() {}

    public static ShotGenerationExecutionRegistry registry(JdbcTemplate jdbc) {
        return new JdbcShotGeneration(jdbc);
    }
}
