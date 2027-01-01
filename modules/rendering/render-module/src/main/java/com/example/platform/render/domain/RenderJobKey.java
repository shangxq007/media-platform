package com.example.platform.render.domain;

import java.util.Objects;

/** The three identifiers are distinct even when the storage columns have the same type. */
public record RenderJobKey(Tenant tenant, Project project, Job job) {
    public RenderJobKey {
        Objects.requireNonNull(tenant);
        Objects.requireNonNull(project);
        Objects.requireNonNull(job);
    }

    public record Tenant(String value) { public Tenant { requireId(value); } }
    public record Project(String value) { public Project { requireId(value); } }
    public record Job(String value) { public Job { requireId(value); } }

    private static void requireId(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Missing render scope");
    }
}
