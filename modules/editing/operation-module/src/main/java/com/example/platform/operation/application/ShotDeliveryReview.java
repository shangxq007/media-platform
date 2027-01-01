package com.example.platform.operation.application;

import com.example.platform.operation.operation.OperationParameters.ReplaceShotRenditionParameters;

/** Verify the immutable delivery cited by a reviewed picture substitution. */
public interface ShotDeliveryReview {
    boolean matches(String tenant, String project, String placement, ReplaceShotRenditionParameters pins);
}
