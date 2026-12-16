package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.timeline.tables.CreativeAssetVersion.CREATIVE_ASSET_VERSION;

/** Read side of the project version library, restricted to the authorized catalog window. */
@Repository
class SourceLabelHeads {
    record Head(int version, ProjectSources.Labels labels) {}

    private final DSLContext db;
    private final ObjectMapper mapper;
    private final TimelineProjectAuthorizationService access;

    SourceLabelHeads(DSLContext db, ObjectMapper mapper, TimelineProjectAuthorizationService access) {
        this.db = db;
        this.mapper = mapper;
        this.access = access;
    }

    // A separate statement before the first catalog read gives a waiting writer a fresh
    // READ COMMITTED snapshot. Rebuild and save hold the same lock through publication.
    void lockProject(String tenant, String project) {
        db.fetch("select pg_advisory_xact_lock(hashtextextended(?, 0))",
                "source-labels:" + tenant.length() + ":" + tenant + project);
    }

    Map<UUID, Head> latest(String tenant, String project, List<UUID> ids) {
        access.requireRead(tenant, project);
        if (ids.isEmpty()) return Map.of();
        var t = CREATIVE_ASSET_VERSION;
        return db.select(t.ASSET_ID, t.VERSION, t.DEFINITION).distinctOn(t.ASSET_ID).from(t)
                .where(t.TENANT_ID.eq(tenant), t.PROJECT_ID.eq(project),
                        t.KIND.eq(ProjectCreativeVersions.Kind.SOURCE_LABELS.name()), t.ASSET_ID.in(ids))
                .orderBy(t.ASSET_ID, t.VERSION.desc())
                .fetchMap(t.ASSET_ID, row -> {
                    try {
                        return new Head(row.value2(), mapper.readValue(row.value3().data(), ProjectSources.Labels.class));
                    } catch (JsonProcessingException invalid) {
                        throw new IllegalStateException("Stored labels failed decoding", invalid);
                    }
                });
    }
}
