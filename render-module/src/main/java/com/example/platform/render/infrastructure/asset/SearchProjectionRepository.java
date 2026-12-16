package com.example.platform.render.infrastructure.asset;

import com.example.platform.render.domain.asset.search.SearchProjection;
import java.time.LocalDateTime;
import org.jooq.impl.DSL;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.*;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.analytics.tables.SearchProjection.SEARCH_PROJECTION;


@Repository
public class SearchProjectionRepository {

    private final DSLContext dsl;

    public SearchProjectionRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void upsert(SearchProjection proj) {
        LocalDateTime now = LocalDateTime.now();
        String searchText = proj.searchText() != null ? proj.searchText() : "";
        var t = SEARCH_PROJECTION;
        // Only the PostgreSQL full-text functions need native expressions. Bind all text.
        var vector = DSL.field("to_tsvector('simple', {0})", t.SEARCH_VECTOR.getDataType(), DSL.val(searchText));
        var row = dsl.newRecord(t.fields());
        row.set(t.ARTIFACT_ID, proj.assetId());
        row.set(t.TENANT_ID, proj.tenantId());
        row.set(t.PROJECT_ID, proj.projectId());
        row.set(t.FILENAME, proj.filename());
        row.set(t.ASSET_TYPE, proj.assetType());
        row.set(t.TRANSCRIPT_TEXT, proj.transcriptText());
        row.set(t.SCENE_LABELS, encode(proj.sceneLabels()));
        row.set(t.OBJECTS, encode(proj.objects()));
        row.set(t.BRANDS, encode(proj.brands()));
        row.set(t.PEOPLE, encode(proj.people()));
        row.set(t.CLASSIFICATION, proj.classification());
        row.set(t.LICENSE, proj.license());
        row.set(t.PUBLISH_STATUS, proj.publishStatus());
        row.set(t.SEARCH_TEXT, searchText);
        row.set(t.UPDATED_AT, now);
        if (dsl.insertInto(t).set(row).set(t.SEARCH_VECTOR, vector)
                .onConflict(t.ARTIFACT_ID).doUpdate().set(row).set(t.SEARCH_VECTOR, vector)
                .where(t.TENANT_ID.eq(proj.tenantId()), t.PROJECT_ID.eq(proj.projectId()))
                .execute() != 1) throw new IllegalStateException("Projection scope mismatch");
    }

    public Optional<SearchProjection> findByAssetId(String tenantId, String projectId, String assetId) {
        Record r = dsl.select().from(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.ARTIFACT_ID.eq(assetId))
                .and(SEARCH_PROJECTION.TENANT_ID.eq(tenantId))
                .and(SEARCH_PROJECTION.PROJECT_ID.eq(projectId)).fetchOne();
        return r == null || !current(r) ? Optional.empty() : Optional.of(map(r));
    }

    public List<SearchProjection> ftsSearch(String query, String tenantId, String projectId, int limit) {
        if (query == null || query.isBlank()) return listByProject(tenantId, projectId, limit);
        var t = SEARCH_PROJECTION;
        var terms = DSL.field("plainto_tsquery('simple', {0})", Object.class, DSL.val(query));
        var score = DSL.field("ts_rank({0}, {1})", Double.class, t.SEARCH_VECTOR, terms);
        return dsl.select(t.fields()).select(score).from(t)
                .where(t.TENANT_ID.eq(tenantId), t.PROJECT_ID.eq(projectId))
                .and(DSL.condition("{0} @@ {1}", t.SEARCH_VECTOR, terms).or(t.SEARCH_TEXT.containsIgnoreCase(query)))
                .orderBy(score.desc(), t.ARTIFACT_ID.asc()).limit(limit)
                .fetch().stream().filter(SearchProjectionRepository::current)
                .map(row -> map(row, row.get(score))).toList();
    }

    public List<SearchProjection> listByProject(String tenantId, String projectId, int limit) {
        return dsl.select().from(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.PROJECT_ID.eq(projectId))
                .and(SEARCH_PROJECTION.TENANT_ID.eq(tenantId))
                .orderBy(SEARCH_PROJECTION.UPDATED_AT.desc(), SEARCH_PROJECTION.ARTIFACT_ID.asc())
                .limit(limit)
                .fetch().stream().filter(SearchProjectionRepository::current).map(SearchProjectionRepository::map).toList();
    }

    public void delete(String assetId) {
        dsl.deleteFrom(SEARCH_PROJECTION)
                .where(SEARCH_PROJECTION.ARTIFACT_ID.eq(assetId)).execute();
    }

    private static SearchProjection map(Record r) { return map(r, 0); }

    private static SearchProjection map(Record r, double score) {
        return new SearchProjection(
                r.get(SEARCH_PROJECTION.ARTIFACT_ID),
                r.get(SEARCH_PROJECTION.TENANT_ID),
                r.get(SEARCH_PROJECTION.PROJECT_ID),
                r.get(SEARCH_PROJECTION.FILENAME),
                r.get(SEARCH_PROJECTION.ASSET_TYPE),
                r.get(SEARCH_PROJECTION.TRANSCRIPT_TEXT),
                parseList(r.get(SEARCH_PROJECTION.SCENE_LABELS)),
                parseList(r.get(SEARCH_PROJECTION.OBJECTS)),
                parseList(r.get(SEARCH_PROJECTION.BRANDS)),
                parseList(r.get(SEARCH_PROJECTION.PEOPLE)),
                r.get(SEARCH_PROJECTION.CLASSIFICATION),
                r.get(SEARCH_PROJECTION.LICENSE),
                r.get(SEARCH_PROJECTION.PUBLISH_STATUS),
                r.get(SEARCH_PROJECTION.SEARCH_TEXT), score);
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PREFIX = "json.v1:";

    // Legacy comma-delimited data is ambiguous. Require an authoritative rebuild.
    private static boolean current(Record row) {
        var t = SEARCH_PROJECTION;
        return List.of(t.SCENE_LABELS, t.OBJECTS, t.BRANDS, t.PEOPLE).stream()
                .allMatch(field -> row.get(field) != null && row.get(field).startsWith(PREFIX));
    }

    private static String encode(List<String> values) {
        try {
            return PREFIX + JSON.writeValueAsString(values);
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid search labels", invalid);
        }
    }

    private static List<String> parseList(String text) {
        try {
            return JSON.readValue(text.substring(PREFIX.length()),
                    new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {});
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Invalid projection payload", invalid);
        }
    }
}
