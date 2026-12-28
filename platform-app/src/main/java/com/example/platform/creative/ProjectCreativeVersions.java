package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.JSONB;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeAssetVersion.CREATIVE_ASSET_VERSION;

/** Project-owned append-only authoring documents in the V9 version library. */
@Service
@Transactional
public class ProjectCreativeVersions {
    // These compact JSON bytes also pin historical boards, cameras and pending reviews.
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);

    public static String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | NoSuchAlgorithmException invalid) {
            throw new IllegalStateException("Cannot fingerprint creative data", invalid);
        }
    }

    public enum Kind { SURFACE_SCENE, SURFACE_MESH, SURFACE_MATERIAL, SOURCE_MARK, SOURCE_OBSERVATION, WORKFLOW_LAYOUT, WORKFLOW_TEMPLATE, WORKFLOW_INSTANCE,
        ARTICLE, ARTICLE_RECEIPT, SOURCE_LABELS }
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

    record Family<T>(String name, Class<T> type, boolean series) {
        Family(String name, Class<T> type) { this(name, type, false); }
    }

    private Condition scope(String tenant, String project, Kind kind) {
        return scope(tenant, project, kind.name());
    }

    private Condition scope(String tenant, String project, String kind) {
        var t = CREATIVE_ASSET_VERSION;
        return t.TENANT_ID.eq(tenant).and(t.PROJECT_ID.eq(project)).and(t.KIND.eq(kind));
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
        return history(tenant, project, kind.name(), java.util.Objects.requireNonNull(id), false);
    }

    List<Entry> entries(String tenant, String project, Family<?> kind, UUID id) {
        return history(tenant, project, kind.name(), id, true);
    }

    private List<Entry> history(String tenant, String project, String kind, UUID id, boolean active) {
        access.requireRead(tenant,project);
        var t=CREATIVE_ASSET_VERSION;
        var filter = scope(tenant, project, kind);
        if (id != null) filter = filter.and(t.ASSET_ID.eq(id));
        if (active) filter = filter.and(t.ARCHIVED.isFalse());
        return db.select(t.ASSET_ID,t.VERSION,t.CONTENT_DIGEST,t.TITLE).from(t)
                .where(filter).orderBy(t.ASSET_ID,t.VERSION.desc())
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
        return load(tenant, project, kind.name(), pin, type, false);
    }

    <T> T read(String tenant, String project, Family<T> kind, Pin pin) {
        return load(tenant, project, kind.name(), pin, kind.type(), true);
    }

    private <T> T load(String tenant, String project, String kind, Pin pin, Class<T> type, boolean active) {
        access.requireRead(tenant, project);
        var t = CREATIVE_ASSET_VERSION;
        JSONB body = db.select(t.DEFINITION).from(t).where(scope(tenant, project, kind))
                .and(t.ASSET_ID.eq(pin.assetId())).and(t.VERSION.eq(pin.version()))
                .and(t.CONTENT_DIGEST.eq(pin.contentDigest()))
                .and(active ? t.ARCHIVED.isFalse() : org.jooq.impl.DSL.noCondition()).fetchOne(t.DEFINITION);
        if (body == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project asset version unavailable");
        try {
            return mapper.readValue(body.data(), type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored document failed decoding", e);
        }
    }

    public Pin save(String tenant, String project, Kind kind, UUID id, int prior, String title, Object definition) {
        return append(tenant, project, kind.name(), id, prior, title, definition, false, false);
    }

    public Pin archive(String tenant, String project, Kind kind, Pin prior, String title, Object definition) {
        return append(tenant, project, kind.name(), prior.assetId(), prior.version(), title, definition, true, false);
    }

    // A row lock on an immutable prior version cannot exclude a new head.
    void lockCreativeCommand(UUID operation) {
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))", "article-command:" + operation);
    }

    void lockArticleHead(String tenant, String project, UUID id) {
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                "article-head:" + tenant + ":" + project + ":" + id);
    }

    void lockSourceMarks(String tenant, String project) {
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                "source-mark:" + tenant + ":" + project);
    }

    <T> Pin save(String tenant, String project, Family<T> kind, UUID id, int prior, String title, T value) {
        if (!kind.series() && prior != 0) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return append(tenant, project, kind.name(), id, prior, title, value, false, true);
    }

    private Pin append(String tenant, String project, String kind, UUID id, int prior, String title,
                       Object definition, boolean archived, boolean strict) {
        String actor = access.requireWrite(tenant, project).actorId();
        if (id == null || prior < 0 || prior >= Integer.MAX_VALUE || title == null || title.isBlank() || title.length() > 120)
            throw new IllegalArgumentException("An identity, prior version and bounded title are required");
        var t = CREATIVE_ASSET_VERSION;
        if (Kind.SOURCE_MARK.name().equals(kind)) lockSourceMarks(tenant, project);
        if (Kind.ARTICLE.name().equals(kind)) lockArticleHead(tenant, project, id);
        var identity = scope(tenant, project, kind).and(t.ASSET_ID.eq(id));
        if (prior > 0 && !db.fetchExists(t, identity.and(t.VERSION.eq(prior)).and(t.ARCHIVED.isFalse())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Prior version unavailable");
        String digest = ProjectCreativeVersions.digest(archived
                ? List.of(kind, title, definition, "archived") : List.of(kind, title, definition));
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
                        kind, title, archived, actor, digest, body).onConflictDoNothing().execute();
        if (count == 0 && (strict || !db.fetchExists(t, identity.and(t.VERSION.eq(version))
                .and(t.CONTENT_DIGEST.eq(digest)).and(t.AUTHOR_ID.eq(actor)))))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Conflicting version. Reopen and review your draft.");
        return new Pin(id, version, digest);
    }
}
