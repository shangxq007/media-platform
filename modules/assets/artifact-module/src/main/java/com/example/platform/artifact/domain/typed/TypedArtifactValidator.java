package com.example.platform.artifact.domain.typed;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

public final class TypedArtifactValidator {
    private TypedArtifactValidator() {}
    public static List<TypedArtifactValidationError> validate(ConversionContract contract, List<TypedArtifact> inputs, List<TypedArtifact> outputs, JsonNode params, String tenant, String workspace, String contractVersion) {
        List<TypedArtifactValidationError> e=new ArrayList<>();
        if (tenant == null || tenant.isBlank()) e.add(new TypedArtifactValidationError("SOURCE_SCOPE_MISSING", "tenantId", "tenant scope is required"));
        if (workspace == null || workspace.isBlank()) e.add(new TypedArtifactValidationError("SOURCE_SCOPE_MISSING", "workspaceId", "workspace scope is required"));
        if (contract==null) {e.add(new TypedArtifactValidationError("CONTRACT_MISSING","contract","conversion contract is required"));return List.copyOf(e);}
        if (!Objects.equals(contract.contractVersion(),contractVersion)) e.add(new TypedArtifactValidationError("STALE_CONTRACT_VERSION","contractVersion","contract version does not match"));
        if (inputs==null || inputs.size()<contract.input().minimumCount() || inputs.size()>contract.input().maximumCount()) e.add(new TypedArtifactValidationError("INPUT_CARDINALITY","inputs","input cardinality is unsupported"));
        if (outputs==null || outputs.size()<contract.output().minimumCount() || outputs.size()>contract.output().maximumCount()) e.add(new TypedArtifactValidationError("OUTPUT_CARDINALITY","outputs","output cardinality is unsupported"));
        e.addAll(ArtifactIdentityGuard.validateUniqueAndScoped(inputs, tenant, workspace, "inputs"));
        e.addAll(ArtifactIdentityGuard.validateUniqueAndScoped(outputs, tenant, workspace, "outputs"));
        if(inputs!=null) for(int i=0;i<inputs.size();i++){TypedArtifact a=inputs.get(i); if(a != null && !contract.input().accepts(a))e.add(new TypedArtifactValidationError("INPUT_INCOMPATIBLE","inputs["+i+"]","input artifact does not satisfy contract"));}
        if(outputs!=null) for(int i=0;i<outputs.size();i++){TypedArtifact a=outputs.get(i); if(a != null && !contract.output().accepts(a))e.add(new TypedArtifactValidationError("OUTPUT_INCOMPATIBLE","outputs["+i+"]","output artifact does not satisfy contract"));}
        if(params==null || !params.isObject()) e.add(new TypedArtifactValidationError("PARAMETERS_INVALID","parameters","parameters must be an object"));
        else {
            Set<String> names = new HashSet<>();
            for (ParameterDefinition parameter : contract.parameters()) {
                String name = parameter.name();
                names.add(name);
                JsonNode value = params.get(name);
                if (value == null && parameter.required()) {
                    e.add(new TypedArtifactValidationError("PARAMETER_REQUIRED", "parameters." + name, "required parameter missing"));
                } else if (value != null && !parameter.type().accepts(value)) {
                    e.add(new TypedArtifactValidationError("PARAMETER_TYPE_INVALID", "parameters." + name, "parameter type invalid"));
                }
            }
            params.fieldNames().forEachRemaining(name -> {
                if (!names.contains(name)) e.add(new TypedArtifactValidationError(
                        "PARAMETER_UNSUPPORTED", "parameters." + name, "unsupported parameter"));
            });
        }
        return List.copyOf(e);
    }
}
