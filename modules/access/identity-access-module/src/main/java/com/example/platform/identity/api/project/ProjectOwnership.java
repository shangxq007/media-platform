package com.example.platform.identity.api.project;

/** Tenant relationship only. Never a substitute for user authorization or acceptance locks. */
public interface ProjectOwnership {
    boolean belongsToTenant(String tenantId, String projectId);
}
