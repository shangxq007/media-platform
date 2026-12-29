package com.example.platform.web;

import com.example.platform.identity.app.SharedResourceService;
import com.example.platform.identity.app.SharedResourceCollaborationAccessAdapter;
import com.example.platform.identity.app.GrantSharedResourceRequest;

import com.example.platform.audit.app.AdminAuditPublisherImpl;
import com.example.platform.audit.app.AuditPortAdapter;
import com.example.platform.audit.app.AuditService;
import com.example.platform.identity.api.authorization.AuthorizationDeniedException;
import com.example.platform.identity.app.*;
import com.example.platform.observability.context.ObservationContext;
import com.example.platform.render.app.RenderSurfaceAuthorization;
import com.example.platform.security.AdminAuditHelper;
import com.example.platform.security.RequestAttributesCanonicalActorResolver;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.PlatformException;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.web.collaboration.*;
import com.example.platform.security.TimelineProjectAuthorizationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.flywaydb.core.Flyway;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.concurrent.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Local PG18, real scope, transaction and audit implementations. Authentication is
 * supplied at the trusted request boundary. Technical outcomes do not define delegation policy.
 */
class SharedResourceLifecycleL2IT extends PostgresTestContainerSupport {
    private static final String MY = "/api/me/shared-resources";
    private static final String ADMIN = "/api/admin/shared-resources/grants";
    private static final String PROJECT = "/api/identity/projects/p";
    private static final String TABLE = "entitlement.shared_resource_grant";
    private final ObjectMapper json = new ObjectMapper();
    private final DriverManagerDataSource source = new DriverManagerDataSource();
    private JdbcTemplate db;
    private MockMvc http;
    private CollaborationController ordinary;
    private RenderSurfaceAuthorization renderReads;
    private SharedResourceAdminController management;
    private SharedResourceCollaborationAccessAdapter access;

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    private AnnotationConfigApplicationContext wire() {
        var spring = new AnnotationConfigApplicationContext();
        spring.register(Transactions.class);
        spring.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
        var dsl = DSL.using(new TransactionAwareDataSourceProxy(source), SQLDialect.POSTGRES);
        var users = new UserRepository(dsl);
        var members = new AccountMembershipService(db, users, spring.getDefaultListableBeanFactory().getBeanProvider(WorkspaceService.class));
        var actors = new RequestAttributesCanonicalActorResolver(members);
        ObservationContext context = () -> new ObservationContext.Snapshot("trace", "request",
                SecurityContextHolder.getContext().getAuthentication().getName());
        var audit = new AuditPortAdapter(new AuditService(dsl, null), context);
        var identity = SharingAssembly.install(spring, dsl, db, users, actors, audit);
        var permissions = identity.permissions();
        var auth = identity.auth();
        var query = identity.query();
        var publisher = new AdminAuditPublisherImpl(audit, context);
        ProjectReadMvcFixture.register(spring, query, publisher);
        spring.refresh();
        var service = spring.getBean(SharedResourceService.class);
        assertTrue(org.springframework.aop.support.AopUtils.isAopProxy(service));
        access = new SharedResourceCollaborationAccessAdapter(org.mockito.Mockito.mock(com.example.platform.identity.app.WorkspaceService.class), actors, auth);
        management = new SharedResourceAdminController(service, new AdminAuditHelper(publisher));
        var reads = new TimelineProjectAuthorizationService(auth, actors);
        renderReads = new RenderSurfaceAuthorization(auth, actors);
        // Only project and recipient projections are asserted. Commercial data and
        // feature flags remain unavailable in this isolated MVC slice.
        var spaces = identity.spaces();
        var me = new MeController(spaces, query, permissions, null, null, null, audit, service);
        ordinary = new CollaborationController(service);
        var controllers = new java.util.ArrayList<>(spring.getBeansWithAnnotation(
                org.springframework.web.bind.annotation.RestController.class).values());
        controllers.addAll(List.of(ordinary, management, me));
        http = MockMvcBuilders.standaloneSetup(controllers.toArray()).build();
        return spring;
    }

