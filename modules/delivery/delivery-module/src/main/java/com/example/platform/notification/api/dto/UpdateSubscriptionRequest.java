package com.example.platform.notification.api.dto;

import java.util.List;

public record UpdateSubscriptionRequest(
        @jakarta.validation.constraints.NotNull Boolean enabled,
        List<String> channels
) {}
