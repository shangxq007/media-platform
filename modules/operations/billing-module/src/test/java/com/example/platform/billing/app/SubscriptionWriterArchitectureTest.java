package com.example.platform.billing.app;

import static com.example.platform.billing.architecture.BillingSchemaAssertions.ROOT;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.assertNoWriter;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import org.junit.jupiter.api.Test;

class SubscriptionWriterArchitectureTest {

    @Test
    void noProductionSubscriptionWrites() throws IOException {
        assertNoWriter("subscription_contract", "subscription_command");
    }

    @Test
    void subscriptionProjectionAndRepositoryAreAbsent() {
        var root = ROOT.resolve("modules/operations/billing-module/src/main/java/com/example/platform/billing");
        assertFalse(Files.exists(root.resolve("app/BillingProjectionService.java")));
        assertFalse(Files.exists(root.resolve("infrastructure/SubscriptionJdbcRepository.java")));
    }
}
