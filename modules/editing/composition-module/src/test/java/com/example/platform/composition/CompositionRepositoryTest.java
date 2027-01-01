package com.example.platform.composition;

import com.example.platform.composition.app.*;
import com.example.platform.composition.app.CompositionRepository.Kind;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import javax.sql.DataSource;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CompositionRepositoryTest extends PostgresTestContainerSupport {
    static DataSource source;
    static JdbcTemplate db;
    static DataSourceTransactionManager manager;
    static CompositionAccess access;
    CompositionRepository repository;
    @BeforeAll static void setup() throws Exception {
        source=createDataSource(); db=new JdbcTemplate(source); manager=new DataSourceTransactionManager(source);
        // The controlled PG18 bootstrap has already migrated this database.
        assertEquals(-1975529748, db.queryForObject(
                "SELECT checksum FROM public.flyway_schema_history WHERE version='1' AND success", Integer.class));
        assertEquals("V2__domain_schemas.sql", db.queryForObject(
                "SELECT script FROM public.flyway_schema_history WHERE version='2' AND success", String.class));
        assertEquals(4, db.queryForObject("""
                SELECT count(*) FROM information_schema.tables WHERE table_schema='composition'
                  AND table_name IN ('composition_template_workflow_draft','composition_application_draft',
                                     'composition_validation_snapshot','composition_version')
                """, Integer.class));
        access=mock(CompositionAccess.class);
        when(access.require("t","w")).thenReturn(new CompositionAccess.Scope("t","w","u"));
        when(access.require("t","forged")).thenThrow(new CompositionService.ScopeViolationException());
    }
    @BeforeEach void repository(){repository=new CompositionRepository(db,manager,access);}
    @AfterAll static void close(){closeDataSource(source);}
    @Test void reconstructionRetainsDraftAndSnapshot() {
        String id=UUID.randomUUID().toString();
        repository.save(Kind.WORKFLOW,"t","w",id,"1.0",0,Map.of("name","saved"));
        var result = new com.example.platform.composition.domain.CompositionModels.ValidationResult(
                true, List.of(), UUID.randomUUID().toString());
        repository.snapshot("t", "w", id, result);
        repository.snapshot("t", "w", id, result);
        var reconstructed=new CompositionRepository(db,manager,access);
        assertEquals(1, db.queryForObject("""
                select count(*) from composition.composition_validation_snapshot
                where tenant_id=? and workspace_id=? and subject_id=? and snapshot_id=?
                  and result->>'snapshotId'=snapshot_id and result->'ready'='true'::jsonb
                  and result->'issues'='[]'::jsonb
                """, Integer.class, "t", "w", id, result.snapshotId()));
        assertEquals("saved",reconstructed.draft(Kind.WORKFLOW,"t","w",id,Map.class).orElseThrow().get("name"));
        assertTrue(reconstructed.draft(Kind.WORKFLOW,"other","w",id,Map.class).isEmpty());
        assertThrows(CompositionService.ScopeViolationException.class,()->reconstructed.draft(Kind.WORKFLOW,"t","forged",id,Map.class));
    }
    @Test void staleFutureAndDuplicateRevisionsFail() {
        String id=UUID.randomUUID().toString(); repository.save(Kind.WORKFLOW,"t","w",id,"1.0",0,Map.of());
        assertThrows(CompositionService.OptimisticConcurrencyException.class,()->repository.save(Kind.WORKFLOW,"t","w",id,"1.0",0,Map.of()));
        assertThrows(CompositionService.OptimisticConcurrencyException.class,()->repository.save(Kind.WORKFLOW,"t","w",id,"1.0",10,Map.of()));
        repository.save(Kind.WORKFLOW,"t","w",id,"1.0",1,Map.of("updated",true));
        assertThrows(CompositionService.OptimisticConcurrencyException.class,()->repository.save(Kind.WORKFLOW,"t","w",id,"1.0",1,Map.of()));
    }
    @Test void publicationIsImmutableAndCannotBecomeDraft() {
        String id=UUID.randomUUID().toString(); repository.save(Kind.WORKFLOW,"t","w",id,"1.0",0,Map.of());
        repository.publish(Kind.WORKFLOW,"t","w",id,"1.0",1,Map.of("published",true));
        assertEquals(true,repository.version(Kind.WORKFLOW,"t","w",id,"1.0",Map.class).orElseThrow().get("published"));
        assertThrows(CompositionService.OptimisticConcurrencyException.class,()->repository.save(Kind.WORKFLOW,"t","w",id,"1.0",2,Map.of()));
        var refusal = assertThrows(org.springframework.dao.DataAccessException.class,
                () -> db.update("UPDATE composition.composition_version SET definition='{}'::jsonb WHERE composition_id=?", id));
        assertEquals("P0001", assertInstanceOf(java.sql.SQLException.class, refusal.getMostSpecificCause()).getSQLState());
        assertEquals(true, repository.version(Kind.WORKFLOW,"t","w",id,"1.0",Map.class).orElseThrow().get("published"));
    }
    @Test void versionReuseChecksTheSameOwnerAndNeverRewritesAPublishedVersion() {
        for (Kind kind : Kind.values()) {
            String id = UUID.randomUUID().toString();
            repository.save(kind, "t", "w", id, "1.0", 0, Map.of());
            repository.publish(kind, "t", "w", id, "1.0", 1, Map.of("edition", 1));
            assertThrows(CompositionService.ScopeViolationException.class,
                    () -> repository.newVersion(kind, "t", "forged", id, "2.0", 2, Map.of()));
            assertThrows(CompositionService.OptimisticConcurrencyException.class,
                    () -> repository.newVersion(kind, "t", "w", id, "2.0", 1, Map.of()));
            repository.newVersion(kind, "t", "w", id, "2.0", 2, Map.of("draft", 2));
            assertEquals(2, repository.draft(kind, "t", "w", id, Map.class).orElseThrow().get("draft"));
            repository.publish(kind, "t", "w", id, "2.0", 3, Map.of("edition", 2));
            assertThrows(CompositionService.OptimisticConcurrencyException.class,
                    () -> repository.newVersion(kind, "t", "w", id, "1.0", 4, Map.of()));
            assertEquals(1, repository.version(kind, "t", "w", id, "1.0", Map.class).orElseThrow().get("edition"));
            assertEquals(2, repository.version(kind, "t", "w", id, "2.0", Map.class).orElseThrow().get("edition"));
            assertEquals(2, repository.draft(kind, "t", "w", id, Map.class).orElseThrow().get("edition"));
        }
    }

    @Test void outerRollbackLeavesNoDraft() {
        String id=UUID.randomUUID().toString();
        new TransactionTemplate(manager).executeWithoutResult(tx->{repository.save(Kind.APPLICATION,"t","w",id,"1.0",0,Map.of());tx.setRollbackOnly();});
        assertTrue(repository.draft(Kind.APPLICATION,"t","w",id,Map.class).isEmpty());
    }
    @Test void concurrentPublishHasExactlyOneWinner() throws Exception {
        String id=UUID.randomUUID().toString(); repository.save(Kind.WORKFLOW,"t","w",id,"1.0",0,Map.of());
        try(var executor=Executors.newFixedThreadPool(2)) {
            var barrier=new CyclicBarrier(2);
            Callable<Boolean> publish=()->{barrier.await(10,TimeUnit.SECONDS);try{repository.publish(Kind.WORKFLOW,"t","w",id,"1.0",1,Map.of());return true;}catch(CompositionService.OptimisticConcurrencyException e){return false;}};
            var a=executor.submit(publish);var b=executor.submit(publish);
            assertNotEquals(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS));
            assertEquals(1, db.queryForObject("""
                    select count(*) from composition.composition_version v
                    join composition.composition_template_workflow_draft d
                      using (tenant_id, workspace_id, version)
                    where v.composition_id=? and v.composition_id=d.workflow_id and d.revision=2
                      and d.lifecycle='PUBLISHED' and v.definition=d.definition
                    """, Integer.class, id));
        }
    }
}
