package com.example.platform.component.taxonomy;

import com.example.platform.render.app.EffectPackCatalogService;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "app.outbox.dispatcher-enabled=false")
@ActiveProfiles("test")
class SimpleTaxonomyTest extends PostgresTestContainerSupport {

    @Test
    void contextLoads(@Autowired EffectPackCatalogService catalog) {
        assertTrue(catalog.listPacks("viewer").stream().anyMatch(p -> p.builtin()
                && "builtin-core".equals(p.packId()) && !p.effects().isEmpty()));
    }
}
