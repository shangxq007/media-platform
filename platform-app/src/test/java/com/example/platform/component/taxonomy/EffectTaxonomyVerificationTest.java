package com.example.platform.component.taxonomy;

import com.example.platform.render.app.EffectPackCatalogService;
import com.example.platform.render.app.dto.EffectPackDtos.CreateEffectPackRequest;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackEffectDto;
import com.example.platform.render.app.dto.EffectPackDtos.UpdateEffectPackRequest;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.web.effects.EffectPackController;
import java.util.List;
import org.springframework.transaction.annotation.Transactional;
import com.example.platform.render.infrastructure.EffectMappingService;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "app.outbox.dispatcher-enabled=false")
@ActiveProfiles("test")
class EffectTaxonomyVerificationTest extends PostgresTestContainerSupport {

    @Autowired
    private EffectPackCatalogService catalog;

    private Map<String, EffectPackEffectDto> effects() {
        var pack = catalog.getPack("builtin-core", "2.0.0", "viewer").orElseThrow();
        assertTrue(pack.builtin());
        assertFalse(pack.effects().isEmpty());
        return pack.effects().stream().collect(Collectors.toMap(EffectPackEffectDto::effectKey, e -> e));
    }

    @Test
    void verifyEffectPackEffectSchema(@Autowired JdbcTemplate jdbc) {
        assertTrue(jdbc.queryForObject("""
                SELECT count(*) FROM render.effect_pack_effect
                WHERE taxonomy_category IS NOT NULL AND is_effect IS NOT NULL
                """, Integer.class) > 0);
    }

    @Test
    void verifyDataBackfill(@Autowired EffectMappingService registry) {
        var fade = effects().get("video.fade_in");
        assertEquals("temporal", fade.taxonomyCategory());
        assertEquals(Boolean.TRUE, fade.isEffect());
        assertEquals("temporal", registry.getDescriptor("video.fade_in").orElseThrow().taxonomyCategory());
        assertFalse(effects().get("video.vignette").allowedTiers().contains("FREE"));
    }

    @Test
    void verifyAllTaxonomyCategories() {
        var rows = effects();
        assertEquals("temporal", rows.get("video.fade_out").taxonomyCategory());
        assertEquals("filter", rows.get("video.blur").taxonomyCategory());
        for (var row : rows.values()) {
            assertNotNull(row.taxonomyCategory(), row::effectKey);
            assertNotEquals("unsupported", row.taxonomyCategory(), row::effectKey);
        }
    }

    @Test
    @Transactional
    void tenantCatalogCannotRegisterAnImplementationOrChangeBuiltins(
            @Autowired EffectMappingService registry, @Autowired JdbcTemplate jdbc) throws Exception {
        var original = registry.getDescriptor("video.blur").orElseThrow();
        var unbound = new EffectPackEffectDto("video.unbound", "Unbound", "video", "Custom",
                Map.of(), Map.of(), List.of("FREE"), "filter", true);
        var shadow = new EffectPackEffectDto("video.blur", "Other", "video", "Custom",
                Map.of(), Map.of(), List.of("TEAM"), "color", false);
        var custom = List.of(unbound, shadow);
        var request = new CreateEffectPackRequest("sample", "1", "Sample", "", "owner", "2.0",
                List.of("TEAM"), custom);
        var controller = new EffectPackController(catalog);
        assertThrows(PlatformException.class, controller::listPacks);
        assertThrows(PlatformException.class, () -> controller.createPack(request));
        assertThrows(IllegalArgumentException.class, () -> catalog.listPacks(" "));
        try {
            TenantContext.set("owner");
            assertEquals(custom, controller.createPack(request).getBody().effects());
            assertTrue(registry.getDescriptor("video.unbound").isEmpty());
            assertEquals(original, registry.getDescriptor("video.blur").orElseThrow());
            TenantContext.set("other");
            assertThrows(IllegalArgumentException.class, () -> controller.getPack("sample", "1"));
            assertThrows(IllegalArgumentException.class, () -> controller.deletePack("sample", "1"));
            var update = new UpdateEffectPackRequest("Changed", "", "owner", "2.0", List.of("TEAM"), custom);
            assertThrows(IllegalArgumentException.class, () -> controller.updatePack("sample", "1", update));
            assertTrue(controller.listPacks().stream().allMatch(pack -> pack.builtin()));
            TenantContext.set("owner");
            assertEquals(1, jdbc.update("""
                    UPDATE render.effect_pack_effect SET provider_mappings='["historical"]'
                    WHERE effect_key='video.unbound'
                    """));
            var result = controller.updatePack("sample", "1", update);
            assertEquals(custom, result.effects());
            assertEquals("[\"historical\"]", jdbc.queryForObject("""
                    SELECT provider_mappings FROM render.effect_pack_effect WHERE effect_key='video.unbound'
                    """, String.class));
            var json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(controller.listPacks());
            assertFalse(json.contains("historical"));
            assertFalse(json.contains("providerMappings"));
            assertTrue(registry.getDescriptor("video.unbound").isEmpty());
            assertEquals(original, registry.getDescriptor("video.blur").orElseThrow());
            controller.deletePack("sample", "1");
            assertTrue(catalog.getPack("sample", "1", "owner").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> controller.deletePack("builtin-core", "2.0.0"));
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    @Transactional
    void legacyBuiltinProjectionDoesNotRewriteHistory(@Autowired JdbcTemplate jdbc) {
        assertEquals(1, jdbc.update("""
                UPDATE render.effect_pack_effect SET taxonomy_category=NULL, is_effect=true
                WHERE effect_key='video.dash_drm' AND pack_row_id IN
                (SELECT id FROM render.effect_pack WHERE builtin AND pack_id='builtin-core' AND version='2.0.0')
                """));
        catalog.seedBuiltinPackIfAbsent();
        var operation = effects().get("video.dash_drm");
        assertEquals("packaging", operation.taxonomyCategory());
        assertEquals(Boolean.FALSE, operation.isEffect());
        assertEquals(1, jdbc.queryForObject("""
                SELECT count(*) FROM render.effect_pack_effect
                WHERE effect_key='video.dash_drm' AND taxonomy_category IS NULL AND is_effect
                """, Integer.class));
    }

    @Test
    void verifyNonEffectOperations(@Autowired EffectMappingService registry) {
        var rows = effects();
        for (var key : Set.of("video.dash_drm", "video.shotstack_template", "video.remotion_template",
                "video.blender_scene")) {
            var row = rows.get(key);
            assertEquals("video.dash_drm".equals(key) ? "packaging" : "cloud_rendering", row.taxonomyCategory());
            assertEquals(Boolean.FALSE, row.isEffect());
            assertEquals(Boolean.FALSE, registry.getDescriptor(key).orElseThrow().isEffect());
        }
    }
}
