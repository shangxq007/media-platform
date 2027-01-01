package com.example.platform.config;

import com.example.platform.config.app.ConfigService;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Require the write to return before forcing a rollback on the same connection. */
public final class ConfigRollbackFixture {
    private ConfigRollbackFixture() {}

    public static void rollbackWrite(BeanFactory context, PlatformTransactionManager tm, String namespace) {
        var failure = new IllegalStateException("rollback configuration");
        var configs = context.getBean(ConfigService.class);
        var caught = assertThrows(IllegalStateException.class, () ->
                new TransactionTemplate(tm).executeWithoutResult(tx -> {
                    configs.upsert(namespace, "mode", "3");
                    throw failure;
                }));
        assertSame(failure, caught);
    }
}
