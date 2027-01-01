package com.example.platform.web.render;

import com.example.platform.creative.StoryboardLibrary;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Paths;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Export the same annotated records and nullability customization used by the authenticated API. */
class ResolvedShotSchemaTest {
    static ObjectNode schema() {
        var json=Json31.mapper();
        var api=new OpenAPI().components(new Components()).paths(new Paths());
        ModelConverters.getInstance(true).readAll(StoryboardLibrary.ResolvedShot.class).forEach(api.getComponents()::addSchemas);
        new SemanticOpenApiConfiguration().nullableBatchResults().customise(api);
        var result=json.createObjectNode().put("$schema","https://json-schema.org/draft/2020-12/schema")
                .put("$id","urn:media-platform:resolved-shot:v1").put("$ref","#/$defs/StoryboardResolvedShot");
        var defs=result.putObject("$defs");
        api.getComponents().getSchemas().forEach((name,definition)->{
            JsonNode value=json.valueToTree(definition);
            localize(value);defs.set(name,value);
        });
        return result;
    }
    private static void localize(JsonNode node) {
        if(node instanceof ObjectNode obj && obj.path("$ref").isString())
            obj.put("$ref",obj.get("$ref").stringValue().replace("#/components/schemas/","#/$defs/"));
        node.forEach(ResolvedShotSchemaTest::localize);
    }
    @Test void actualSerializedManifestHasTheIndependentlyComputedFingerprint() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var file=Path.of("../../contracts/http/media-api/resolved-shot-v1.example.json");
        var example=mapper.readValue(file.toFile(),StoryboardLibrary.ResolvedShot.class);
        assertEquals("72b7b605ad957f31e38307d41e4691942e0aaea6c0ebcd0a8f32f36bbdb319ec",example.manifestDigest());
        assertEquals(mapper.readTree(file.toFile()).get("manifestDigest").asText(),example.manifestDigest());
        assertEquals(3,example.occurrences().getFirst().panels().size());
    }
    @Test void resolvedShotExportMatchesPublishedTypes() throws Exception {
        var actual=Json31.mapper().readTree(Path.of("../../contracts/http/media-api/resolved-shot-v1.schema.json").toFile());
        assertEquals(schema(),actual);
        assertTrue(actual.at("/$defs/StoryboardResolvedShot/properties/manifestDigest").isObject());
        assertEquals("null",actual.at("/$defs/StoryboardIntent/properties/duration/oneOf/1/type").stringValue());
    }
}
