package com.example.platform.analytics.nlq.api.dto;

import java.util.List;

public record NlqExplainRequest(
    String question,
    String userId,
    String workspaceId,
    List<String> roles,
    List<String> permissions
) {}
