package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.operation.application.CreativeRecipeDefinition.*;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineBatchCommandMapper;
import com.example.platform.operation.batch.*;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.typedschema.jooq.generated.timeline.tables.records.CreativeRecipeRecord;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeRecipe.CREATIVE_RECIPE;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeRecipeGrant.CREATIVE_RECIPE_GRANT;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeRecipeVersion.CREATIVE_RECIPE_VERSION;

/** Library writes and grant changes serialize on a lineage. Adoption joins the normal timeline writer transaction. */
@Service
public class CreativeRecipeLibrary {
    public record Save(String name, String baseRevisionId, String baseContentHash, int expectedVersion, List<Capture> slots) {}
    public record Version(String recipeId, String ownerProjectId, int version, String name, String contentDigest,
                          CreativeRecipeDefinition definition, boolean archived) {}
    public record Adoption(String batchId, String refId, String baseRevisionId, String baseContentHash,
                           String contentDigest, List<Binding> bindings) {}
    public record Review(Version recipe, Expansion expansion, BatchPreview preview) {}
    record Prepared(Version recipe, Expansion expansion, OperationBatchRequest batch, String grantBasis) {}

    private final DSLContext db;
    private final ObjectMapper json;
    private final TimelineProjectAuthorizationService auth;
    private final TimelineRevisionCommands revisions;
    private final TimelineBatchCommandMapper mapper;
    private final BatchInvocationPort batches;

    public CreativeRecipeLibrary(DSLContext db, ObjectMapper json, TimelineProjectAuthorizationService auth,
            TimelineRevisionCommands revisions, TimelineBatchCommandMapper mapper, BatchInvocationPort batches) {
        this.db = db; this.json = json; this.auth = auth; this.revisions = revisions; this.mapper = mapper; this.batches = batches;
    }

    @Transactional
    public Version save(String tenant, String project, String recipeId, Save input) {
        var actor = auth.requireWrite(tenant, project);
        if (input.name() == null || input.name().isBlank() || input.name().length() > 120) throw new IllegalArgumentException("Enter a recipe name of up to 120 characters");
        var definition = CreativeRecipeDefinition.capture(document(tenant, project, input.baseRevisionId(), input.baseContentHash()), input.slots());
        var recipe = CREATIVE_RECIPE;
        int version;
        if (recipeId == null) {
            if (input.expectedVersion() != 0) throw conflict("A new recipe starts at version one");
            recipeId = UUID.randomUUID().toString();
            version = 1;
            db.insertInto(recipe).set(recipe.TENANT_ID, tenant).set(recipe.RECIPE_ID, recipeId)
                .set(recipe.OWNER_PROJECT_ID, project).set(recipe.CURRENT_VERSION, version).execute();
        } else {
            var lineage = owned(tenant, project, recipeId);
            if (lineage.getArchived() || lineage.getCurrentVersion() != input.expectedVersion())
                throw conflict("Refresh the library and select the current active version to publish");
            version = Math.incrementExact(input.expectedVersion());
            db.update(recipe).set(recipe.CURRENT_VERSION, version).where(recipe.TENANT_ID.eq(tenant).and(recipe.RECIPE_ID.eq(recipeId))).execute();
        }
        var digest = CreativeRecipeDefinition.digest(definition);
        var v = CREATIVE_RECIPE_VERSION;
        db.insertInto(v, v.TENANT_ID, v.RECIPE_ID, v.VERSION, v.NAME, v.CONTENT_DIGEST, v.DEFINITION, v.AUTHOR_ID, v.SOURCE_REVISION_ID)
            .values(tenant, recipeId, version, input.name().strip(), digest, encode(definition), actor.actorId(), input.baseRevisionId())
            .execute();
        return new Version(recipeId, project, version, input.name().strip(), digest, definition, false);
    }

    @Transactional(readOnly = true)
    public List<Version> list(String tenant, String project) {
        auth.requireRead(tenant, project);
        var r = CREATIVE_RECIPE; var v = CREATIVE_RECIPE_VERSION; var g = CREATIVE_RECIPE_GRANT;
        return db.select(r.RECIPE_ID, r.OWNER_PROJECT_ID, v.VERSION, v.NAME, v.CONTENT_DIGEST, v.DEFINITION, r.ARCHIVED)
            .from(r).join(v).on(v.TENANT_ID.eq(r.TENANT_ID).and(v.RECIPE_ID.eq(r.RECIPE_ID)))
            .where(r.TENANT_ID.eq(tenant).and(r.OWNER_PROJECT_ID.eq(project).or(r.ARCHIVED.isFalse().andExists(
                    db.selectOne().from(g).where(g.TENANT_ID.eq(r.TENANT_ID).and(g.RECIPE_ID.eq(r.RECIPE_ID)).and(g.DESTINATION_PROJECT_ID.eq(project)))))))
            .orderBy(v.NAME, r.RECIPE_ID, v.VERSION.desc())
            .fetch(row -> new Version(row.value1(),row.value2(),row.value3(),row.value4(),row.value5(),decode(row.value6()),row.value7()));
    }

    @Transactional
    public void share(String tenant, String project, String id, String destination, boolean allow) {
        auth.requireWrite(tenant, project);
        var lineage = owned(tenant, project, id);
        if (project.equals(destination)) throw new IllegalArgumentException("Select another project");
        var g = CREATIVE_RECIPE_GRANT;
        if (allow) {
            if (lineage.getArchived()) throw conflict("Recipe is archived");
            auth.requireRead(tenant, destination);
            db.insertInto(g).set(g.TENANT_ID,tenant).set(g.RECIPE_ID,id).set(g.DESTINATION_PROJECT_ID,destination).onConflictDoNothing().execute();
        } else {
            db.deleteFrom(g).where(g.TENANT_ID.eq(tenant).and(g.RECIPE_ID.eq(id)).and(g.DESTINATION_PROJECT_ID.eq(destination))).execute();
        }
    }

