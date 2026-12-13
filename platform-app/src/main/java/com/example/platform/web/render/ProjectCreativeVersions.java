package com.example.platform.web.render;

import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static com.example.platform.typedschema.jooq.generated.timeline.Tables.CREATIVE_ASSET_VERSION;

/** Project-owned append-only authoring documents in the V9 version library. */
@Service
@Transactional
public class ProjectCreativeVersions {
    public enum Kind { SURFACE_SCENE, SURFACE_MESH, SURFACE_MATERIAL, SOURCE_MARK, SOURCE_OBSERVATION, WORKFLOW_LAYOUT, WORKFLOW_TEMPLATE, WORKFLOW_INSTANCE }
    @io.swagger.v3.oas.annotations.media.Schema(name="ProjectCreativeVersionPin",requiredProperties={"assetId","version","contentDigest"})
    public record Pin(UUID assetId, int version, String contentDigest) {
        public Pin {
            if (assetId == null || version < 1 || contentDigest == null || !contentDigest.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("An immutable asset version and digest are required");
        }
    }
    @io.swagger.v3.oas.annotations.media.Schema(name="ProjectCreativeVersionEntry",requiredProperties={"pin","title"})
    public record Entry(Pin pin, String title) {}
    private final DSLContext db;
    private final ObjectMapper mapper;
    private final TimelineProjectAuthorizationService access;

    public ProjectCreativeVersions(DSLContext db, ObjectMapper mapper, TimelineProjectAuthorizationService access) {
        this.db = db;
        this.mapper = mapper;
        this.access = access;
    }

    static Pin pin(com.fasterxml.jackson.databind.JsonNode value) {
        if (!value.isObject() || value.size() != 3 || !value.path("assetId").isTextual()
                || !value.path("version").isInt() || !value.path("contentDigest").isTextual())
            throw new IllegalArgumentException("Invalid project dependency");
        return new Pin(UUID.fromString(value.get("assetId").textValue()),
                value.get("version").intValue(), value.get("contentDigest").textValue());
    }

