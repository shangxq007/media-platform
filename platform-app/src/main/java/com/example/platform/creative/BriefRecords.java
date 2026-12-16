package com.example.platform.creative;

import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeAssetVersion.CREATIVE_ASSET_VERSION;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.BriefWorkflow.*;
import com.example.platform.creative.ProjectCreativeVersions.Entry;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

/** Immutable brief documents in the creative library. Only the workflow owner
 * stores execution state. Only the document and board owners save their edits. */
@Repository
class BriefRecords {
    record Family<T>(String name, Class<T> type) {}
    static final Family<BriefTemplate> BRIEF_TEMPLATE = new Family<>("BRIEF_TEMPLATE", BriefTemplate.class);
    static final Family<BriefRun> BRIEF_RUN = new Family<>("BRIEF_RUN", BriefRun.class);
    static final Family<Decision> BRIEF_DECISION = new Family<>("BRIEF_DECISION", Decision.class);
    static final Family<Choice> BRIEF_REVIEW = new Family<>("BRIEF_REVIEW", Choice.class);
    record Operation(String digest) {}
    static final Family<Operation> BRIEF_RECEIPT = new Family<>("BRIEF_RECEIPT", Operation.class);

    private final DSLContext db;
    private final TimelineProjectAuthorizationService access;
    private final ObjectMapper json;

    BriefRecords(DSLContext db, TimelineProjectAuthorizationService access, ObjectMapper json) {
        this.db = db;
        this.access = access;
        this.json = json;
    }

    List<Entry> entries(String tenant, String project, Family<?> kind, UUID id) {
        access.requireRead(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        var scope = t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project)).and(t.KIND.eq(kind.name()));
        if (id != null) scope = scope.and(t.ASSET_ID.eq(id));
        return db.select(t.ASSET_ID, t.VERSION, t.CONTENT_DIGEST, t.TITLE).from(t)
                .where(scope.and(t.ARCHIVED.isFalse())).orderBy(t.ASSET_ID, t.VERSION.desc())
                .fetch(r -> new Entry(new Pin(r.value1(), r.value2(), r.value3()), r.value4()));
    }

    <T> T read(String tenant, String project, Family<T> kind, Pin pin) {
        access.requireRead(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        var value = db.select(t.DEFINITION).from(t)
                .where(t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project)).and(t.KIND.eq(kind.name()))
                        .and(t.ASSET_ID.eq(pin.assetId())).and(t.VERSION.eq(pin.version()))
                        .and(t.CONTENT_DIGEST.eq(pin.contentDigest())).and(t.ARCHIVED.isFalse()))
                .fetchOptional(t.DEFINITION).orElseThrow(CreativeWorkflowCatalog::unavailable);
        try {
            return json.readValue(value.data(), kind.type());
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Unreadable brief document", e);
        }
    }

    <T> Pin save(String tenant, String project, Family<T> kind, UUID id, int prior, String label, T value) {
        String actor = access.requireWrite(tenant, project).actorId();
        // Publications, assignments and operation receipts are singletons.
        // Only branch decisions have an append-only succession of attempts.
        var history = entries(tenant, project, kind, id);
        if ((kind != BRIEF_DECISION && prior != 0) || history.size() != prior)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Check the recorded brief attempt");
        int next = Math.incrementExact(prior);
        var digest = CreativeRecipeDefinition.digest(List.of(kind.name(), label, value));
        var t = CREATIVE_ASSET_VERSION;
        try {
            int written = db.insertInto(t, t.TENANT_ID, t.PROJECT_ID, t.ASSET_ID, t.VERSION, t.PRIOR_VERSION,
                            t.KIND, t.TITLE, t.ARCHIVED, t.AUTHOR_ID, t.CONTENT_DIGEST, t.DEFINITION)
                    .values(tenant, project, id, next, prior == 0 ? null : Integer.valueOf(prior),
                            kind.name(), label, false, actor, digest, JSONB.valueOf(json.writeValueAsString(value)))
                    .onConflictDoNothing().execute();
            if (written != 1)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Concurrent decision. Refresh the brief.");
            return new Pin(id, next, digest);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid brief document", e);
        }
    }
}
