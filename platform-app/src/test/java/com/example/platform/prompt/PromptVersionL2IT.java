package com.example.platform.prompt;

import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.domain.PromptTemplateVersion;
import com.example.platform.prompt.infrastructure.PromptJdbcRepository;
import com.example.platform.shared.test.PostgresTestContainerSupport;
import com.example.platform.shared.web.PlatformException;
import java.util.List;
import java.util.Optional;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import static org.junit.jupiter.api.Assertions.*;

class PromptVersionL2IT extends PostgresTestContainerSupport {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Transactions {}

    @Test
    void stalePointerRollsBackTheInsertAndDuplicateIdsNeverChangeHistory() {
        var source = new DriverManagerDataSource(jdbcUrl(), username(), password());
        source.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(source).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        var db = new JdbcTemplate(source);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(Transactions.class);
            context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
            context.registerBean(PromptJdbcRepository.class, () -> new PromptJdbcRepository(db));
            context.refresh();
            var repo = context.getBean(PromptJdbcRepository.class);
            var writer = new PromptTemplateService(Optional.of(repo), null);
            var template = writer.createTemplate("Local version", null, "test", List.of(), "owner", null);
            var stale = new PromptTemplateService(Optional.of(repo), null);
            stale.hydrateTemplate(template);
            String id = template.templateId();
            var first = writer.createVersion(id, "original", null, "", "editor");
            assertThrows(PlatformException.class, () -> stale.createVersion(id, "collision", null, "", "other"));
            assertEquals("editor", repo.loadVersionsForTemplate(id).getFirst().createdBy());
            assertEquals(first.promptVersion(), stale.getTemplate(id).currentPromptVersion());
            assertEquals(first.versionId(), stale.getCurrentVersion(id).versionId());
            assertTrue(stale.listVersions(id).isEmpty(), "A rejected edit must not publish to the local cache");
            db.update("update prompt.prompt_template set current_prompt_version = null where template_id = ?", id);
            assertThrows(PlatformException.class, () -> writer.createVersion(id, "stale", null, "", "other"));
            assertEquals(1, repo.loadVersionsForTemplate(id).size());
            assertEquals(List.of(first), writer.listVersions(id));
            db.update("update prompt.prompt_template set current_prompt_version = ? where template_id = ?",
                    first.promptVersion(), id);
            var next = writer.createVersion(id, "retry", null, "", "other");
            assertEquals(first.promptVersion(), next.previousVersion());
            assertEquals(2, repo.loadVersionsForTemplate(id).size());

            // Exercise the repository CAS itself: both ID and label are free, only the parent is stale.
            var before = repo.loadVersionsForTemplate(id);
            var staleEdit = new PromptTemplateVersion(
                    "pv-501", id, "1.0.2", next.templateBody(), null, null, "other", next.createdAt(),
                    next.checksum(), first.promptVersion(), false);
            var proposed = template.withCurrentVersion("1.0.2");
            var conflict = assertThrows(PlatformException.class, () ->
                    repo.appendVersion(proposed, staleEdit, false, () -> fail("stale success audit")));
            assertEquals(409, conflict.getErrorCode().status());
            assertEquals(before, repo.loadVersionsForTemplate(id));
            assertEquals(next.promptVersion(), repo.findTemplateById(id).orElseThrow().currentPromptVersion());

            var duplicate = new PromptTemplateVersion(
                    "pv-502", id, first.promptVersion(), next.templateBody(), null, null, "other", next.createdAt(),
                    next.checksum(), next.promptVersion(), false);
            assertEquals(409, assertThrows(PlatformException.class, () ->
                    repo.appendVersion(proposed, duplicate, false, () -> fail("duplicate success audit")))
                    .getErrorCode().status());
            assertEquals(before, repo.loadVersionsForTemplate(id));
            var retry = writer.createVersion(id, "third", null, "", "editor");
            assertEquals("1.0.2", retry.promptVersion());
            assertEquals(next.promptVersion(), retry.previousVersion());
            assertEquals("third", writer.getCurrentVersion(id).templateBody());
        }
    }

    @Test
    void concurrentCatalogWritersAndTagFormatsSurviveColdReads() throws Exception {
        var source = new DriverManagerDataSource(jdbcUrl(), username(), password());
        source.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(source).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        var db = new JdbcTemplate(source);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(Transactions.class);
            context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
            context.registerBean(PromptJdbcRepository.class, () -> new PromptJdbcRepository(db));
            context.refresh();
            var repo = context.getBean(PromptJdbcRepository.class);
            var values = List.of("花展,开幕", "", "  ", "a", "a", "\"", "\\", "🌻", "end,");
            var fresh = new PromptTemplateService(Optional.of(repo), null);
            var template = fresh.createTemplate("片头1", null, null, values, "editor", null);
            String id = template.templateId();
            assertEquals(values, repo.findTemplateById(id).orElseThrow().tags());
            fresh.updateTemplate(id, "片头1", "edit", null, List.of("花展", "开幕"));
            assertEquals(List.of("花展", "开幕"), repo.findTemplateById(id).orElseThrow().tags());
            String sameBytes = db.queryForObject("select tags from prompt.prompt_template where template_id=?",
                    String.class, id);
            db.update("insert into prompt.prompt_template(template_id,name,tags) values(?,?,?)",
                    "pt-887", "Legacy entry", sameBytes);
            var legacy = repo.findTemplateById("pt-887").orElseThrow();
            assertEquals(List.of("[\"花展\"", "\"开幕\"]"), legacy.tags());
            fresh.hydrateTemplate(legacy);
            fresh.updateTemplate("pt-887", "Legacy entry", "change", null, null);
            assertEquals(sameBytes, db.queryForObject(
                    "select tags from prompt.prompt_template where template_id='pt-887'", String.class));
            assertThrows(IllegalArgumentException.class, () ->
                    fresh.updateTemplate("pt-887", "Legacy entry", null, null, List.of("a,b")));
            assertEquals(legacy.tags(), fresh.findTemplateByCode("legacy-entry").orElseThrow().tags());

            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(DataSourceTransactionManager.class));
            var proposed = new com.example.platform.prompt.domain.PromptTemplate(
                    "pt-888", "Rollback witness", null, null, List.of("test"), "editor", template.status(),
                    "1", null, template.createdAt(), template.updatedAt());
            assertThrows(IllegalStateException.class, () -> tx.executeWithoutResult(status -> {
                repo.insertTemplate(proposed);
                throw new IllegalStateException("controlled abort");
            }));
            assertTrue(repo.findTemplateById("pt-888").isEmpty());
            repo.insertTemplate(proposed);
            assertEquals("Rollback witness", repo.findTemplateById("pt-888").orElseThrow().name());

            for (var names : List.of(List.of("花展开场", "花展开场"), List.of("片尾1", "片中1"))) {
                var barrier = new java.util.concurrent.CyclicBarrier(2);
                try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                    var futures = names.stream().map(name -> pool.submit(() -> {
                        var service = new PromptTemplateService(Optional.of(repo), null);
                        barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                        try {
                            var result = service.createTemplate(name, null, null, values, "user", null);
                            assertEquals(name, repo.findTemplateById(result.templateId()).orElseThrow().name());
                            return 1;
                        } catch (PlatformException conflict) {
                            assertEquals("PROMPT-409-001", conflict.getErrorCode().code());
                            return 0;
                        }
                    })).toList();
                    int expected = (int) names.stream().distinct().count();
                    assertEquals(expected, futures.getFirst().get() + futures.getLast().get());
                    assertEquals(expected, repo.loadAllTemplates().stream().filter(t -> names.contains(t.name())).count());
                }
            }
        }
    }
}
