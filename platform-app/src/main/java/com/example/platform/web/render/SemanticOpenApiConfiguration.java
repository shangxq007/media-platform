package com.example.platform.web.render;

import com.example.platform.creative.StoryboardAdoption;
import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.workflow.UserWorkflowDefinitionDto;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.util.Set;

@org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
class SemanticOpenApiConfiguration {
    @org.springframework.context.annotation.Bean
    org.springdoc.core.customizers.GlobalOpenApiCustomizer templateRevisions() {
        return api -> {
            if (api.getPaths() == null) return;
            String header = "X-Template-Revision";
            String base = "/api/prompts/templates/{templateId}";
            for (var prefix : java.util.List.of(base, "/api/mcp/prompts/templates/{templateId}")) {
                var item = api.getPaths().get(prefix);
                if (item == null || item.getGet() == null) continue;
                var response = item.getGet().getResponses().get("200");
                if (response != null) response.addHeaderObject(header, new io.swagger.v3.oas.models.headers.Header()
                        .description("Opaque edit revision for this representation")
                        .schema(new io.swagger.v3.oas.models.media.StringSchema().pattern("^[0-9a-f]{64}$")));
            }
            for (String suffix : java.util.List.of("", "/archive", "/deprecate", "/versions", "/rollback")) {
                var item = api.getPaths().get(base + suffix);
                if (item == null) continue;
                var operation = suffix.isEmpty() ? item.getPut() : item.getPost();
                if (operation == null) continue;
                for (var p : operation.getParameters()) {
                    if ("header".equals(p.getIn()) && header.equalsIgnoreCase(p.getName())) {
                        p.required(true).description("Revision from the detail the editor confirmed. Read again after success.")
                                .schema(new io.swagger.v3.oas.models.media.StringSchema().pattern("^[0-9a-f]{64}$"));
                    }
                }
                var failures = java.util.Map.of("400", "Invalid input or missing edit revision",
                        "403", "Edit denied", "404", "Template or version unavailable",
                        "409", "Conflict. For PROMPT-409-002 compare the new detail with the draft before confirming again.");
                failures.forEach((code, message) -> operation.getResponses().putIfAbsent(code,
                        new io.swagger.v3.oas.models.responses.ApiResponse().description(message)));
            }
        };
    }

    @org.springframework.context.annotation.Bean
    org.springdoc.core.customizers.GlobalOpenApiCustomizer proposalResponses() {
        return api -> {
            if (api.getPaths() == null) return;
            var problem = new io.swagger.v3.oas.models.media.ObjectSchema()
                    .addProperty("status", new io.swagger.v3.oas.models.media.IntegerSchema())
                    .addProperty("detail", new io.swagger.v3.oas.models.media.StringSchema())
                    .addProperty("errorCode", new io.swagger.v3.oas.models.media.StringSchema());
            var content = new io.swagger.v3.oas.models.media.Content().addMediaType("application/problem+json",
                    new io.swagger.v3.oas.models.media.MediaType().schema(problem));
            for (var route : api.getPaths().entrySet()) {
                if (!route.getKey().contains("/creative-proposals")) continue;
                for (var op : route.getValue().readOperations()) {
                    var errors = java.util.Map.of("401", "Authentication required", "403", "Project permission required",
                            "404", "Project or proposal unavailable in this scope");
                    errors.forEach((code, reason) -> op.getResponses().addApiResponse(code,
                            new io.swagger.v3.oas.models.responses.ApiResponse().description(reason).content(content)));
                }
                var post = route.getValue().getPost();
                if (post == null) continue;
                var errors = java.util.Map.of("400", "Invalid proposal fields or conditional header",
                        "409", "Version, timeline basis, recipe grant or review changed. Reload and preview again.",
                        "422", "The operation is ineligible for the selected target");
                errors.forEach((code, reason) -> post.getResponses().addApiResponse(code,
                        new io.swagger.v3.oas.models.responses.ApiResponse().description(reason).content(content)));
                if (route.getKey().endsWith("/conversation")) post.getResponses().addApiResponse("503",
                        new io.swagger.v3.oas.models.responses.ApiResponse().description("Local inference unavailable").content(content));
            }
        };
    }

