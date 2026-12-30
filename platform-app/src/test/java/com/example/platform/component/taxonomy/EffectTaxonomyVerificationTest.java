package com.example.platform.component.taxonomy;

import com.example.platform.render.app.EffectPackCatalogService;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackEffectDto;
import org.springframework.transaction.annotation.Transactional;
import com.example.platform.render.api.EffectMappingFixture;
import com.example.platform.web.EffectPackAssertions;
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

    private final EffectPackCatalogService catalog;
    private final EffectMappingFixture registry;

    @Autowired
    EffectTaxonomyVerificationTest(EffectPackCatalogService catalog, org.springframework.beans.factory.BeanFactory context) {
        this.catalog = catalog;
        this.registry = new EffectMappingFixture(context);
    }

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
    void verifyDataBackfill() {
        var fade = effects().get("video.fade_in");
        assertEquals("temporal", fade.taxonomyCategory());
        assertEquals(Boolean.TRUE, fade.isEffect());
        registry.assertCategory("video.fade_in", "temporal");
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
            @Autowired JdbcTemplate jdbc) throws Exception {
        EffectPackAssertions.assertTenantIsolation(catalog, registry, jdbc);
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
    void verifyNonEffectOperations() {
        var rows = effects();
        for (var key : Set.of("video.dash_drm", "video.shotstack_template", "video.remotion_template",
                "video.blender_scene")) {
            var row = rows.get(key);
            assertEquals("video.dash_drm".equals(key) ? "packaging" : "cloud_rendering", row.taxonomyCategory());
            assertEquals(Boolean.FALSE, row.isEffect());
            registry.assertNotEffect(key);
        }
    }
}
