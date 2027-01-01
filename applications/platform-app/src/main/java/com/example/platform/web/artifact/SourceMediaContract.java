package com.example.platform.web.artifact;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.media.*;
import java.util.*;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.stereotype.Component;

/** SpringDoc does not infer explicit nulls or string-encoded native clock ticks. */
@Component
final class SourceMediaContract implements GlobalOpenApiCustomizer {
    @Override public void customise(OpenAPI api) {
        var schemas = api.getComponents().getSchemas();
        if (!schemas.containsKey("SourceInspection")) return;
        describe(schemas.get("SourceInspection"), "codedRaster displayAspect observation reason observationHash sourcePlaybackStart");
        describe(schemas.get("SourceView"), "reason executionId artifactId outputDigest byteLength width height displayWidth displayHeight sourcePlaybackStart observationHash verification");
        describe(schemas.get("SourceStreamEvidence"), "nativeTimeBase startPts commonOrigin sampleAspectRatio displayRotationDegrees displayMatrix displayWidth displayHeight colorRange matrix primaries transfer channelLayout samples containerColor elementaryColor");
        describe(schemas.get("SourceColorSignal"), "fullRange matrix primaries transfer");
        describe(schemas.get("NativePictureRaster"), "uprightSquarePixels");
        for (String name : List.of("SourceCreate","SourceCoverageInterval","Sample","Proof","SourcePredecessor")) describe(schemas.get(name), "");
        schemas.get("SourcePredecessor").addProperty("contentDigest", new StringSchema().pattern("^[a-f0-9]{64}$"));
        var create = schemas.get("SourceCreate");
        create.addProperty("generation", new IntegerSchema().minimum(java.math.BigDecimal.ONE)
                .maximum(java.math.BigDecimal.valueOf(1000000)));
        schemas.get("SourceView").addProperty("purpose", (Schema<?>)create.getProperties().get("purpose"));
    }

    private static void describe(Schema<?> model, String nullable) {
        var fields = model.getProperties();
        var required = new ArrayList<>(fields.keySet());
        if (fields.containsKey("samplePts")) required.removeAll(List.of("samplePts", "intraFrame"));
        model.setRequired(required);
        for (String tick : List.of("startPts","pts","units","samplePts"))
            if (fields.containsKey(tick)) fields.put(tick, new StringSchema().pattern("^-?[0-9]+$"));
        if (!nullable.isEmpty()) for (String name : nullable.split(" ")) {
            var value = Objects.requireNonNull(fields.get(name), name);
            fields.put(name, new ComposedSchema().addOneOfItem(value).addOneOfItem(new JsonSchema().types(Set.of("null"))));
        }
    }
}