    private void seed() {
        db.update("insert into identity.tenant(id,name,created_at) values ('t','Tenant',now()),('other','Other',now())");
        db.update("insert into identity.workspace(id,tenant_id,name,created_at,updated_at) values ('w','t','Workspace',now(),now())");
        db.update("insert into identity.project(id,tenant_id,workspace_id,name,created_at) values ('p','t','w','Project',now())");
        db.update("""
                insert into render.render_job(id,tenant_id,project_id,timeline_snapshot_id,profile,
                    status,created_at,initiator_type,initiator_id,initiator_tenant_id)
                values ('e','t','p','snapshot','test','QUEUED',now(),'USER','a','t')
                """);
        db.update("insert into identity.role(id,role_key,name,scope,created_at) values ('reader','VIEWER','Viewer','WORKSPACE',now())");
        db.update("insert into identity.permission(id,permission_key,name,created_at) values ('read','READ','Read',now())");
        db.update("insert into identity.role_permission(id,role_id,permission_id,created_at) values ('rp','reader','read',now())");
        for (String id : List.of("a", "b", "admin", "witness")) {
            db.update("insert into identity.account(id,issuer,subject,status,created_at) values (?,'local',?,'ACTIVE',now())", id, "subject-" + id);
            db.update("""
                    insert into identity."user"(id,tenant_id,account_id,username,email,role,created_at)
                    values (?,'t',?,?,?, ?,now())
                    """, id, id, id, id + "@example.invalid", id.equals("admin") ? "ADMIN" : "MEMBER");
            db.update("insert into identity.workspace_member(id,workspace_id,user_id,role,joined_at,updated_at) values (?,'w',?,'MEMBER',now(),now())", id, id);
        }
        db.update("update identity.project set share_owner_id='a' where id='p'");
        db.update("insert into identity.role(id,role_key,name,scope,created_at) values ('manage','MANAGE','Manage','TENANT',now())");
        for (String permission : List.of("SHARE_CURRENT", "SHARE_HISTORY", "SHARE_REVOKE",
                "SHARE_CUSTODY_CURRENT", "SHARE_CUSTODY_HISTORY", "SHARE_CUSTODY_REVOKE")) {
            db.update("insert into identity.permission(id,permission_key,name,created_at) values (?,?,?,now())",
                    permission, permission, permission);
            db.update("insert into identity.role_permission(id,role_id,permission_id,created_at) values (?,'manage',?,now())",
                    permission, permission);
        }
        db.update("insert into identity.user_role_assignment(id,tenant_id,user_id,role_id,created_at) values ('manager','t','admin','manage',now())");
        readRole("a");
    }

    private void readRole(String member) {
        db.update("insert into identity.user_role_assignment(id,tenant_id,workspace_id,user_id,role_id,created_at) values (?,'t','w',?,'reader',now())", member, member);
    }

