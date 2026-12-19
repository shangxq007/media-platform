package com.example.platform.web.render;

import com.example.platform.creative.RevisionDesk.Action;
import com.example.platform.creative.RevisionDesk.Domain;
import io.swagger.v3.oas.models.media.*;
import java.math.BigDecimal;
import java.util.*;
import static com.example.platform.creative.RevisionText.*;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.stereotype.Component;

/** Express the tagged decision union and the nulls emitted by the record serializer in OAS 3.1. */
@Component
final class RevisionContract implements GlobalOpenApiCustomizer {
    private static Schema<?> ref(String name) { return new JsonSchema().$ref("#/components/schemas/" + name); }
    private static Schema<?> nil() { return new JsonSchema().types(Set.of("null")); }
    private static Schema<?> nullable(Schema<?> value) {
        return new ComposedSchema().addOneOfItem(value).addOneOfItem(nil());
    }
    private static Schema<?> tag(String name) { return new StringSchema()._enum(List.of(name)); }
    private static Schema<?> uuid() { return new StringSchema().format("uuid"); }
    private static Schema<?> number(int min) { return new IntegerSchema().minimum(BigDecimal.valueOf(min)); }
    private static Schema<?> object() { return new ObjectSchema().additionalProperties(false); }
    private static Schema<?> digest() { return new StringSchema().pattern("^[a-f0-9]{64}$"); }
    private static Schema<?> decision(Domain domain, Action action, String pin) {
        var schema = object().addProperty("domain",tag(domain.name())).addProperty("action",tag(action.name()))
                .addProperty("expected",ref(pin)).addProperty("sequence",number(0));
        var required = new ArrayList<>(List.of("domain","action","expected","sequence"));
        for (String field : List.of("source","edit","candidate","labels","connection")) {
            Schema<?> property = nil();
            if (action.inputs.contains(field)) {
                required.add(field);
                property = switch (field) {
                    case "source" -> ref(pin);
                    case "edit" -> ref(domain == Domain.ARTICLE ? "ParagraphEdit" : "OccurrenceEdit");
                    case "candidate" -> uuid();
                    case "labels" -> number(1);
                    case "connection" -> ref("SourceChoice");
                    default -> throw new IllegalStateException(field);
                };
            }
            schema.addProperty(field,property);
        }
        schema.setRequired(required);
        return schema;
    }
    private static Schema<?> resolution(boolean closed) {
        return object().addProperty("closed",new BooleanSchema()._const(closed))
                .addProperty("receipt",closed ? nil() : ref("RevisionRecord"))
                .required(List.of("closed","receipt"));
    }
    private static Schema<?> edit(boolean article) {
        return object().addProperty("name",new StringSchema().minLength(1).maxLength(NAME_LIMIT).pattern(NONBLANK))
                .addProperty("text",new StringSchema().minLength(1).maxLength(TEXT_LIMIT).pattern(NONBLANK))
                .addProperty("paragraph",article ? number(0) : nil())
                .addProperty("card",article ? nil() : uuid())
                .required(List.of("name","text",article ? "paragraph" : "card"));
    }
    @Override public void customise(io.swagger.v3.oas.models.OpenAPI api) {
        if (api.getComponents() == null || api.getComponents().getSchemas() == null) return;
        var schemas = api.getComponents().getSchemas();
        if (!schemas.containsKey("RevisionView")) return;
        var union = new ComposedSchema();
        var views = new ComposedSchema();
        var records = new ComposedSchema();
        schemas.put("RevisionArticleImage",copy(schemas.get("ArticleImage")));
        var view = schemas.get("RevisionView");
        for (String kind : List.of("BriefSelection","ArticleSelection")) {
            var selection = object().addProperty("assetId",uuid()).addProperty("version",number(1))
                    .addProperty("contentDigest",digest()).required(List.of("assetId","version","contentDigest"));
            selection.addExtension("x-brand",kind);
            schemas.put(kind,selection);
        }
        var output = new ComposedSchema();
        for (var slot : com.example.platform.creative.ProductionOutputs.Slot.values()) {
            String type = slot.name().equals("HTML") ? "HtmlOutput" : "FilmOutput";
            var variant = copy(schemas.get(type));
            variant.addProperty("slot",tag(slot.name()));
            schemas.put(type,variant);
            output.addOneOfItem(ref(type));
        }
        schemas.put("ProductionOutput",output);
        var film = object().addProperty("revisionId",new StringSchema().pattern(NONBLANK))
                .addProperty("digest",new StringSchema().pattern(NONBLANK)).required(List.of("revisionId","digest"));
        film.addExtension("x-brand","FilmChoice");
        schemas.put("FilmChoice",film);
        var point = schemas.get("RevisionPoint");
        schemas.put("ParagraphEdit",edit(true));
        schemas.put("OccurrenceEdit",edit(false));
        for (var domain : Domain.values()) {
            String name = domain == Domain.ARTICLE ? "Article" : "Board";
            String pin = "Revision" + name + "Pin";
            var identity = object().addProperty("assetId",uuid()).addProperty("version",number(1))
                    .addProperty("contentDigest",digest()).required(List.of("assetId","version","contentDigest"));
            identity.addExtension("x-brand",pin);
            schemas.put(pin,identity);
            var actions = new ComposedSchema();
            for (var action : Action.values()) if (action.supports(domain))
                actions.addOneOfItem(decision(domain,action,pin));
            schemas.put(name+"Decision",actions);
            union.addOneOfItem(ref(name+"Decision"));
            records.addOneOfItem(object().addProperty("decision",uuid()).addProperty("intent",ref(name+"Decision"))
                    .addProperty("result",ref(pin)).required(List.of("decision","intent","result")));
            var snapshot = copy(point);
            snapshot.addProperty("pin",ref(pin));
            snapshot.addProperty("image",domain == Domain.ARTICLE ? ref("RevisionArticleImage") : nil());
            schemas.put(name+"RevisionPoint",snapshot);
            var history = copy(view);
            history.addProperty("domain",tag(domain.name()));
            history.addProperty("commonBase",ref(pin));
            history.addProperty("history",new ArraySchema().items(ref(name+"RevisionPoint")).minItems(1));
            views.addOneOfItem(history);
        }
        schemas.put("RevisionView",views);
        schemas.put("RevisionDecision",union);
        schemas.put("SourceChoice",object().addProperty("article",ref("RevisionArticlePin"))
                .addProperty("paragraph",number(0)).addProperty("card",uuid())
                .addProperty("resolution",new StringSchema()._enum(Arrays.stream(
                        com.example.platform.creative.RevisionDesk.Resolution.values()).map(Enum::name).toList())));
        schemas.put("RevisionConfirmation",object().addProperty("intent",ref("RevisionDecision")).addProperty("binding",digest()));
        schemas.put("RevisionRecord",records);
        schemas.get("ShotNote").addProperty("shot",nullable(new StringSchema()));
        schemas.get("RevisionPreview").addProperty("binding",digest());
        schemas.put("OperationResolution",new ComposedSchema()
                .addOneOfItem(resolution(true)).addOneOfItem(resolution(false)));
        var revision = new StringSchema().minLength(1).pattern(NONBLANK);
        schemas.get("TimelineSelection").addProperty("revision",revision);
        api.getPaths().get("/api/tenants/{tenant}/projects/{project}/revisions/timeline/rejection")
                .getGet().getParameters().stream().filter(p -> "revision".equals(p.getName()))
                .forEach(p -> p.schema(revision).required(true));
        for (String name : List.of("SourceChoice","RevisionConfirmation","RevisionPreview","ShotNote",
                "ReviewField","TimelineSelection","RevisionFailure","ResolutionTarget")) {
            Schema<?> model = schemas.get(name);
            model.setRequired(new ArrayList<>(model.getProperties().keySet()));
            model.setAdditionalProperties(false);
        }
        // The platform permission handler uses RFC 9457. Project refusals use RevisionFailure.
        var denied = object().addProperty("status",new IntegerSchema().minimum(BigDecimal.valueOf(403))
                .maximum(BigDecimal.valueOf(403))).addProperty("errorCode",tag("SECURITY-403-001"));
        for (String field : List.of("type","title","detail","instance","traceId","timestamp"))
            denied.addProperty(field,new StringSchema());
        denied.setRequired(new ArrayList<>(denied.getProperties().keySet()));
        schemas.put("RevisionAccessDenied",denied);
        api.getPaths().forEach((path,item) -> {
            if (!path.startsWith("/api/tenants/{tenant}/projects/{project}/revisions/")) return;
            item.readOperations().forEach(operation -> {
                var forbidden = operation.getResponses().get("403");
                forbidden.setContent(new Content()
                        .addMediaType("application/json",new MediaType().schema(ref("RevisionFailure")))
                        .addMediaType("application/problem+json",new MediaType().schema(ref("RevisionAccessDenied"))));
            });
        });
        // The interface is also used directly as the preview request body.
        api.getPaths().get("/api/tenants/{tenant}/projects/{project}/revisions/preview").getPost()
                .getRequestBody().getContent().values().forEach(v -> v.setSchema(ref("RevisionDecision")));
    }
    private static Schema<?> copy(Schema<?> source) {
        var result = object();
        source.getProperties().forEach(result::addProperty);
        result.setRequired(new ArrayList<>(source.getProperties().keySet()));
        return result;
    }
}
