package com.example.platform.prompt.infrastructure;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.prompt.testsupport.PromptTestSchemaFixture;
import com.example.platform.prompt.domain.PromptTemplate;
import com.example.platform.prompt.domain.PromptTemplateStatus;
import com.example.platform.prompt.domain.PromptTemplateVersion;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.OffsetDateTime;
import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.*;
import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.domain.PromptExecutionRun;
import com.example.platform.prompt.domain.PromptExecutionStatus;
import com.example.platform.prompt.domain.PromptRiskLevel;
import com.example.platform.shared.web.PlatformException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PromptJdbcRepositoryTest extends PostgresTestContainerSupport {

    private static javax.sql.DataSource dataSource;
    private static DSLContext dsl;
    private PromptJdbcRepository repository;

    @BeforeAll
    static void setUpDatabase() {
        dataSource = createDataSource();
        dsl = DSL.using(dataSource, org.jooq.SQLDialect.POSTGRES);
        PromptTestSchemaFixture.createSchema(dsl);
    }

    @AfterAll
    static void tearDownDatabase() {
        closeDataSource(dataSource);
    }

    @BeforeEach
    void setUp() {
        PromptTestSchemaFixture.truncate(dsl);
        repository = new PromptJdbcRepository(new JdbcTemplate(dataSource));
    }

    @Test
    void shouldPersistAndLoadTemplateAndVersion() {
        OffsetDateTime now = OffsetDateTime.now();
        PromptTemplate template = new PromptTemplate(
                "pt-1", "Demo", "desc", "general", List.of("a"),
                "owner", PromptTemplateStatus.DRAFT, "1.0.0", null, now, now);
        repository.insertTemplate(template);

        PromptTemplateVersion version = new PromptTemplateVersion(
                "pv-1", "pt-1", "1.0.0", "Hello {{name}}", "{}",
                "init", "owner", now, "abc", null, false);
        repository.saveVersion(version);

        assertEquals(1, repository.loadAllTemplates().size());
        assertEquals(1, repository.loadVersionsForTemplate("pt-1").size());
        assertTrue(repository.existsByDerivedCode("demo"));
    }

    @Test
    void twoInstancesRaceForOneScopedOutcomeAndReopenTheCommittedRow() throws Exception {
        var owner = CanonicalActor.user("owner", "tenant", Set.of("MEMBER"), "test");
        var admin = CanonicalActor.user("reviewer", "tenant", Set.of("ADMIN"), "test");
        var elsewhere = CanonicalActor.user("owner", "other", Set.of("ADMIN"), "test");
        var one = new PromptTemplateService(Optional.of(repository), null);
        var two = new PromptTemplateService(Optional.of(new PromptJdbcRepository(new JdbcTemplate(dataSource))), null);
        var createdAt = OffsetDateTime.now();
        repository.insertTemplate(new PromptTemplate("pt-1", "Legacy", "desc", "general", List.of(),
                owner.actorId(), PromptTemplateStatus.ACTIVE, "1.0.0", null, createdAt, createdAt));
        repository.saveVersion(new PromptTemplateVersion("pv-1", "pt-1", "1.0.0", "prior", "{}",
                "init", owner.actorId(), createdAt, "abc", null, false));
        var prior = new PromptExecutionRun("pe-17", "pt-1", "1.0.0", owner.tenantId(), owner.actorId(),
                "local", "test", "hash", "preview", "{}", null, PromptExecutionStatus.PENDING, PromptRiskLevel.LOW,
                1, 0, OffsetDateTime.now(), null, null, null, null, null);
        repository.insertExecution(prior);
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () -> repository.insertExecution(prior));
        assertTrue(two.listExecutions(elsewhere, null).isEmpty());
        assertThrows(PlatformException.class, () -> two.completeExecution(elsewhere, "pe-17", "late"));
        var gate = new CyclicBarrier(2);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var success = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return one.completeExecution(owner, "pe-17", "result");
            });
            var failure = executor.submit(() -> {
                gate.await(5, TimeUnit.SECONDS);
                return two.failExecution(owner, "pe-17", "stopped", "detail");
            });
            int wins = 0;
            for (var outcome : List.of(success, failure)) {
                try {
                    var won = outcome.get(10, TimeUnit.SECONDS);
                    wins++;
                    var fresh = new PromptTemplateService(Optional.of(repository), null);
                    var row = fresh.getExecution(owner, "pe-17");
                    assertEquals(won.status(), row.status());
                    assertEquals(won.outputSummary(), row.outputSummary());
                    assertEquals(won.errorCode(), row.errorCode());
                    assertNotNull(row.finishedAt());
                    assertFalse(repository.finishExecution(PromptExecutionStatus.PENDING, won));
                    assertThrows(PlatformException.class, () -> fresh.getExecution(elsewhere, "pe-17"));
                } catch (ExecutionException ex) {
                    assertInstanceOf(PlatformException.class, ex.getCause());
                }
            }
            assertEquals(1, wins);
        }
        repository.insertExecution(new PromptExecutionRun("pe-18", "pt-1", "1.0.0", "tenant", "owner",
                "local", "test", "hash", "preview", "{}", "retain", PromptExecutionStatus.REQUIRE_REVIEW,
                PromptRiskLevel.HIGH, 0, 0, OffsetDateTime.now(), null, null, null, null, null));
        assertThrows(PlatformException.class, () -> one.completeExecution(owner, "pe-18", "late"));
        assertThrows(PlatformException.class, () -> one.markReviewed(elsewhere, "pe-18"));
        two.markReviewed(admin, "pe-18");
        assertEquals("retain", one.getExecution(owner, "pe-18").outputSummary());
        assertEquals(PromptExecutionStatus.SUCCEEDED, one.getExecution(owner, "pe-18").status());
        assertThrows(PlatformException.class, () -> two.markReviewed(admin, "pe-18"));
    }
}
