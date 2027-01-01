package com.example.platform.render.infrastructure.asset;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.springframework.stereotype.Repository;
import static com.example.platform.typedschema.jooq.generated.render.tables.AssetSemanticMetadata.ASSET_SEMANTIC_METADATA;


@Repository
public class AssetSemanticMetadataRepository {

    private final DSLContext dsl;

    public AssetSemanticMetadataRepository(DSLContext dsl) {
        this.dsl = dsl;
    }

    public void update(String assetId, String assetVersion, String status, String language, String semanticJson) {
        int changed=dsl.update(ASSET_SEMANTIC_METADATA)
                .set(ASSET_SEMANTIC_METADATA.STATUS, status)
                .set(ASSET_SEMANTIC_METADATA.LANGUAGE, language)
                .set(ASSET_SEMANTIC_METADATA.SEMANTIC_JSON, semanticJson)
                .set(ASSET_SEMANTIC_METADATA.UPDATED_AT, LocalDateTime.now())
                .where(ASSET_SEMANTIC_METADATA.ARTIFACT_ID.eq(assetId)).and(ASSET_SEMANTIC_METADATA.ASSET_VERSION.eq(assetVersion))
                .execute();
        if(changed!=1)throw new IllegalStateException("Semantic metadata missing or version changed");
    }

    public Optional<SemanticRow> findById(String assetId) {
        Record r = dsl.select().from(ASSET_SEMANTIC_METADATA)
                .where(ASSET_SEMANTIC_METADATA.ARTIFACT_ID.eq(assetId))
                .fetchOne();
        return r == null ? Optional.empty() : Optional.of(map(r));
    }

    public java.util.List<SemanticRow> forAuthorizedWindow(java.util.Set<String> ids) {
        if (ids.isEmpty()) return java.util.List.of();
        if (ids.size() > 200) throw new IllegalArgumentException("Observation window exceeded");
        return dsl.selectFrom(ASSET_SEMANTIC_METADATA)
                .where(ASSET_SEMANTIC_METADATA.ARTIFACT_ID.in(ids))
                .fetch(AssetSemanticMetadataRepository::map);
    }

    public Optional<SemanticRow> lock(String id) {
        return dsl.selectFrom(ASSET_SEMANTIC_METADATA)
                .where(ASSET_SEMANTIC_METADATA.ARTIFACT_ID.eq(id)).forUpdate()
                .fetchOptional().map(AssetSemanticMetadataRepository::map);
    }

    private static SemanticRow map(Record r) {
        return new SemanticRow(
                r.get(ASSET_SEMANTIC_METADATA.ARTIFACT_ID),
                r.get(ASSET_SEMANTIC_METADATA.ASSET_VERSION),
                r.get(ASSET_SEMANTIC_METADATA.STATUS),
                r.get(ASSET_SEMANTIC_METADATA.LANGUAGE),
                r.get(ASSET_SEMANTIC_METADATA.SEMANTIC_JSON),
                toOffsetDateTime(r.get(ASSET_SEMANTIC_METADATA.CREATED_AT)),
                toOffsetDateTime(r.get(ASSET_SEMANTIC_METADATA.UPDATED_AT)));
    }

    private static OffsetDateTime toOffsetDateTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof OffsetDateTime odt) {
            return odt;
        }
        if (value instanceof java.time.Instant instant) {
            return instant.atOffset(java.time.ZoneOffset.UTC);
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.atOffset(java.time.ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toInstant().atOffset(java.time.ZoneOffset.UTC);
        }
        return OffsetDateTime.parse(String.valueOf(value));
    }

    public record SemanticRow(String assetId, String assetVersion, String status,
                                String language, String semanticJson,
                                OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
}