    private static void clear() {
        RequestContextHolder.resetRequestAttributes();
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    private MockHttpServletRequest member(String id) {
        clear();
        TenantContext.set("t");
        String role = id.equals("admin") ? "ADMIN" : "MEMBER";
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                id, null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
        var request = new MockHttpServletRequest();
        request.setAttribute("auth.subject", "subject-" + id);
        request.setAttribute("jwt.issuer", "local");
        request.setAttribute("jwt.subject", id);
        request.setAttribute("jwt.tenantId", "t");
        request.setAttribute("jwt.roles", List.of(role));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    private JsonNode perform(String id, MockHttpServletRequestBuilder request, int status) throws Exception {
        var attrs = member(id);
        try {
            for (String key : List.of("auth.subject", "jwt.issuer", "jwt.subject", "jwt.tenantId", "jwt.roles")) {
                request.requestAttr(key, attrs.getAttribute(key));
            }
            var result = http.perform(request).andReturn();
            var response = result.getResponse();
            assertEquals(status, response.getStatus(), () -> String.valueOf(result.getHandler()));
            var handler = (org.springframework.web.method.HandlerMethod) result.getHandler();
            System.out.printf("F2A mvc=%s actor=%s status=%d%n", handler.getMethod().getName(), id, status);
            return json.readTree(response.getContentAsByteArray());
        } finally {
            clear();
        }
    }

    private int count(String where, Object... args) {
        // Outside an active transaction the non-pooling data source opens a fresh
        // connection for each observation. The rollback control also reads inside its own transaction.
        return new JdbcTemplate(source).queryForObject("select count(*) from " + where, Integer.class, args);
    }

    private String grant(String type, String resource) throws Exception {
        var body = json.createObjectNode().put("resourceType", type).put("resourceId", resource)
                .put("sharedWithUserId", "b");
        var result = perform("a", post(MY + "/grants").contentType("application/json").content(body.toString()), 200);
        String id = result.required("grantId").asText();
        assertEquals(1, count(TABLE + " where grant_id=? and tenant_id='t' and shared_by_user_id='a' "
                + "and shared_with_user_id='b' and resource_type=? and resource_id=? and permission='READ' and status='ACTIVE'",
                id, type, resource));
        return id;
    }

    private void observe(String phase, int sharedProjects, int exports, boolean independentRead) throws Exception {
        var records = perform("b", get(MY), 200);
        assertEquals(sharedProjects, records.required("sharedProjects").size());
        assertEquals(exports, records.required("sharedExports").size());
        assertEquals(0, perform("witness", get(MY), 200).required("totalShared").asInt());
        member("b");
        assertEquals(sharedProjects > 0, access.hasSharedAccess("t", "b", "project", "p", "read"));
        assertEquals(exports > 0, access.hasSharedAccess("t", "b", "export", "e", "read"));
        assertFalse(access.hasSharedAccess("t", "b", "project", "p", "write"));
        clear();
        int visible = independentRead ? 1 : 0;
        assertEquals(visible, perform("b", get("/api/me/projects"), 200).required("total").asInt());
        assertEquals(visible, perform("b", get("/api/me/dashboard"), 200).required("recentProjects").size());
        if (!phase.equals("membershipLoss")) {
            var selected = perform("b", get("/api/me/dashboard").param("workspaceId", "w"), 200);
            assertEquals("w", selected.required("workspace").required("id").asText());
            assertEquals(visible, selected.required("recentProjects").size());
        }
        assertEquals(visible, perform("b", get("/api/identity/tenants/t/projects"), 200).size());
        if (independentRead) {
            assertEquals("p", perform("b", get(PROJECT), 200).required("id").asText());
            member("b");
            try {
                assertEquals("b", renderReads.requireProjectRead("t","p").actorId());
            } finally {
                clear();
            }
        } else {
            member("b");
            try {
                var denied = assertThrows(jakarta.servlet.ServletException.class,
                        () -> perform("b", get(PROJECT), 200));
                assertInstanceOf(AuthorizationDeniedException.class, denied.getCause());
                member("b");
                assertThrows(AuthorizationDeniedException.class, () -> renderReads.requireProjectRead("t","p"));
                System.out.println("F2A b directDecisions=project,render:denied");
            } finally {
                clear();
            }
        }
        System.out.printf("F2A phase=%s projects=%d exports=%d independentRead=%s witness=0 rows=%d revoked=%d audits=%d outbox=%d%n",
                phase, sharedProjects, exports, independentRead, count(TABLE),
                count(TABLE + " where status='REVOKED'"), count("policy.audit_records"), count("infrastructure.outbox_events"));
    }

    // Preserve the exact old grant identity. An ambiguous historical session
    // cannot authorize a same-named job or be used as a current share target.
    private void exportIdentity() throws Exception {
        db.update("""
                insert into render.render_job(id,tenant_id,project_id,timeline_snapshot_id,profile,
                    status,created_at,initiator_type,initiator_id,initiator_tenant_id)
                values ('same','t','p','snapshot','test','QUEUED',now(),'USER','a','t')
                """);
        String first = grant("export", "same");
        legacyConfirmationCannotTransfer(first);
        assertExportVisible(true);
        db.update("""
                insert into render.client_export_session(id,tenant_id,workspace_id,project_id,user_id)
                values ('same','t','w','p','a')
                """);
        assertExportVisible(false);
        member("a");
        try {
            assertThrows(PlatformException.class, () -> ordinary.revokeMyGrant(first, null));
        } finally {
            clear();
        }

        // Replace the job instance while the collision is present. Clearing
        // this fixture collision must never retarget the earlier grant.
        db.update("update render.render_job set id='old-same' where id='same'");
        db.update("update render.render_job set id='same' where id='old-same'");
        db.update("delete from render.client_export_session where id='same'");
        assertExportVisible(false);
        perform("a", delete(MY + "/grants/" + first), 404);
        assertEquals(1, count(TABLE + " where grant_id=? and status='ACTIVE'", first));
        String second = grant("export", "same");
        perform("admin", delete(ADMIN + "/" + first), 200);
        assertEquals(1, count(TABLE + " where grant_id=? and status='REVOKED'", first));
        assertExportVisible(true);
        perform("a", delete(MY + "/grants/" + second), 200);
        assertExportVisible(false);
    }

    private void legacyConfirmationCannotTransfer(String first) {
        var transactions = new DataSourceTransactionManager(source);
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            db.update("update render.render_job set id='other-job' where id='same'");
            db.update("""
                    insert into render.client_export_session(id,tenant_id,workspace_id,project_id,user_id)
                    values ('same','t','w','p','a')
                    """);
            // Recreate an actual pre-retirement confirmation in a rollback-only fixture.
            assertEquals(1, db.update("""
                    update entitlement.share_confirmation set source_kind='CLIENT_SESSION',
                        source_instance=(select share_instance from render.client_export_session where id='same')
                    where grant_id=?
                    """, first));
            member("b");
            try {
                assertFalse(access.hasSharedAccess("t", "b", "export", "same", "read"));
            } finally {
                clear();
            }
            db.update("delete from render.client_export_session where id='same'");
            db.update("update render.render_job set id='same' where id='other-job'");
            member("b");
            try {
                assertFalse(access.hasSharedAccess("t", "b", "export", "same", "read"));
            } finally {
                clear();
            }
        });
    }

