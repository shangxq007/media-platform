package com.example.platform.web.collaboration;

public record GrantSharedResourceRequest(
        String tenantId,
        String resourceType,
        String resourceId,
        String resourceName,
        String sharedByUserId,
        String sharedWithUserId,
        String permission) {}
