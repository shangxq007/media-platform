package com.example.platform.component.workspace;

import com.example.platform.shared.test.TestDatabaseConnectionProvider;
import java.util.List;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.*;

/** Seeds the class-owned PostgreSQL database before Spring starts. No schema substitution. */
@org.springframework.modulith.NamedInterface("scope-upgrade-tests")
public final class WorkspaceScopeUpgrade {
    private WorkspaceScopeUpgrade() {}

    public static boolean appliesTo(String selected) {
        return AccountResourceExecutionAcceptanceTest.class.getName().equals(selected)
                || IdentityScopeCorrectionsTest.class.getName().equals(selected)
                || MissingTenantAssignmentMigrationTest.class.getName().equals(selected);
    }

    public static void upgrade(TestDatabaseConnectionProvider provider, String selected) throws Exception {
        assertTrue(provider.isIsolatedLocalResource() && "pgsuite".equals(provider.runId()));
        try (var connection = provider.openConnection()) {
            var db = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertTrue(db.queryForObject("select to_regclass('public.flyway_schema_history') is null", Boolean.class));
            var config = Flyway.configure().dataSource(provider.jdbcUrl(), provider.username(), provider.secret())
                    .defaultSchema("public").locations("classpath:db/migration").validateMigrationNaming(true);
            assertEquals(1, config.target("1").load().migrate().migrationsExecuted);
            assertEquals(-1975529748, db.queryForObject(
                    "select checksum from public.flyway_schema_history where version='1' and success", Integer.class));
            seed(db, selected);
            var before = assignments(db, "public");
            // beforeMigrate validates the frozen V1 catalog before the actual V2 relocation.
            assertEquals(1, config.target("2").load().migrate().migrationsExecuted);
            assertTrue(db.queryForObject("select to_regclass('public.user_role_assignment') is null", Boolean.class));
            assertEquals(before, assignments(db, "identity"));
            var latest = config.target(org.flywaydb.core.api.MigrationVersion.LATEST).load();
            assertTrue(latest.migrate().success);
            latest.validate();
            assertEquals(before, assignments(db, "identity"));
            assertEquals(0, db.queryForObject("select count(*) from identity.account", Integer.class));
            assertEquals(0, db.queryForObject(
                    "select count(*) from identity.user_role_assignment where share_epoch is null", Integer.class));
            System.out.println("V1_ROLE_SCOPE " + selected + " checksum=-1975529748 preserved=" + before.size());
        }
    }

    private static List<Map<String,Object>> assignments(JdbcTemplate db, String schema) {
        return db.queryForList("select id,tenant_id,workspace_id,project_id,user_id,role_id,assigned_by,"
                + "created_at,scope_unresolved from " + schema + ".user_role_assignment order by id");
    }

    private static void seed(JdbcTemplate db, String selected) {
        db.update("insert into public.tenant(id,name,status,created_at) values ('tenant-old','Old','ACTIVE',now())");
        db.update("insert into public.\"user\"(id,tenant_id,username,email,role,status,created_at) "
                + "values ('member-old','tenant-old','old','same@test.invalid','MEMBER','ACTIVE',now())");
        db.update("insert into public.project(id,tenant_id,name,status,created_at) "
                + "values ('project-old','tenant-old','Old','ACTIVE',now())");
        db.update("insert into public.workspace(id,tenant_id,name,status,created_at,updated_at) "
                + "values ('workspace-old','tenant-old','Old','ACTIVE',now(),now())");
        db.update("insert into public.role(id,role_key,name,scope,created_at) "
                + "values ('role-old-read','SCOPE_UPGRADE_READ','Scoped read','WORKSPACE',now())");
        db.update("insert into public.permission(id,permission_key,name,resource_type,created_at) "
                + "values ('old-read','READ','Read','PROJECT',now()) on conflict(permission_key) do nothing");
        db.update("insert into public.role_permission(id,role_id,permission_id,created_at) "
                + "select 'old-rp','role-old-read',id,now() from public.permission where permission_key='READ'");
        // Both supported V1 lineages already contain project_id and scope_unresolved.
        // An identifier in workspace_id alone never establishes a project or tenant grant.
        db.update("""
                insert into public.user_role_assignment
                    (id,tenant_id,user_id,role_id,workspace_id,project_id,scope_unresolved,created_at)
                values ('role-old','tenant-old','member-old','role-old-read',null,'project-old',false,now()),
                       ('tenant-role','tenant-old','member-old','role-old-read',null,null,false,now()),
                       ('ambiguous-project','tenant-old','member-old','role-old-read','project-old',null,true,now()),
                       ('ambiguous-tenant','tenant-old','member-old','role-old-read','tenant-old',null,true,now())
                """);
        if (IdentityScopeCorrectionsTest.class.getName().equals(selected)) {
            for (var kind : List.of("collision", "workspace", "project", "conflict")) {
                for (boolean absent : List.of(false, true)) {
                    assignment(db, kind + "-" + absent, kind, "ACTIVE", absent);
                }
            }
        }
        if (MissingTenantAssignmentMigrationTest.class.getName().equals(selected)) {
            for (var scope : List.of("workspace", "tenant", "project")) {
                for (var state : List.of("ACTIVE", "INACTIVE")) {
                    assignment(db, scope + "-" + state + "-false", scope, state, false);
                }
                if (!scope.equals("project")) {
                    for (boolean absent : List.of(false, true)) {
                        assignment(db, scope + "-missing-" + absent, scope, "missing", absent);
                    }
                }
            }
        }
    }

    private static void assignment(JdbcTemplate db, String key, String kind, String state, boolean absent) {
        String tenant = "t-" + key, workspace = "w-" + key, project = "p-" + key;
        boolean missing = state.equals("missing");
        boolean conflict = kind.equals("conflict");
        boolean collision = kind.equals("collision");
        if (!missing) {
            db.update("insert into public.tenant(id,name,status,created_at) values (?,'Historical',?,now())",
                    tenant, state.equals("INACTIVE") ? "SUSPENDED" : state);
        }
        db.update("insert into public.\"user\"(id,tenant_id,username,email,role,status,created_at) "
                + "values (?,?,'history',?,'MEMBER','ACTIVE',now())", "u-" + key, tenant, key + "@test.invalid");
        if (!kind.equals("project")) {
            db.update("insert into public.workspace(id,tenant_id,name,status,created_at,updated_at) "
                    + "values (?,?,'Historical','ACTIVE',now(),now())", workspace, conflict ? "tenant-old" : tenant);
        }
        if (!missing && !kind.equals("workspace")) {
            db.update("insert into public.project(id,tenant_id,name,status,created_at) "
                    + "values (?,?,'Historical','ACTIVE',now())", collision || conflict ? workspace : project, tenant);
        }
        db.update("""
                insert into public.user_role_assignment
                    (id,tenant_id,workspace_id,project_id,user_id,role_id,assigned_by,created_at,scope_unresolved)
                values (?,?,?,?,?,'role-old-read','historical-owner',now(),?)
                """, key, absent ? null : tenant,
                kind.equals("project") || kind.equals("tenant") ? null : workspace,
                kind.equals("project") ? project : null, "u-" + key, missing || absent || conflict || collision);
    }
}
