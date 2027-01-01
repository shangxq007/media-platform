package com.example.platform.web;

import com.example.platform.render.api.EffectMappingFixture;
import com.example.platform.render.app.EffectPackCatalogService;
import com.example.platform.render.app.dto.EffectPackDtos.EffectPackEffectDto;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import com.example.platform.render.app.dto.EffectPackDtos.CreateEffectPackRequest;
import com.example.platform.render.app.dto.EffectPackDtos.UpdateEffectPackRequest;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.web.effects.EffectPackController;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Run with the caller's real catalog and transaction, including the hostile tenant writes. */
public final class EffectPackAssertions {
    private EffectPackAssertions() {}

    public static void assertTenantIsolation(EffectPackCatalogService catalog,
            EffectMappingFixture registry, JdbcTemplate jdbc) throws Exception {
        var unchanged = registry.checkForShadowing("video.blur", "video.unbound");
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
            unchanged.run();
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
            unchanged.run();
            controller.deletePack("sample", "1");
            assertTrue(catalog.getPack("sample", "1", "owner").isEmpty());
            assertThrows(IllegalArgumentException.class, () -> controller.deletePack("builtin-core", "2.0.0"));
        } finally {
            TenantContext.clear();
        }
    }
}
