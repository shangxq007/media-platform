package com.example.platform;

import java.util.List;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Independent expectation for the production classpath on a freshly migrated database. */
final class CanonicalMigrationInventory {
    private CanonicalMigrationInventory() {}

    static final List<String> SCRIPTS = List.of(
            "V1__baseline.sql",
            "V2__domain_schemas.sql",
            "V3__revision_shot_labels.sql",
            "V4__versioned_revision_shot_labels.sql",
            "V5__creative_recipe_library.sql",
            "V6__creative_proposals.sql",
            "V7__native_worker_administration.sql",
            "V8__storyboard_versions.sql",
            "V9__creative_asset_versions.sql",
            "V10__durable_shot_generation_attempts.sql",
            "V11__generation_contact_proof.sql",
            "V12__bounded_read_sharing.sql",
            "V13__sharing_outcomes.sql",
            "V14__event_scope.sql");

    static void assertApplied(MigrationInfo[] migrations) {
        assertEquals(SCRIPTS.size(), migrations.length, "exact migration inventory");
        for (int i = 0; i < migrations.length; i++) {
            var migration = migrations[i];
            String expected = SCRIPTS.get(i);
            assertEquals(expected, migration.getScript());
            assertEquals(Integer.toString(i + 1), migration.getVersion().getVersion(), expected);
            assertEquals(MigrationState.SUCCESS, migration.getState(), expected);
        }
        assertEquals(-1975529748, migrations[0].getChecksum(), "frozen canonical V1");
    }
}