    @Transactional
    public void archive(String tenant, String project, String id, int expectedVersion) {
        auth.requireWrite(tenant, project);
        var lineage = owned(tenant, project, id);
        if (lineage.getCurrentVersion() != expectedVersion) throw conflict("Review the current library version before archiving");
        var r = CREATIVE_RECIPE;
        db.update(r).set(r.ARCHIVED,true).where(r.TENANT_ID.eq(tenant).and(r.RECIPE_ID.eq(id))).execute();
    }

    @Transactional
    public Review preview(String tenant, String project, String id, int version, Adoption request) {
        var actor = auth.requireRead(tenant, project);
        var plan = prepare(tenant, project, id, version, request, false);
        return new Review(plan.recipe(), plan.expansion(), batches.preview(plan.batch(), OperationBatchContext.preview(actor,"creative-recipe")));
    }

    @Transactional
    public BatchCommitResult apply(String tenant, String project, String id, int version, Adoption request, String confirmation) {
        var actor = auth.requireWrite(tenant, project);
        var plan = prepare(tenant, project, id, version, request, true);
        var context = OperationBatchContext.apply(request.batchId(), actor, null, "creative-recipe", confirmation);
        return plan.recipe().archived() ? batches.replayCompleted(plan.batch(), context) : batches.commit(plan.batch(), context);
    }

    Prepared prepare(String tenant, String project, String id, int version, Adoption request, boolean confirming) {
        if (!"main".equals(request.refId())) throw conflict("Select the main editing ref for a picture recipe");
        var lineage = lock(tenant,id);
        var g = CREATIVE_RECIPE_GRANT;
        String grantBasis = "owner";
        if (!project.equals(lineage.getOwnerProjectId())) {
            grantBasis = db.select(g.GRANT_INSTANCE).from(g).where(g.TENANT_ID.eq(tenant).and(g.RECIPE_ID.eq(id)).and(g.DESTINATION_PROJECT_ID.eq(project)))
                    .fetchOptional(g.GRANT_INSTANCE).orElseThrow(CreativeRecipeLibrary::unavailable).toString();
        }
        if (lineage.getArchived() && !confirming) throw conflict("Recipe archived; select an active version");
        var v = CREATIVE_RECIPE_VERSION;
        var record = db.selectFrom(v).where(v.TENANT_ID.eq(tenant).and(v.RECIPE_ID.eq(id)).and(v.VERSION.eq(version))).fetchOptional().orElseThrow(CreativeRecipeLibrary::unavailable);
        if (!record.getContentDigest().equals(request.contentDigest())) throw conflict("Recipe content pin changed");
        var definition = decode(record.getDefinition());
        var expansion = definition.expand(document(tenant,project,request.baseRevisionId(),request.baseContentHash()),request.bindings());
        var pinned = new Version(id,lineage.getOwnerProjectId(),version,record.getName(),record.getContentDigest(),definition,lineage.getArchived());
        var command = new TimelineBatchCommand(request.batchId(), request.baseRevisionId(),request.baseContentHash(),
                "Apply " + pinned.name() + " v" + version, expansion.operations(), request.refId());
        var slots = expansion.bindings().stream().map(b -> new RecipeAdoption.Slot(b.placement().slot(),
                b.placement().clipId(), b.placement().artifactId(), b.placement().contentDigest(),
                b.placement().streamId(), b.start(), b.duration())).toList();
        var batch = mapper.toBatchRequest(tenant,project,command).withRecipe(new RecipeAdoption(id,version,pinned.contentDigest(),
                CreativeRecipeDefinition.digest(slots), slots));
        return new Prepared(pinned,expansion,batch,grantBasis);
    }

    TimelineDocument document(String tenant,String project,String revisionId,String hash) {
        var revision = revisions.findById(tenant,revisionId);
        if (revision == null || !project.equals(revision.productId())) throw unavailable();
        if (!revision.semanticContext().timelineContentDigest().equals(hash)) throw conflict("Revision content pin changed");
        return revisions.findPayloadDocument(tenant,revisionId).orElseThrow(CreativeRecipeLibrary::unavailable);
    }

    private CreativeRecipeRecord owned(String tenant,String project,String id) {
        var lineage = lock(tenant,id);
        if (!project.equals(lineage.getOwnerProjectId())) throw unavailable();
        return lineage;
    }
    private CreativeRecipeRecord lock(String tenant,String id) {
        var r = CREATIVE_RECIPE;
        return db.selectFrom(r).where(r.TENANT_ID.eq(tenant).and(r.RECIPE_ID.eq(id))).forUpdate().fetchOptional().orElseThrow(CreativeRecipeLibrary::unavailable);
    }
    private JSONB encode(CreativeRecipeDefinition value) {
        try { return JSONB.valueOf(json.writeValueAsString(value)); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Recipe encoding failed",invalid); }
    }
    private CreativeRecipeDefinition decode(JSONB value) {
        try { return json.readValue(value.data(),CreativeRecipeDefinition.class); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Unreadable saved recipe version",invalid); }
    }
    private static ResponseStatusException unavailable() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Recipe or revision unavailable"); }
    private static ResponseStatusException conflict(String message) { return new ResponseStatusException(HttpStatus.CONFLICT,message); }
}