    @org.springframework.context.annotation.Bean
    org.springdoc.core.customizers.GlobalOpenApiCustomizer nullableBatchResults() {
        return api -> {
            // Prompt catalog replies include explicit nulls before the first version and
            // for absent metadata. Omitting tags or supplying null both create an empty list.
            for (String field : java.util.List.of("description", "category", "currentPromptVersion", "owner")) {
                allowNull(api, "PromptTemplate", field);
            }
            allowNull(api, "CreateTemplateRequest", "tags");
            allowNull(api, "WebCreateTemplateRequest", "tags");
            allowNull(api, "BatchStepDescriptor", "input");
            // A completed no-op has a receipt but creates no revision.
            allowNull(api, "BatchCommitResult", "newRevisionId");
            var boardFields = java.util.Map.ofEntries(
                    // Cancellations and results awaiting publication have no delivery bytes.
                    java.util.Map.entry("PublicStatus", "deliveryDigest"),
                    // Published, archived and optional bindings have explicit JSON nulls on the wire.
                    java.util.Map.entry("UserWorkflowDefinitionDto", "description publishedAt publishedBy archivedAt archivedBy"),
                    java.util.Map.entry("ParameterDto", "defaultValueRef"),
                    java.util.Map.entry("TriggerDto", "referenceId referenceVersion"),
                    java.util.Map.entry("Snapshot", "planDigest"),
                    java.util.Map.entry("View", "failureCode"),
                    java.util.Map.entry("Intent", "recipe shot origin revisionId contentHash mark clipId title"),
                    java.util.Map.entry("Option", "mark"),
                    java.util.Map.entry("PrivateWorkflowInstance", "recipe font"),
                    java.util.Map.entry("ChatResponseDto", "provider model"),
                    java.util.Map.entry("GenerateScriptResponseDto", "modelUsed"),
                    java.util.Map.entry("Detail", "transfer"),
                    java.util.Map.entry("Impact", "preview"),
                    java.util.Map.entry("Publish", "templateId recipe"),
                    java.util.Map.entry("ShotGenerationRequest", "reference seed"),
                    java.util.Map.entry("ShotGenerationEffective", "referenceDigest executionProfileDigest authorizationExpiresAt"),
                    java.util.Map.entry("ShotGenerationPreview", "seed capabilityVersion profileDigest"),
                    java.util.Map.entry("ShotGenerationDeliveryEvidence", "capabilityVersion profileDigest"),
                    java.util.Map.entry("SourceInterestSave", "prior"),
                    java.util.Map.entry("SourceInterestMark", "queryEvidence"),
                    java.util.Map.entry("CandidateLink", "candidateId candidateVersion occurrenceId deliveryRunId"),
                    java.util.Map.entry("SemanticSourceMatches", "method indexVersion decisionPolicy queryDigest indexDigest textModelRevision"),
                    java.util.Map.entry("CameraDefinition", "cameraSetup shotMotion"),
                    java.util.Map.entry("ClockSample", "shotTime shotVersion"),
                    java.util.Map.entry("ShotProductionInput", "baseRevisionId baseContentHash placementId previous intent enhancement cameraPreview generation"),
                    java.util.Map.entry("StoryboardIntent", "duration camera"),
                    java.util.Map.entry("StoryboardPanel", "reference localTime"),
                    java.util.Map.entry("StoryboardCard", "sceneId shotId plannedDuration reference environmentId"),
                    java.util.Map.entry("StoryboardCandidate", "production observedPlacement"),
                    java.util.Map.entry("StoryboardProduction", "deliveryRunId renditionPass cameraVersion"),
                    java.util.Map.entry("StoryboardCandidateEvidence", "renditionPass cameraVersion observedPlacement"),
                    java.util.Map.entry("StoryboardResolvedShot", "cameraVersion"),
                    java.util.Map.entry("StoryboardAdoption", "audioTrackId"),
                    java.util.Map.entry("StoryboardChoice", "audioStreamId replace"),
                    java.util.Map.entry("StoryboardImpact", "currentShotId currentIntentVersion latestAdoptedShotVersion currentCandidateVersion currentCandidateSource"),
                    java.util.Map.entry("StoryboardPlacementTrace", "adoption impact artifactId sourceDigest streamId"));
            boardFields.forEach((component,fields) -> {
                for (String field : fields.split(" ")) allowNull(api,component,field);
            });
            allowNull(api,"CreativeProposalDraft","storyboard");
        };
    }

