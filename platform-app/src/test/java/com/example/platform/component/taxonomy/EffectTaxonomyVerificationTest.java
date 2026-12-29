package com.example.platform.component.taxonomy;

import com.example.platform.render.app.EffectPackCatalogService;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackEffectDto;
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
