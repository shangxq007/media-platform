package com.example.platform.operation.application;

import com.example.platform.operation.operation.OperationParameters.SourceStreamInput;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Map;

// Batch v2 accepts absent optional coordinates, not explicit JSON nulls.
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TimelineOperationStep(String definitionId, String version, TimelineBatchCommand.Target target,
        Map<String, Object> parameters, SourceStreamInput input) {
    public TimelineOperationStep(String definitionId, TimelineBatchCommand.Target target, Map<String, Object> parameters) {
        this(definitionId, null, target, parameters, null);
    }
}
