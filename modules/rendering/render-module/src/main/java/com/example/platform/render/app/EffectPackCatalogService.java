package com.example.platform.render.app;

import com.example.platform.render.app.dto.EffectPackDtos.CreateEffectPackRequest;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackDto;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackEffectDto;
import com.example.platform.render.app.dto.EffectPackDtos.UpdateEffectPackRequest;
import com.example.platform.render.infrastructure.EffectDescriptor;
import com.example.platform.render.infrastructure.EffectMappingService;
import com.example.platform.render.infrastructure.EffectParameterSchema;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.Record;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.example.platform.typedschema.jooq.generated.render.tables.EffectPack.EFFECT_PACK;
import static com.example.platform.typedschema.jooq.generated.render.tables.EffectPackEffect.EFFECT_PACK_EFFECT;


@Service
public class EffectPackCatalogService {

    private static final Logger log = LoggerFactory.getLogger(EffectPackCatalogService.class);
    private static final String BUILTIN_PACK_ID = "builtin-core";
    private static final String BUILTIN_VERSION = "2.0.0";

    private final DSLContext dsl;
    private final EffectMappingService effectMapping;
    private final ObjectMapper objectMapper;

    public EffectPackCatalogService(DSLContext dsl, EffectMappingService effectMapping) {
        this.dsl = dsl;
        this.effectMapping = effectMapping;
        this.objectMapper = new ObjectMapper();
    }

    @Transactional
    public void seedBuiltinPackIfAbsent() {
        String rowId = ("epk_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        List<String> tiers = List.of("FREE", "PRO", "TEAM", "ENTERPRISE");
        int inserted = dsl.insertInto(EFFECT_PACK)
                .columns(EFFECT_PACK.ID, EFFECT_PACK.PACK_ID, EFFECT_PACK.VERSION, EFFECT_PACK.NAME,
                        EFFECT_PACK.DESCRIPTION, EFFECT_PACK.AUTHOR, EFFECT_PACK.COMPATIBILITY,
                        EFFECT_PACK.ALLOWED_TIERS, EFFECT_PACK.TENANT_ID, EFFECT_PACK.BUILTIN,
                        EFFECT_PACK.CREATED_AT, EFFECT_PACK.UPDATED_AT)
                .values(rowId, BUILTIN_PACK_ID, BUILTIN_VERSION, "Core Effects",
                        "Built-in core effects pack", "media-platform", "2.0",
                        writeJson(tiers), "", true, LocalDateTime.now(), LocalDateTime.now())
                .onConflict(EFFECT_PACK.PACK_ID, EFFECT_PACK.VERSION, EFFECT_PACK.TENANT_ID)
                .doNothing()
                .execute();
        if (inserted == 0) {
            return;
        }

        int order = 0;
        for (EffectDescriptor descriptor : effectMapping.getAllDescriptors()) {
            insertEffect(rowId, builtinEffect(descriptor), writeJson(descriptor.providerKeys()), order++);
        }
        log.info("Seeded builtin effect pack {} v{}", BUILTIN_PACK_ID, BUILTIN_VERSION);
    }

    public List<EffectPackDto> listPacks(String tenantId) {
        return dsl.select().from(EFFECT_PACK)
                .where(visibleTo(tenantId))
                .orderBy(EFFECT_PACK.BUILTIN.desc(), EFFECT_PACK.PACK_ID, EFFECT_PACK.VERSION.desc())
                .fetch(this::toPackDto);
    }

    private static org.jooq.Condition visibleTo(String tenantId) {
        requireTenant(tenantId);
        return EFFECT_PACK.BUILTIN.isTrue().and(EFFECT_PACK.TENANT_ID.eq(""))
                .or(EFFECT_PACK.TENANT_ID.eq(tenantId).and(EFFECT_PACK.BUILTIN.isFalse()));
    }

    private static void requireTenant(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("Tenant is required");
        }
    }

    public Optional<EffectPackDto> getPack(String packId, String version, String tenantId) {
        Record row = dsl.select()
                .from(EFFECT_PACK)
                .where(EFFECT_PACK.PACK_ID.eq(packId))
                .and(EFFECT_PACK.VERSION.eq(version))
                .and(visibleTo(tenantId))
                .fetchOne();
        return row == null ? Optional.empty() : Optional.of(toPackDto(row));
    }

