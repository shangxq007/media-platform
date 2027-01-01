package com.example.platform.render.infrastructure;

import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import com.example.platform.render.domain.RenderJobStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.render.app.dto.RenderJobResponse;
import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RenderJobRepositoryTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private RenderJobRepository repository;

    private static RenderInitiator user(String tenantId) {
        return RenderInitiator.from(CanonicalActor.user("test-principal-p1", tenantId, java.util.Set.of(), "test"));
    }

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        RenderTestSchemaFixture.truncate(dsl);
        for (int n : java.util.List.of(1, 2, 3, 4, 7, 12)) {
            RenderTestSchemaFixture.insertCanonicalProject(dsl, "tenant-" + n, "proj-" + n);
        }
        RenderTestSchemaFixture.insertCanonicalProject(dsl, "tenant-7", "proj-8");
        RenderTestSchemaFixture.insertCanonicalProject(dsl, "cas-tenant", "cas-project");
        repository = new RenderJobRepository(dsl);
    }

    @Test
    void createAndFindById() {
        repository.create(new RenderJobKey(new Tenant("tenant-1"), new Project("proj-1"), new Job("rj-1")), "snap-1", "social_1080p", RenderJobStatus.QUEUED, user("tenant-1"), OffsetDateTime.now());

        Optional<RenderJobResponse> found = repository.findById("rj-1");
        assertTrue(found.isPresent());
        assertEquals("rj-1", found.get().id());
        assertEquals("proj-1", found.get().projectId());
        assertEquals("snap-1", found.get().timelineSnapshotId());
        assertEquals("social_1080p", found.get().profile());
        assertEquals("QUEUED", found.get().status());
    }

    @Test
    void findByIdReturnsEmptyForMissing() {
        Optional<RenderJobResponse> found = repository.findById("nonexistent");
        assertFalse(found.isPresent());
    }

    @Test
    void findByIdAndProjectAndTenant() {
        repository.create(new RenderJobKey(new Tenant("tenant-2"), new Project("proj-2"), new Job("rj-2")), "snap-2", "standard", RenderJobStatus.QUEUED, user("tenant-2"), OffsetDateTime.now());

        Optional<RenderJobResponse> found = repository.findByIdAndProjectAndTenant("rj-2", "proj-2", "tenant-2");
        assertTrue(found.isPresent());
        assertEquals("rj-2", found.get().id());
    }

    @Test
    void findByIdAndProjectAndTenantRejectsWrongTenant() {
        repository.create(new RenderJobKey(new Tenant("tenant-3"), new Project("proj-3"), new Job("rj-3")), "snap-3", "standard", RenderJobStatus.QUEUED, user("tenant-3"), OffsetDateTime.now());

        Optional<RenderJobResponse> found = repository.findByIdAndProjectAndTenant("rj-3", "proj-3", "wrong-tenant");
        assertFalse(found.isPresent());
    }

    @Test
    void findByIdAndProjectAndTenantRejectsWrongProject() {
        repository.create(new RenderJobKey(new Tenant("tenant-4"), new Project("proj-4"), new Job("rj-4")), "snap-4", "standard", RenderJobStatus.QUEUED, user("tenant-4"), OffsetDateTime.now());

        Optional<RenderJobResponse> found = repository.findByIdAndProjectAndTenant("rj-4", "wrong-proj", "tenant-4");
        assertFalse(found.isPresent());
    }

    @Test
    void listByProjectAndTenant() {
        repository.create(new RenderJobKey(new Tenant("tenant-7"), new Project("proj-7"), new Job("rj-7a")), "snap-7a", "standard", RenderJobStatus.QUEUED, user("tenant-7"), OffsetDateTime.now());
        repository.create(new RenderJobKey(new Tenant("tenant-7"), new Project("proj-7"), new Job("rj-7b")), "snap-7b", "social_1080p", RenderJobStatus.EXECUTING, user("tenant-7"), OffsetDateTime.now());
        repository.create(new RenderJobKey(new Tenant("tenant-7"), new Project("proj-8"), new Job("rj-8")), "snap-8", "standard", RenderJobStatus.QUEUED, user("tenant-7"), OffsetDateTime.now());

        List<RenderJobResponse> proj7Jobs = repository.listByProjectAndTenant("proj-7", "tenant-7");
        assertEquals(2, proj7Jobs.size());
        assertTrue(proj7Jobs.stream().allMatch(j -> j.projectId().equals("proj-7")));
    }

    @Test
    void findTenantIdById() {
        repository.create(new RenderJobKey(new Tenant("tenant-12"), new Project("proj-12"), new Job("rj-12")), "snap-12", "standard", RenderJobStatus.QUEUED, user("tenant-12"), OffsetDateTime.now());

        Optional<String> tenantId = repository.findTenantIdById("rj-12");
        assertTrue(tenantId.isPresent());
        assertEquals("tenant-12", tenantId.get());
    }

    @Test
    void findTenantIdByIdReturnsEmptyForMissing() {
        Optional<String> tenantId = repository.findTenantIdById("nonexistent");
        assertFalse(tenantId.isPresent());
    }

    @Test void compareAndSetRequiresExactOwnerAndExpectedStatus() {
        repository.create(new RenderJobKey(new Tenant("cas-tenant"), new Project("cas-project"), new Job("cas-job")),"snapshot","default",RenderJobStatus.QUEUED,user("cas-tenant"),OffsetDateTime.now());
        assertEquals(0,repository.compareAndSetStatus(new RenderJobKey(new Tenant("foreign"), new Project("cas-project"), new Job("cas-job")),RenderJobStatus.QUEUED,RenderJobStatus.CANCELLED));
        assertEquals(0,repository.compareAndSetStatus(new RenderJobKey(new Tenant("cas-tenant"), new Project("foreign"), new Job("cas-job")),RenderJobStatus.QUEUED,RenderJobStatus.CANCELLED));
        assertEquals(0,repository.compareAndSetStatus(new RenderJobKey(new Tenant("cas-tenant"), new Project("cas-project"), new Job("cas-job")),RenderJobStatus.EXECUTING,RenderJobStatus.CANCELLED));
        assertEquals(1,repository.compareAndSetStatus(new RenderJobKey(new Tenant("cas-tenant"), new Project("cas-project"), new Job("cas-job")),RenderJobStatus.QUEUED,RenderJobStatus.CANCELLED));
        assertEquals(0,repository.compareAndSetStatus(new RenderJobKey(new Tenant("cas-tenant"), new Project("cas-project"), new Job("cas-job")),RenderJobStatus.QUEUED,RenderJobStatus.EXECUTING));
        assertEquals("CANCELLED",repository.findById("cas-job").orElseThrow().status());
    }
}