    @org.springframework.context.annotation.Bean
    org.springdoc.core.customizers.GlobalOpenApiCustomizer temporalMappings() {
        return api -> {
            if (api.getComponents() == null || api.getComponents().getSchemas() == null
                    || !api.getComponents().getSchemas().containsKey("TemporalMapping")) return;
            var schemas = api.getComponents();
            var positive = new io.swagger.v3.oas.models.media.IntegerSchema()
                    .format("int64").minimum(java.math.BigDecimal.ONE);
            var rate = new io.swagger.v3.oas.models.media.ObjectSchema()
                    .addProperty("numerator", positive).addProperty("denominator", positive)
                    .required(java.util.List.of("numerator", "denominator")).additionalProperties(false);
            var constant = new io.swagger.v3.oas.models.media.ObjectSchema()
                    .addProperty("kind", new io.swagger.v3.oas.models.media.StringSchema()._enum(java.util.List.of("CONSTANT_RATE")))
                    .addProperty("rate", rate)
                    .addProperty("direction", new io.swagger.v3.oas.models.media.StringSchema()._enum(java.util.List.of("FORWARD", "REVERSE")))
                    .required(java.util.List.of("kind", "rate", "direction")).additionalProperties(false);
            var freeze = new io.swagger.v3.oas.models.media.ObjectSchema()
                    .addProperty("kind", new io.swagger.v3.oas.models.media.StringSchema()._enum(java.util.List.of("FREEZE")))
                    .addProperty("sourcePosition", new io.swagger.v3.oas.models.media.StringSchema().pattern("^(0|[1-9][0-9]*/[1-9][0-9]*)$"))
                    .required(java.util.List.of("kind", "sourcePosition")).additionalProperties(false);
            // Replace the generated allOf inheritance as well: referring back to this union would recurse.
            schemas.addSchemas("ConstantRateTemporalMapping", constant);
            schemas.addSchemas("FreezeTemporalMapping", freeze);
            schemas.addSchemas("TemporalMapping", new ComposedSchema()
                    .addOneOfItem(new Schema<>().$ref("#/components/schemas/ConstantRateTemporalMapping"))
                    .addOneOfItem(new Schema<>().$ref("#/components/schemas/FreezeTemporalMapping")));
        };
    }

    private static void allowNull(OpenAPI api, String component, String field) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
        Schema<?> schema = api.getComponents().getSchemas().get(component);
        if (schema == null || schema.getProperties() == null) return;
        Schema<?> value = schema.getProperties().get(field);
        if (value == null || value.getOneOf() != null) return;
        var nullable = new ComposedSchema();
        nullable.addOneOfItem(value);
        nullable.addOneOfItem(new JsonSchema().types(Set.of("null")));
        schema.addProperty(field, nullable);
    }

    @org.springframework.context.annotation.Bean
    org.springdoc.core.customizers.GlobalOpenApiCustomizer semanticBatchRequestSchema() {
        return api -> {
            if (api.getPaths() == null) return;
            for (var entry : api.getPaths().entrySet()) {
                if (!entry.getKey().matches(".*/timeline-operations/batch/v2/(preview|apply)")) continue;
                var post = entry.getValue().getPost();
                if (post == null || post.getRequestBody() == null) continue;
                var json = post.getRequestBody().getContent().get("application/json");
                if (json != null) json.setSchema(io.swagger.v3.core.util.Json31.mapper().convertValue(
                        com.example.platform.web.render.TimelineBatchSchema.batch(), io.swagger.v3.oas.models.media.Schema.class));
            }
        };
    }

}
