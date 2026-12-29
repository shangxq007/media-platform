package com.example.platform.billing.app;

import static com.example.platform.billing.architecture.BillingSchemaAssertions.ROOT;
import static com.example.platform.billing.architecture.BillingSchemaAssertions.assertSoleWriter;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class SubscriptionWriterArchitectureTest {

    @Test
    void subscriptionJdbcRepositoryIsTheOnlyProductionContractSqlWriter() throws IOException {
        assertSoleWriter("SubscriptionJdbcRepository", "subscription_contract");
    }

    @Test
    void projectionExposesNoMutationMethodsOrRepositoryWrites() throws IOException {
        List<String> methodNames = Arrays.stream(BillingProjectionService.class.getDeclaredMethods())
                .map(Method::getName).toList();
        assertFalse(methodNames.contains("activateSubscription"));
        assertFalse(methodNames.contains("updateInvoice"));
        assertFalse(methodNames.contains("createContract"));
        String source = Files.readString(ROOT.resolve(
                "billing-module/src/main/java/com/example/platform/billing/app/BillingProjectionService.java"));
        assertFalse(source.contains(".save("));
        assertFalse(source.contains("tenantOrDefault"));
        assertFalse(source.contains("\"tenant\""));
    }
}
