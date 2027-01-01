package com.example.platform.workflow;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * W2 response DTO (public-api-contract.tsv). Domain entities are never
 * exposed directly; the controller maps to/from this record. configValues is
 * a JSON object carried as Map<String,Object> so both the Jackson 2 and
 * Jackson 3 (tools.jackson) runtimes deserialize it; canonicalization happens
 * in the controller layer with a sorted-keys mapper.
 */
public record UserWorkflowDefinitionDto(
        String definitionId,
        int versionNumber,
        String tenantId,
        String projectId,
        String name,
        String description,
        String status,
        int schemaVersion,
        List<NodeDto> nodes,
        List<EdgeDto> edges,
        List<ParameterDto> parameters,
        TriggerDto trigger,
        long optimisticVersion,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy,
        Instant publishedAt,
        String publishedBy,
        Instant archivedAt,
        String archivedBy) implements CreativeProfile.Definition {

    public record NodeDto(String nodeId, String nodeType, String name, String configSchemaRef,
                          Map<String, Object> configValues, List<ParameterDto> inputDeclarations,
                          List<ParameterDto> outputDeclarations, String errorPolicy) implements CreativeProfile.Step {
    }

    public record EdgeDto(String edgeId, String sourceNodeId, String targetNodeId,
                          String conditionRef, int sortOrder) {
    }

    public record ParameterDto(String parameterId, String name, String type, String schemaRef,
                               boolean required, String defaultValueRef) implements CreativeProfile.Input {
    }

    public record TriggerDto(String triggerType, String referenceId, String referenceVersion) {
    }
}
