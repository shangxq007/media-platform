package com.example.platform.media.infrastructure.persistence;

import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import com.example.platform.shared.test.TestDatabaseSchema;
import java.sql.Connection;
import java.sql.SQLException;
import org.jooq.DSLContext;

/** Two real owners and a separate audio stream in each class's isolated database. */
final class SourceVisualSnapshotFixture {
    private SourceVisualSnapshotFixture() {}

    static Connection open() throws SQLException {
        var provider = TestDatabaseConnectionProvider.fromControlledLaunch();
        provider.validateConnection();
        TestDatabaseSchema.migrateApplication();
        return provider.openConnection();
    }

    static void seed(DSLContext dsl) {
        dsl.execute("insert into identity.tenant(id,name,created_at) values ('media-test','Media test',now())");
        for (String artifact : java.util.List.of("artifact-X", "artifact-Z")) {
            dsl.execute("""
                    insert into artifacts.artifact(id, tenant_id, content_digest, byte_length, media_type,
                        artifact_kind, state, created_at)
                    values (?, 'media-test', repeat(?, 64), 1, 'VIDEO', 'SOURCE_MEDIA', 'AVAILABLE', now())
                    """, artifact, artifact.equals("artifact-X") ? "a" : "b");
        }
        dsl.execute("insert into media.media_stream (id, artifact_id, stream_index, stream_kind, timebase_num, timebase_den) "
                + "values ('stream-A', 'artifact-X', 0, 'VIDEO', 1, 1000), ('stream-B', 'artifact-Z', 0, 'VIDEO', 1, 1000), "
                + "('stream-audio', 'artifact-X', 1, 'AUDIO', 1, 48000)");
    }
}
