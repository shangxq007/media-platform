package com.example.platform.workflow.definition.api.dto;

import com.example.platform.workflow.UserWorkflowDefinitionDto;
import com.example.platform.workflow.UserWorkflowDefinitionDto.*;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinition;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionEdge;
import com.example.platform.workflow.definition.domain.UserWorkflowDefinitionNode;
import com.example.platform.workflow.definition.domain.UserWorkflowParameterDeclaration;
import com.example.platform.workflow.definition.domain.UserWorkflowTriggerBinding;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.LinkedHashMap;
import java.util.Map;

/** Workflow-only domain and configuration conversion for the published definition view. */
public final class DefinitionMapping {
    private DefinitionMapping() {}

    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private static final TypeReference<Map<String, Object>> MAP_TYPE =
            new TypeReference<Map<String, Object>>() {
            };

    public static UserWorkflowDefinitionDto from(UserWorkflowDefinition d) {
        return new UserWorkflowDefinitionDto(
                d.definitionId().value(), d.version().versionNumber(), d.tenantId(), d.projectId(),
                d.name(), d.description(), d.status().name(), d.schemaVersion(),
                d.nodes().stream().map(DefinitionMapping::nodeDto).toList(),
                d.edges().stream().map(DefinitionMapping::edgeDto).toList(),
                d.parameters().stream().map(DefinitionMapping::parameterDto).toList(),
                triggerDto(d.triggerBinding()),
                d.optimisticVersion(), d.createdAt(), d.createdBy(), d.updatedAt(), d.updatedBy(),
                d.publishedAt(), d.publishedBy(), d.archivedAt(), d.archivedBy());
    }

    public static NodeDto nodeDto(UserWorkflowDefinitionNode n) {
        return new NodeDto(n.nodeId(), n.nodeType().name(), n.name(), n.configSchemaRef(),
                parseConfig(n.configValues().canonicalJson()),
                n.inputDeclarations().stream().map(DefinitionMapping::parameterDto).toList(),
                n.outputDeclarations().stream().map(DefinitionMapping::parameterDto).toList(),
                n.errorPolicy().name());
    }

    public static EdgeDto edgeDto(UserWorkflowDefinitionEdge e) {
        return new EdgeDto(e.edgeId(), e.sourceNodeId(), e.targetNodeId(),
                e.conditionRef() == null ? "" : e.conditionRef(), e.sortOrder());
    }

    public static ParameterDto parameterDto(UserWorkflowParameterDeclaration p) {
        return new ParameterDto(p.parameterId(), p.name(), p.type(), p.schemaRef(),
                p.required(), p.defaultValueRef());
    }

    public static TriggerDto triggerDto(UserWorkflowTriggerBinding t) {
        return new TriggerDto(t.triggerType().name(), t.referenceId(), t.referenceVersion());
    }

    public static Map<String, Object> parseConfig(String canonicalJson) {
        try {
            return CANONICAL.readValue(canonicalJson, MAP_TYPE);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    public static String canonicalConfig(Map<String, Object> config) {
        try {
            return CANONICAL.writeValueAsString(config == null ? new LinkedHashMap<>() : config);
        } catch (Exception e) {
            throw new IllegalArgumentException("config is not serializable: " + e.getMessage());
        }
    }
}
