package com.example.platform.identity.app;

public record GrantSharedResourceRequest(
        String tenantId,
        String resourceType,
        String resourceId,
        String resourceName,
        String sharedByUserId,
        String sharedWithUserId,
        String permission) {}
