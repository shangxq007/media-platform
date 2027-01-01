package com.example.platform.artifact.testutil;

import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import javax.sql.DataSource;
import org.jooq.DSLContext;
import org.jooq.SQLDialect;
import org.jooq.conf.RenderNameCase;
import org.jooq.conf.Settings;
import org.jooq.impl.DSL;

/** Each slot receives a disposable PG18 database migrated by the controlled Flyway bootstrap. */
public final class ArtifactSchemaFixture {
    private ArtifactSchemaFixture() {}

    public static DSLContext migrated(DataSource dataSource) {
        var provider = TestDatabaseConnectionProvider.fromControlledLaunch();
        if (!provider.isIsolatedLocalResource() || !"pgsuite".equals(provider.runId())) {
            throw new IllegalStateException("Artifact fixtures require a class-owned local PG18 database");
        }
        var dsl = DSL.using(dataSource, SQLDialect.POSTGRES,
                new Settings().withRenderNameCase(RenderNameCase.LOWER));
        boolean ready = dsl.fetchOne("""
                select exists (select 1 from public.flyway_schema_history
                    where version = '1' and checksum = -1975529748 and success)
                    and exists (select 1 from public.flyway_schema_history
                    where version = '2' and script = 'V2__domain_schemas.sql' and success)
                    and not exists (select 1 from public.flyway_schema_history where not success)
                    and to_regclass('artifacts.artifact_relation') is not null
                    and to_regclass('timeline.timeline_revision') is not null
                """).get(0, Boolean.class);
        if (!ready) throw new IllegalStateException("Expected canonical V1 and domain relocation");
        return dsl;
    }

    public static void seedRevision(DSLContext dsl, String tenant, String project, String revision) {
        dsl.execute("insert into identity.tenant(id,name,status,created_at) values (?,?,'ACTIVE',now())",
                tenant, "Pin test");
        dsl.execute("insert into identity.project(id,tenant_id,name,created_at) values (?,?,?,now())",
                project, tenant, "Pin project");
        dsl.execute("""
                insert into timeline.timeline_snapshot(id,tenant_id,project_id,payload_json,schema_version)
                values ('snapshot-1',?,?,'{"schemaVersion":"timeline-2.0","tracks":[]}', 'timeline-2.0')
                """, tenant, project);
        dsl.execute("""
                insert into timeline.timeline_revision(id,tenant_id,project_id,revision_number,snapshot_id,
                    content_hash,schema_version,source,created_at)
                values (?,?,?,1,'snapshot-1',?,'timeline-2.0','pin-test',now())
                """, revision, tenant, project, "c".repeat(64));
    }
}