    private void assertExportVisible(boolean visible) throws Exception {
        assertEquals(visible ? 1 : 0, perform("b", get(MY), 200).required("sharedExports").size());
        member("b");
        assertEquals(visible, access.hasSharedAccess("t", "b", "export", "same", "read"));
        clear();
    }

    private void concurrentWithdraw(String id) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Integer> revoke = () -> {
                var request = member("a");
                try {
                    start.await(5, TimeUnit.SECONDS);
                    return http.perform(delete(MY + "/grants/" + id).with(r -> {
                        request.getAttributeNames().asIterator().forEachRemaining(k -> r.setAttribute(k, request.getAttribute(k)));
                        return r;
                    })).andReturn().getResponse().getStatus();
                } finally {
                    clear();
                }
            };
            var first = pool.submit(revoke);
            var second = pool.submit(revoke);
            var codes = Stream.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)).sorted().toList();
            assertEquals(List.of(200, 404), codes);
            assertEquals(1, count(TABLE + " where grant_id=? and status='REVOKED'", id));
            System.out.println("F2A parallelOwn=" + codes + " revokedRows=1");
        }
    }

    private void boundReceipts(DataSourceTransactionManager transactions, SharedResourceService service) {
        String key = System.currentTimeMillis() + "-" + java.util.UUID.randomUUID();
        String exit = System.currentTimeMillis() + "-" + java.util.UUID.randomUUID();
        var body = new GrantSharedResourceRequest(null, null, "p", null, null, "b", null);
        int initial = count(TABLE);
        member("a");
        try {
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var receipt = service.createOnce(key, body, null);
                assertEquals(receipt, service.createOnce(key, body, null));
                assertEquals(receipt, service.outcome(key).orElseThrow());
                assertEquals(initial + 1, count(TABLE));
                db.update("update identity.user_role_assignment set scope_unresolved=true where id='a'");
                db.update("update identity.user_role_assignment set scope_unresolved=false where id='a'");
                clear();
                member("b");
                assertTrue(service.outcome(key).isEmpty());
                assertFalse(access.hasSharedAccess("t", "b", "project", "p", "read"));
                clear();
                member("a");
                service.reviewOwnGrant(receipt.grantId());
                var revoked = service.withdrawOnce(exit, receipt.grantId());
                assertEquals(revoked, service.withdrawOnce(exit, receipt.grantId()));
                assertEquals(receipt, service.createOnce(key, body, null));
                assertEquals(initial + 1, count(TABLE));
                assertEquals(2, count("entitlement.share_operation_result"));
                tx.setRollbackOnly();
            });
        } finally {
            clear();
        }
        assertEquals(initial, count(TABLE));
        assertEquals(0, count("entitlement.share_operation_result"));
    }

    private void rollbackControl(DataSourceTransactionManager transactions) {
        int initial = count(TABLE);
        var actor = member("a");
        try {
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
                var receipt = ordinary.grantAccess(new GrantSharedResourceRequest(
                        null, "project", "p", null, null, "b", "READ"), actor);
                assertEquals(200, receipt.getStatusCode().value());
                assertEquals(initial + 1, count(TABLE));
                tx.setRollbackOnly();
            });
        } finally {
            clear();
        }
        assertEquals(initial, count(TABLE));
        System.out.println("F2A rollback=1 committedNewRows=0");
    }

    private void grantDuringWithdrawal() throws Exception {
        String previous = grant("project", "p");
        var ready = new CyclicBarrier(2);
        var committed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var creating = pool.submit(() -> {
                ready.await(10, TimeUnit.SECONDS);
                String next = grant("project", "p");
                committed.countDown();
                assertTrue(release.await(30, TimeUnit.SECONDS));
                return next;
            });
            var withdrawing = pool.submit(() -> {
                ready.await(10, TimeUnit.SECONDS);
                return perform("a", delete(MY + "/grants/" + previous), 200);
            });
            try {
                assertTrue(committed.await(30, TimeUnit.SECONDS));
                assertEquals(previous, withdrawing.get(30, TimeUnit.SECONDS).required("grantId").asText());
                // Hold delivery to the caller after commit. A separate reader must
                // already see the committed set, without replaying the request.
                assertEquals(1, perform("b", get(MY), 200).required("totalShared").asInt());
                assertEquals(1, count(TABLE + " where grant_id=? and status='REVOKED'", previous));
            } finally {
                release.countDown();
            }
            String next = creating.get(30, TimeUnit.SECONDS);
            assertNotEquals(previous, next);
            db.update("update identity.workspace_member set status='INACTIVE' where user_id='a'");
            try {
                member("a");
                assertThrows(AuthorizationDeniedException.class, () -> ordinary.revokeMyGrant(next, null));
                assertEquals(1, count(TABLE + " where grant_id=? and status='ACTIVE'", next));
            } finally {
                clear();
                db.update("update identity.workspace_member set status='ACTIVE' where user_id='a'");
            }
            perform("a", delete(MY + "/grants/" + next), 200);
            System.out.println("F2A grantAlongsideRevoke=1 delayedCallerVisible=1 changedGrantorDenied=1 restored=1");
        }
    }

    @Test
    void typedDiscoveryIndependentProjectReadAndWithdrawal() throws Exception {
        source.setUrl(jdbcUrl() + (jdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + isolatedSchemaName());
        source.setUsername(username());
        source.setPassword(password());
        source.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(source).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        db = new JdbcTemplate(source);
        seed();
        var rejected = assertThrows(org.springframework.dao.DataAccessException.class,
                () -> db.update("update identity.project set workspace_id=null where id='p'"));
        assertTrue(rejected.getMostSpecificCause().getMessage().contains("Established Project scope is immutable"));
        assertEquals("w", db.queryForObject(
                "select workspace_id from identity.project where id='p' and tenant_id='t'", String.class));
        int initialOutbox = count("infrastructure.outbox_events");
        // Real read scope and no grant option, as in the installed application.
        try (var installed = wire()) {
            readRole("b");
            assertEquals("p", perform("b", get(PROJECT), 200).required("id").asText());
            var actor = member("b");
            try {
                var denied = assertThrows(PlatformException.class, () -> ordinary.grantAccess(
                        new GrantSharedResourceRequest(null, "export", "e", null, null, "witness", null),
                        actor));
                assertEquals(com.example.platform.shared.web.CommonErrorCode.INSUFFICIENT_PERMISSION,
                        denied.getErrorCode());
                assertEquals(0, count(TABLE));
            } finally {
                clear();
            }
            db.update("delete from identity.user_role_assignment where id='b'");
        }
        try (var spring = wire()) {
            rollbackControl(spring.getBean(DataSourceTransactionManager.class));
            boundReceipts(spring.getBean(DataSourceTransactionManager.class), spring.getBean(SharedResourceService.class));
            observe("zero", 0, 0, false);
            int before = count("policy.audit_records");
            String project = grant("project", "p");
            assertEquals(before, count("policy.audit_records"));
            observe("project", 1, 0, false);
            String export = grant("export", "e");
            observe("twoTypes", 1, 1, false);
            readRole("b");
            observe("independent", 1, 1, true);
            db.update("update identity.workspace_member set status='INACTIVE' where user_id='b'");
            observe("membershipLoss", 1, 1, false);
            db.update("update identity.workspace_member set status='ACTIVE' where user_id='b'");
            observe("restored", 1, 1, true);
            perform("a", delete(MY + "/grants/" + project), 200);
            perform("a", delete(MY + "/grants/" + project), 404);
            observe("ordinary", 0, 1, true);
            var list = perform("admin", get(ADMIN), 200);
            assertEquals(1, list.size());
            assertEquals(export, list.get(0).required("grantId").asText());
            assertEquals(2, perform("admin", get(ADMIN).param("tenantId", "t").param("includeRevoked", "true"), 200).size());
            db.update("update identity.\"user\" set role='MEMBER' where id='admin'");
            var previouslyAdmin = member("admin");
            assertThrows(PlatformException.class, () -> management.revokeGrant(export, previouslyAdmin));
            clear();
            assertEquals(1, count(TABLE + " where grant_id=? and status='ACTIVE'", export));
            db.update("update identity.\"user\" set role='ADMIN' where id='admin'");
            perform("admin", delete(ADMIN + "/" + export), 200);
            perform("admin", delete(ADMIN + "/" + export), 404);
            assertEquals(0, perform("admin", get(ADMIN), 200).size());
            for (String outcome : List.of("DENIED", "SUCCESS", "NOT_FOUND")) {
                assertEquals(1, count("policy.audit_records where action='ADMIN_REVOKE_SHARED_GRANT' "
                        + "and actor_id='admin' and resource_id=? and payload like ?", export, "%" + outcome + "%"));
            }
            System.out.println("F2A admin actor=admin list=3 revoke=DENIED,SUCCESS,NOT_FOUND");
            observe("managed", 0, 0, true);
            String old = grant("project", "p");
            String other = grant("project", "p");
            assertNotEquals(old, other);
            observe("repeatGrant", 2, 0, true);
            db.update("update " + TABLE + " set expires_at=now()-interval '1 second' where grant_id=?", old);
            assertEquals(1, count(TABLE + " where grant_id=? and status='ACTIVE' and expires_at<now()", old));
            observe("expiredOne", 1, 0, true);
            concurrentWithdraw(other);
            observe("expiredOnly", 0, 0, true);
            grantDuringWithdrawal();
            assertEquals(initialOutbox, count("infrastructure.outbox_events"));
        } finally {
            clear();
        }
        try (var cold = wire()) {
            observe("coldContext", 0, 0, true);
            assertEquals(5, count(TABLE + " where status='REVOKED'"));
            assertEquals(6, count(TABLE));
            // A separate synthetic tenant has a historical record of its own.
            db.update("""
                    insert into entitlement.shared_resource_grant
                        (grant_id,tenant_id,resource_type,resource_id,shared_with_user_id)
                    values ('other-record','other','project','other-project','other-recipient')
                    """);
            var current = perform("admin", get(ADMIN), 200);
            // The administrative status filter is distinct from expiry on the recipient side.
            assertEquals(1, current.size());
            assertEquals("p", current.get(0).required("id").asText());
            assertEquals(6, perform("admin", get(ADMIN).param("includeRevoked", "true"), 200).size());
            // HISTORY retains past rows after losing CURRENT, never the live one.
            db.update("delete from identity.role_permission where id in ('SHARE_CURRENT','SHARE_CUSTODY_CURRENT')");
            var past = perform("admin", get(ADMIN).param("includeRevoked", "true"), 200);
            assertEquals(5, past.size());
            past.forEach(row -> assertEquals("REVOKED", row.required("grantStatus").asText()));
            for (String key : List.of("SHARE_CURRENT", "SHARE_CUSTODY_CURRENT")) {
                db.update("insert into identity.role_permission(id,role_id,permission_id,created_at) values (?,'manage',?,now())",
                        key, key);
            }
            exportIdentity();
            db.update("update identity.\"user\" set status='INACTIVE' where id='admin'");
            var inactive = member("admin");
            assertThrows(PlatformException.class, () -> management.listGrants(null, false, inactive));
            assertEquals(1, count(TABLE + " where tenant_id='other' and status='ACTIVE'"));
            System.out.println("F2A managedCurrent=1 managedHistory=6 otherUnchanged=1 inactiveDenied=1");
        } finally {
            clear();
        }
    }
}
