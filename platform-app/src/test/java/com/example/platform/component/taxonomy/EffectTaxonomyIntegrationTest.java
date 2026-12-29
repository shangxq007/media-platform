package com.example.platform.component.taxonomy;

import com.example.platform.render.app.EffectPackCatalogService;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "app.outbox.dispatcher-enabled=false")
@ActiveProfiles("test")
class EffectTaxonomyIntegrationTest extends PostgresTestContainerSupport {

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void verifyEffectPackEffectSchema() {
        var types = jdbc.queryForList("""
                SELECT column_name || '=' || data_type
                FROM information_schema.columns
                WHERE table_schema='render' AND table_name='effect_pack_effect'
                    AND column_name IN ('taxonomy_category','is_effect')
                """, String.class);
        assertEquals(Set.of("taxonomy_category=character varying", "is_effect=boolean"), Set.copyOf(types));
    }

    @Test
    void verifyDataBackfill(@Autowired EffectPackCatalogService catalog) {
        var before = catalog.getPack("builtin-core", "2.0.0", "viewer").orElseThrow();
        catalog.seedBuiltinPackIfAbsent();
        assertEquals(before, catalog.getPack("builtin-core", "2.0.0", "viewer").orElseThrow());
        assertEquals("temporal", category("video.fade_in"));
        assertEquals("filter", category("video.blur"));
        assertEquals("color", category("video.brightness"));
        assertEquals("composite", category("video.watermark"));
    }

    private String category(String key) {
        return jdbc.queryForObject("""
                SELECT e.taxonomy_category FROM render.effect_pack_effect e
                JOIN render.effect_pack p ON p.id=e.pack_row_id
                WHERE p.builtin AND p.pack_id='builtin-core' AND p.version='2.0.0'
                    AND p.tenant_id='' AND e.effect_key=? AND e.is_effect
                """, String.class, key);
    }

    @Test
    void verifyAllTaxonomyCategories() {
        var categories = jdbc.queryForList("""
                SELECT DISTINCT taxonomy_category FROM render.effect_pack_effect
                WHERE taxonomy_category IS NOT NULL
                """, String.class);
        assertTrue(categories.containsAll(Set.of("temporal", "filter", "color", "composite",
                "packaging", "cloud_rendering")), categories::toString);
    }
}
