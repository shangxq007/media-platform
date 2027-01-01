package com.example.platform.web.render;

import com.example.platform.operation.application.TimelineBatchCommandMapper;
import com.example.platform.operation.operation.OperationDefinition;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SemanticWireContractTest {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args[0]);
        // Swagger exposes a Jackson 3 tree. Serializing it with the batch
        // protocol's Jackson 2 mapper writes bean flags instead of the schema.
        Files.writeString(directory.resolve("resolved-shot-v1.schema.json"),
                io.swagger.v3.core.util.Json31.mapper().writerWithDefaultPrettyPrinter()
                        .writeValueAsString(ResolvedShotSchemaTest.schema()) + "\n");
        write(directory.resolve("timeline-batch-v2.schema.json"), TimelineBatchSchema.batch());
        write(directory.resolve("timeline-composition-aspect-v2.schema.json"), TimelineBatchSchema.step(OperationDefinition.V3.SET_COMPOSITION_ASPECT));
    }

    private static void write(Path path, Object value) throws Exception {
        Files.writeString(path, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value) + "\n");
    }

    @Test void generationStatusAllowsSuppressedDeliveryWithoutRelaxingIdentity() {
        var api = new io.swagger.v3.oas.models.OpenAPI().components(new io.swagger.v3.oas.models.Components());
        io.swagger.v3.core.converter.ModelConverters.getInstance(true)
                .readAll(com.example.platform.workflow.ShotGenerationExecutionRegistry.PublicStatus.class)
                .forEach(api.getComponents()::addSchemas);
        new SemanticOpenApiConfiguration().nullableBatchResults().customise(api);
        var schemas = io.swagger.v3.core.util.Json31.mapper().valueToTree(api.getComponents().getSchemas());
        assertEquals("null", schemas.at("/PublicStatus/properties/deliveryDigest/oneOf/1/type").asText());
        assertEquals("string", schemas.at("/PublicStatus/properties/requestDigest/type").asText());
    }

    @Test void unavailableGenerationPreviewPublishesNullableGrantFields() {
        var api = new io.swagger.v3.oas.models.OpenAPI().components(new io.swagger.v3.oas.models.Components());
        io.swagger.v3.core.converter.ModelConverters.getInstance(true)
                .readAll(com.example.platform.web.artifact.ShotGeneration.Preview.class)
                .forEach(api.getComponents()::addSchemas);
        new SemanticOpenApiConfiguration().nullableBatchResults().customise(api);
        var schemas = io.swagger.v3.core.util.Json31.mapper().valueToTree(api.getComponents().getSchemas());
        for (var entry : Map.of("ShotGenerationEffective", List.of("executionProfileDigest", "authorizationExpiresAt"),
                "ShotGenerationPreview", List.of("seed", "capabilityVersion", "profileDigest")).entrySet()) {
            for (var field : entry.getValue()) {
                var path = "/" + entry.getKey() + "/properties/" + field + "/oneOf/1/type";
                assertEquals("null", schemas.at(path).asText(), path);
            }
        }
    }

    @Test void schemaExportsMatchProduction() throws Exception {
        Path directory = Path.of("../../contracts/http/media-api");
        assertEquals(JSON.valueToTree(TimelineBatchSchema.batch()), JSON.readTree(directory.resolve("timeline-batch-v2.schema.json").toFile()));
        assertEquals(JSON.valueToTree(TimelineBatchSchema.step(OperationDefinition.V3.SET_COMPOSITION_ASPECT)),
                JSON.readTree(directory.resolve("timeline-composition-aspect-v2.schema.json").toFile()));
    }

    @Test void openApi31PublishesTheCompleteAdmissionSchema() throws Exception {
        var operation = new io.swagger.v3.oas.models.Operation().requestBody(
                new io.swagger.v3.oas.models.parameters.RequestBody().content(
                        new io.swagger.v3.oas.models.media.Content().addMediaType("application/json",
                                new io.swagger.v3.oas.models.media.MediaType())));
        var api = new io.swagger.v3.oas.models.OpenAPI().path("/project/timeline-operations/batch/v2/preview",
                new io.swagger.v3.oas.models.PathItem().post(operation));
        new SemanticOpenApiConfiguration().semanticBatchRequestSchema().customise(api);
        var actual = operation.getRequestBody().getContent().get("application/json").getSchema();
        var serialized = io.swagger.v3.core.util.Json31.mapper().writeValueAsString(actual);
        assertEquals(JSON.valueToTree(TimelineBatchSchema.batch()), JSON.readTree(serialized));
    }

    @Test void shotLabelGuardIsOptionalButMustBeAnExactPositiveInteger() throws Exception {
        var json = JSON.createObjectNode().put("batchId", "batch").put("baseRevisionId", "r1")
                .put("baseContentHash", "A".repeat(43) + "=");
        json.putArray("operations").addObject().put("definitionId", "timeline.text.remove")
                .putObject("target").put("textElementId", "title");
        assertNull(TimelineBatchOperationController.decode(json.toString()).expectedShotLabelVersion());
        json.put("expectedShotLabelVersion", 1);
        var decoded = TimelineBatchOperationController.decode(json.toString());
        assertEquals(1, new TimelineBatchCommandMapper().toBatchRequest("tenant", "project", decoded)
                .expectedShotLabelVersion());
        for (String variant : List.of("0", "-1", "null", "1.0", "\"1\"", "true", "2147483648")) {
            json.set("expectedShotLabelVersion", JSON.readTree(variant));
            assertThrows(IllegalArgumentException.class, () -> TimelineBatchOperationController.decode(json.toString()), variant);
        }
    }

    @Test void proposalEvidenceIsTypedAndIndexedAndCannotDisagreeWithItsSavedLabelGuard() throws Exception {
        var json = JSON.createObjectNode().put("batchId", "batch").put("baseRevisionId", "r1")
                .put("baseContentHash", "A".repeat(43) + "=").put("expectedShotLabelVersion", 1);
        json.putArray("operations").addObject().put("definitionId", "timeline.text.remove")
                .putObject("target").put("textElementId", "title");
        var basis = json.putArray("proposalBasis").addObject().put("stepIndex", 0)
                .put("source", "GENERATED").put("labelOrigin", "SAVED").put("savedLabelVersion", 1);
        basis.putObject("policy").put("id", "versioned-policy").put("version", 2).put("digest", "a".repeat(64));
        var mapper = new TimelineBatchCommandMapper();
        assertEquals(1, mapper.toBatchRequest("tenant", "project", TimelineBatchOperationController.decode(json.toString()))
                .proposalBasis().getFirst().savedLabelVersion());
        for (String index : List.of("null", "-1", "1", "\"0\"", "0.0")) {
            basis.set("stepIndex", JSON.readTree(index));
            assertThrows(IllegalArgumentException.class, () ->
                    mapper.toBatchRequest("tenant", "project", TimelineBatchOperationController.decode(json.toString())), index);
        }
        basis.put("stepIndex", 0);
        json.remove("expectedShotLabelVersion");
        assertThrows(IllegalArgumentException.class, () ->
                mapper.toBatchRequest("tenant", "project", TimelineBatchOperationController.decode(json.toString())));
    }


    @Test void detectedSplitCarriesExactNativePtsAndRejectsUnboundOrNonSplitEvidence() throws Exception {
        var pair = new com.example.platform.operation.batch.DetectedSplitFramePair(
                "cut-frame-pair.v1", "asset-1", "a".repeat(64), "asset-1:s0", "0/1", "4/1",
                "1125899906842624/3", "1/24", "9007199254741017", "9007199254741016", "9007199254741017");
        assertEquals("a0a7bf20466a387cb07b5e6fc5e8a609a992ec9ddfc1d0037b0d7f6c774304c2", pair.referenceDigest());
        var json = JSON.createObjectNode().put("batchId", "batch").put("baseRevisionId", "r1")
                .put("baseContentHash", "A".repeat(43) + "=");
        var step = json.putArray("operations").addObject().put("definitionId", "timeline.clip.split");
        step.putObject("target").put("clipId", "left");
        step.putObject("parameters").put("splitTimelineTime", "25/24").put("rightClipId", "right");
        var basis = json.putArray("proposalBasis").addObject().put("stepIndex", 0)
                .put("source", "DETECTED_SPLIT").put("labelOrigin", "NOT_APPLICABLE")
                .put("observationDigest", pair.referenceDigest());
        com.fasterxml.jackson.databind.node.ObjectNode wire = JSON.valueToTree(pair);
        basis.set("framePair", wire);
        var mapper = new TimelineBatchCommandMapper();
        java.util.function.Supplier<com.example.platform.operation.batch.ProposalBasis> parse = () ->
                mapper.toBatchRequest("tenant", "project", TimelineBatchOperationController.decode(json.toString()))
                        .proposalBasis().getFirst();
        assertEquals(pair, parse.get().framePair());

        wire.put("afterPts", 9007199254741017L);
        assertThrows(IllegalArgumentException.class, parse::get);
        wire.put("afterPts", "9007199254741017");
        wire.put("beforePts", "9007199254741015");
        assertThrows(IllegalArgumentException.class, parse::get);
        wire.put("beforePts", "9007199254741016");
        basis.remove("framePair");
        assertThrows(IllegalArgumentException.class, parse::get);
        basis.set("framePair", wire);
        step.put("definitionId", "timeline.text.remove");
        step.remove("parameters");
        step.putObject("target").put("textElementId", "title");
        assertThrows(IllegalArgumentException.class, parse::get);
    }

    @Test void actualDecoderRejectsInvalidWireVariantsBeforePlanning() throws Exception {
        var batch = Map.of("batchId", "sample", "baseRevisionId", "r1", "baseContentHash", "A".repeat(43) + "=");
        var target = Map.of("textElementId", "title");
        var step = Map.of("definitionId", "timeline.text.remove", "target", target);
        var decoder = new TimelineBatchCommandMapper();
        java.util.function.Consumer<Map<?, ?>> parse = op -> {
            var request = new java.util.HashMap<String,Object>(batch);
            request.put("operations", List.of(op));
            try {
                decoder.toBatchRequest("tenant", "project", TimelineBatchOperationController.decode(JSON.writeValueAsString(request)));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
        };
        parse.accept(step);
        assertThrows(RuntimeException.class, () -> parse.accept(Map.of("definitionId", "timeline.text.remove", "target", Map.of("clipId", "clip"))));
        assertThrows(RuntimeException.class, () -> parse.accept(Map.of("definitionId", "timeline.text.remove", "target", target, "version", "9.1")));
        assertThrows(RuntimeException.class, () -> parse.accept(Map.of("definitionId", "timeline.text.remove", "target", target, "parameters", Map.of("textElementId", "duplicate"))));
        assertThrows(RuntimeException.class, () -> parse.accept(Map.of("definitionId", "timeline.trim", "target", Map.of("clipId", "clip"), "parameters", Map.of("edge", "END"))));
    }
}
