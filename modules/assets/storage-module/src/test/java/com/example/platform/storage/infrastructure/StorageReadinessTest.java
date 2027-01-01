package com.example.platform.storage.infrastructure;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StorageReadinessTest {
    @Test
    void reportsOnlyTheThreeDeploymentFacts() {
        var settings = new StorageS3Properties();
        assertFalse(settings.deployment().enabled());
        settings.setEnabled(true);
        settings.setDefaultBucket("local");
        assertEquals(new com.example.platform.storage.api.StorageReadiness.Snapshot(true, "GENERIC", "local"),
                settings.deployment());
    }
}