    @Transactional
    public EffectPackDto createCustomPack(String tenantId, CreateEffectPackRequest request) {
        requireTenant(tenantId);
        if (request.packId() == null || request.packId().isBlank()) {
            throw new IllegalArgumentException("packId is required");
        }
        if (BUILTIN_PACK_ID.equals(request.packId())) {
            throw new IllegalArgumentException("Cannot create pack with reserved id: " + BUILTIN_PACK_ID);
        }
        String rowId = ("epk_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        String version = request.version() != null ? request.version() : "1.0.0";
        dsl.insertInto(EFFECT_PACK)
                .columns(EFFECT_PACK.ID, EFFECT_PACK.PACK_ID, EFFECT_PACK.VERSION, EFFECT_PACK.NAME,
                        EFFECT_PACK.DESCRIPTION, EFFECT_PACK.AUTHOR, EFFECT_PACK.COMPATIBILITY,
                        EFFECT_PACK.ALLOWED_TIERS, EFFECT_PACK.TENANT_ID, EFFECT_PACK.BUILTIN,
                        EFFECT_PACK.CREATED_AT, EFFECT_PACK.UPDATED_AT)
                .values(rowId, request.packId(), version, request.name(),
                        request.description(), request.author(),
                        request.compatibility() != null ? request.compatibility() : "2.0",
                        writeJson(request.allowedTiers()), tenantId, false,
                        LocalDateTime.now(), LocalDateTime.now())
                .execute();
        insertCustomEffects(rowId, request.effects(), Map.of());
        return getPack(request.packId(), version, tenantId).orElseThrow();
    }

    @Transactional
    public EffectPackDto updateCustomPack(String tenantId, String packId, String version,
                                          UpdateEffectPackRequest request) {
        Record row = findOwnedPackRow(packId, version, tenantId);
        dsl.update(EFFECT_PACK)
                .set(EFFECT_PACK.NAME, request.name())
                .set(EFFECT_PACK.DESCRIPTION, request.description())
                .set(EFFECT_PACK.AUTHOR, request.author())
                .set(EFFECT_PACK.COMPATIBILITY, request.compatibility())
                .set(EFFECT_PACK.ALLOWED_TIERS, writeJson(request.allowedTiers()))
                .set(EFFECT_PACK.UPDATED_AT, LocalDateTime.now())
                .where(EFFECT_PACK.ID.eq(row.get(EFFECT_PACK.ID, String.class)))
                .execute();
        replaceEffects(row.get(EFFECT_PACK.ID, String.class), request.effects());
        return getPack(packId, version, tenantId).orElseThrow();
    }

    @Transactional
    public void deleteCustomPack(String tenantId, String packId, String version) {
        Record row = findOwnedPackRow(packId, version, tenantId);
        String rowId = row.get(EFFECT_PACK.ID, String.class);
        dsl.deleteFrom(EFFECT_PACK_EFFECT)
                .where(EFFECT_PACK_EFFECT.PACK_ROW_ID.eq(rowId))
                .execute();
        dsl.deleteFrom(EFFECT_PACK)
                .where(EFFECT_PACK.ID.eq(rowId))
                .execute();
    }

    private Record findOwnedPackRow(String packId, String version, String tenantId) {
        requireTenant(tenantId);
        Record row = dsl.select()
                .from(EFFECT_PACK)
                .where(EFFECT_PACK.PACK_ID.eq(packId))
                .and(EFFECT_PACK.VERSION.eq(version))
                .and(EFFECT_PACK.TENANT_ID.eq(tenantId))
                .and(EFFECT_PACK.BUILTIN.eq(false))
                .forUpdate()
                .fetchOne();
        if (row == null) {
            throw new IllegalArgumentException("Custom effect pack not found: " + packId + "@" + version);
        }
        return row;
    }

    private void replaceEffects(String packRowId, List<EffectPackEffectDto> effects) {
        // Legacy internal metadata stays with the same pack/key. It never selects an implementation.
        var stored = dsl.select(EFFECT_PACK_EFFECT.EFFECT_KEY, EFFECT_PACK_EFFECT.PROVIDER_MAPPINGS)
                .from(EFFECT_PACK_EFFECT)
                .where(EFFECT_PACK_EFFECT.PACK_ROW_ID.eq(packRowId))
                .fetchMap(EFFECT_PACK_EFFECT.EFFECT_KEY, EFFECT_PACK_EFFECT.PROVIDER_MAPPINGS);
        dsl.deleteFrom(EFFECT_PACK_EFFECT).where(EFFECT_PACK_EFFECT.PACK_ROW_ID.eq(packRowId)).execute();
        insertCustomEffects(packRowId, effects, stored);
    }

    private void insertCustomEffects(String packRowId, List<EffectPackEffectDto> effects, Map<String, String> stored) {
        if (effects != null) {
            int order = 0;
            for (var effect : effects) {
                insertEffect(packRowId, effect, stored.get(effect.effectKey()), order++);
            }
        }
    }

    private EffectPackEffectDto builtinEffect(EffectDescriptor descriptor) {
        Map<String, Object> schema = new LinkedHashMap<>();
        for (EffectParameterSchema param : descriptor.paramSchemas()) {
            Map<String, Object> def = new LinkedHashMap<>();
            def.put("type", param.type());
            def.put("defaultValue", param.defaultValue());
            if (param.min() != null) {
                def.put("min", param.min());
            }
            if (param.max() != null) {
                def.put("max", param.max());
            }
            def.put("description", param.description());
            schema.put(param.name(), def);
        }
        return new EffectPackEffectDto(descriptor.effectKey(), descriptor.displayName(),
                descriptor.category(), descriptor.description(), schema, descriptor.defaultParams(),
                descriptor.allowedTiers(), descriptor.taxonomyCategory(), descriptor.isEffect());
    }

    private void insertEffect(String packRowId, EffectPackEffectDto effect, String internalMappings, int order) {
        var e = EFFECT_PACK_EFFECT;
        dsl.insertInto(e)
                .columns(e.ID, e.PACK_ROW_ID, e.EFFECT_KEY, e.DISPLAY_NAME, e.CATEGORY, e.DESCRIPTION,
                        e.PARAMETER_SCHEMA, e.DEFAULT_VALUES, e.PROVIDER_MAPPINGS, e.ALLOWED_TIERS,
                        e.SORT_ORDER, e.TAXONOMY_CATEGORY, e.IS_EFFECT)
                .values("efx_" + java.util.UUID.randomUUID().toString().replace("-", ""), packRowId,
                        effect.effectKey(), effect.displayName(), effect.category(), effect.description(),
                        writeJson(effect.parameterSchema()), writeJson(effect.defaultValues()),
                        internalMappings, writeJson(effect.allowedTiers()), order, effect.taxonomyCategory(),
                        effect.isEffect() == null || effect.isEffect())
                .execute();
    }

    private EffectPackEffectDto toEffectDto(Record row, boolean currentBuiltin) {
        var e = EFFECT_PACK_EFFECT;
        String key = row.get(e.EFFECT_KEY);
        String taxonomy = row.get(e.TAXONOMY_CATEGORY);
        Boolean isEffect = row.get(e.IS_EFFECT);
        // Original built-ins stored no classification and inherited the column's true default.
        // Project only known standard keys without modifying historical rows or tenant metadata.
        if (currentBuiltin && taxonomy == null) {
            var standard = effectMapping.getDescriptor(key);
            if (standard.isPresent()) {
                taxonomy = standard.get().taxonomyCategory();
                isEffect = standard.get().isEffect();
            }
        }
        return new EffectPackEffectDto(key, row.get(e.DISPLAY_NAME), row.get(e.CATEGORY),
                row.get(e.DESCRIPTION), readMap(row.get(e.PARAMETER_SCHEMA)), readMap(row.get(e.DEFAULT_VALUES)),
                readStringList(row.get(e.ALLOWED_TIERS)), taxonomy, isEffect);
    }

    private EffectPackDto toPackDto(Record row) {
        boolean currentBuiltin = Boolean.TRUE.equals(row.get(EFFECT_PACK.BUILTIN))
                && BUILTIN_PACK_ID.equals(row.get(EFFECT_PACK.PACK_ID))
                && BUILTIN_VERSION.equals(row.get(EFFECT_PACK.VERSION));
        var effects = dsl.select().from(EFFECT_PACK_EFFECT)
                .where(EFFECT_PACK_EFFECT.PACK_ROW_ID.eq(row.get(EFFECT_PACK.ID)))
                .orderBy(EFFECT_PACK_EFFECT.SORT_ORDER)
                .fetch(effect -> toEffectDto(effect, currentBuiltin));
        return new EffectPackDto(
                row.get(EFFECT_PACK.PACK_ID, String.class),
                row.get(EFFECT_PACK.VERSION, String.class),
                row.get(EFFECT_PACK.NAME, String.class),
                row.get(EFFECT_PACK.DESCRIPTION, String.class),
                row.get(EFFECT_PACK.AUTHOR, String.class),
                row.get(EFFECT_PACK.COMPATIBILITY, String.class),
                readStringList(row.get(EFFECT_PACK.ALLOWED_TIERS, String.class)),
                row.get(EFFECT_PACK.BUILTIN, Boolean.class),
                row.get(EFFECT_PACK.TENANT_ID, String.class),
                effects);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value != null ? value : List.of());
        } catch (Exception e) {
            throw new IllegalStateException("JSON write failed", e);
        }
    }

    private Map<String, Object> readMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<String> readStringList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            return List.of();
        }
    }
}