    private Condition scope(String tenant, String project, Kind kind) {
        var t = CREATIVE_ASSET_VERSION;
        return t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project)).and(t.KIND.eq(kind.name()));
    }

    // Serialize the first generation too, when there is no row to lock yet.
    void lockInstallation(String tenant, String project, UUID id) {
        access.requireWrite(tenant, project);
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))", "workflow-install:" + tenant + ":" + id);
        var t = CREATIVE_ASSET_VERSION;
        if (db.fetchExists(t, t.TENANT_ID.eq(tenant).and(t.KIND.eq(Kind.WORKFLOW_INSTANCE.name()))
                .and(t.ASSET_ID.eq(id)).and(t.PROJECT_ID.ne(project))))
            throw new IllegalArgumentException("Conflicting installation identity");
    }

    Pin installationReceipt(String tenant, String project, UUID id, int generation) {
        var actor = access.requireWrite(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        return db.select(t.CONTENT_DIGEST).from(t)
                .where(scope(tenant, project, Kind.WORKFLOW_INSTANCE).and(t.ASSET_ID.eq(id))
                        .and(t.VERSION.eq(generation)).and(t.AUTHOR_ID.eq(actor.actorId())))
                .fetchOptional(r -> new Pin(id, generation, r.value1()))
                .orElseThrow(CreativeWorkflowCatalog::unavailable);
    }

    public List<Entry> heads(String tenant, String project, Kind kind) {
        access.requireRead(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        return db.select(t.ASSET_ID, t.VERSION, t.CONTENT_DIGEST, t.TITLE, t.ARCHIVED).distinctOn(t.ASSET_ID)
                .from(t).where(scope(tenant, project, kind)).orderBy(t.ASSET_ID, t.VERSION.desc())
                .fetch().stream().filter(r -> !Boolean.TRUE.equals(r.value5()))
                .map(r -> new Entry(new Pin(r.value1(), r.value2(), r.value3()), r.value4())).toList();
    }

    public List<Entry> versions(String tenant,String project,Kind kind,UUID id) {
        access.requireRead(tenant,project);
        var t=CREATIVE_ASSET_VERSION;
        return db.select(t.ASSET_ID,t.VERSION,t.CONTENT_DIGEST,t.TITLE).from(t)
                .where(scope(tenant,project,kind).and(t.ASSET_ID.eq(id))).orderBy(t.VERSION.desc())
                .fetch(r->new Entry(new Pin(r.value1(),r.value2(),r.value3()),r.value4()));
    }

    public List<Entry> allVersions(String tenant,String project,Kind kind) {
        access.requireRead(tenant,project);
        var t=CREATIVE_ASSET_VERSION;
        return db.select(t.ASSET_ID,t.VERSION,t.CONTENT_DIGEST,t.TITLE).from(t)
                .where(scope(tenant,project,kind)).orderBy(t.ASSET_ID,t.VERSION)
                .fetch(r->new Entry(new Pin(r.value1(),r.value2(),r.value3()),r.value4()));
    }

    public <T> T read(String tenant, String project, Kind kind, Pin pin, Class<T> type) {
        access.requireRead(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        JSONB body = db.select(t.DEFINITION).from(t).where(scope(tenant, project, kind))
                .and(t.ASSET_ID.eq(pin.assetId())).and(t.VERSION.eq(pin.version()))
                .and(t.CONTENT_DIGEST.eq(pin.contentDigest())).fetchOne(t.DEFINITION);
        if (body == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project asset version unavailable");
        try {
            return mapper.readValue(body.data(), type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored document failed decoding", e);
        }
    }

    public Pin save(String tenant, String project, Kind kind, UUID id, int prior, String title, Object definition) {
        return append(tenant, project, kind, id, prior, title, definition, false);
    }

    public Pin archive(String tenant, String project, Kind kind, Pin prior, String title, Object definition) {
        return append(tenant, project, kind, prior.assetId(), prior.version(), title, definition, true);
    }

    // A row lock on an immutable prior version cannot exclude a new head.
    void lockSourceMarks(String tenant, String project) {
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                "source-mark:" + tenant + ":" + project);
    }

    private Pin append(String tenant, String project, Kind kind, UUID id, int prior, String title,
                       Object definition, boolean archived) {
        String actor = access.requireWrite(tenant, project).actorId();
        if (id == null || prior < 0 || prior >= Integer.MAX_VALUE || title == null || title.isBlank() || title.length() > 120)
            throw new IllegalArgumentException("An identity, prior version and bounded title are required");
        var t = CREATIVE_ASSET_VERSION;
        if (kind == Kind.SOURCE_MARK) lockSourceMarks(tenant, project);
        var identity = scope(tenant, project, kind).and(t.ASSET_ID.eq(id));
        if (prior > 0 && !db.fetchExists(t, identity.and(t.VERSION.eq(prior)).and(t.ARCHIVED.isFalse())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Prior version unavailable");
        String digest = CreativeRecipeDefinition.digest(archived
                ? List.of(kind.name(), title, definition, "archived") : List.of(kind.name(), title, definition));
        int version = prior + 1;
        JSONB body;
        try {
            body = JSONB.valueOf(mapper.writeValueAsString(definition));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid project document", e);
        }
        int count = db.insertInto(t, t.TENANT_ID, t.PROJECT_ID, t.ASSET_ID, t.VERSION, t.PRIOR_VERSION,
                        t.KIND, t.TITLE, t.ARCHIVED, t.AUTHOR_ID, t.CONTENT_DIGEST, t.DEFINITION)
                .values(tenant, project, id, version, prior == 0 ? null : Integer.valueOf(prior),
                        kind.name(), title, archived, actor, digest, body).onConflictDoNothing().execute();
        if (count == 0 && !db.fetchExists(t, identity.and(t.VERSION.eq(version))
                .and(t.CONTENT_DIGEST.eq(digest)).and(t.AUTHOR_ID.eq(actor))))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Conflicting version. Reopen and review your draft.");
        return new Pin(id, version, digest);
    }
}
