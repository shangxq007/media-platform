package com.example.platform.render.infrastructure;

import com.example.platform.render.domain.RenderJobKey;
import com.example.platform.render.domain.RenderJobKey.*;
import com.example.platform.render.domain.RenderJobStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.platform.render.testsupport.RenderTestSchemaFixture;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.render.api.request.RenderInitiator;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.time.OffsetDateTime;
import java.util.Set;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RenderJobInitiatorRepositoryTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private RenderJobRepository repository;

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
        RenderTestSchemaFixture.insertCanonicalProject(dsl, "tenant-1", "project-1");
        repository = new RenderJobRepository(dsl);
    }

    @Test
    void acceptedJobRoundTripsExactPrincipal() {
        RenderInitiator p1 = RenderInitiator.from(
                CanonicalActor.user("principal-p1", "tenant-1", Set.of("ADMIN"), "jwt"));

        repository.create(new RenderJobKey(new Tenant("tenant-1"), new Project("project-1"), new Job("rj-accepted")), "snapshot-1",
                "default", RenderJobStatus.QUEUED, p1, OffsetDateTime.now());
        assertEquals(p1, RenderJobRepository.initiatorFrom(repository.requireJobRecord("rj-accepted")));
    }



    @Test
    void explicitSystemIsPersistedWithoutFabricatingHumanPrincipal() {
        RenderInitiator system = RenderInitiator.from(
                CanonicalActor.system("workflow-render-service", "tenant-1"));

        repository.create(new RenderJobKey(new Tenant("tenant-1"), new Project("project-1"), new Job("rj-system")), "snapshot-1",
                "default", RenderJobStatus.QUEUED, system, OffsetDateTime.now());

        assertEquals(system, RenderJobRepository.initiatorFrom(repository.requireJobRecord("rj-system")));
    }
}
