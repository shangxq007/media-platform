package com.example.platform.component.taxonomy;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@Disabled("Disabled for CI stabilization - Spring context loading issues")
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {
        "spring.ai.openai.api-key=test-key",
        "app.security.enabled=false",
        "app.identity.api-key-auth-enabled=false",
        "app.outbox.dispatch-interval-ms=999999999",
        "spring.flyway.enabled=false",
        "spring.sql.init.mode=always"
})
class SimpleTaxonomyTest extends PostgresTestContainerSupport {

    @Test
    void contextLoads() {
        // Just verify the application context loads
        System.out.println("Application context loaded successfully");
    }
}
