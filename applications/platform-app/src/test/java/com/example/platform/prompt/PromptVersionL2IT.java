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
            var initialRevision = stale.snapshot(id).revision();
            var first = writer.createVersion(id, "original", null, "", "editor", writer.snapshot(id).revision());
            assertThrows(PlatformException.class, () -> stale.createVersion(id, "collision", null, "", "other", initialRevision));
            assertEquals("editor", repo.loadVersionsForTemplate(id).getFirst().createdBy());
            assertEquals(first.promptVersion(), stale.getTemplate(id).currentPromptVersion());
            assertEquals(first.versionId(), stale.getCurrentVersion(id).versionId());
            assertTrue(stale.listVersions(id).isEmpty(), "A rejected edit must not publish to the local cache");
            var firstRevision = writer.snapshot(id).revision();
            db.update("update prompt.prompt_template set current_prompt_version = null where template_id = ?", id);
            assertThrows(PlatformException.class, () -> writer.createVersion(id, "stale", null, "", "other", firstRevision));
            assertEquals(1, repo.loadVersionsForTemplate(id).size());
            assertEquals(List.of(first), writer.listVersions(id));
            db.update("update prompt.prompt_template set current_prompt_version = ? where template_id = ?",
                    first.promptVersion(), id);
            var next = writer.createVersion(id, "retry", null, "", "other", writer.snapshot(id).revision());
            assertEquals(first.promptVersion(), next.previousVersion());
            assertEquals(2, repo.loadVersionsForTemplate(id).size());

            // Exercise the repository CAS itself: both ID and label are free, only the parent is stale.
            var before = repo.loadVersionsForTemplate(id);
            var staleEdit = new PromptTemplateVersion(
                    "pv-501", id, "1.0.2", next.templateBody(), null, null, "other", next.createdAt(),
                    next.checksum(), first.promptVersion(), false);
            var proposed = template.withCurrentVersion("1.0.2");
            var conflict = assertThrows(PlatformException.class, () ->
                    repo.appendVersion(proposed, staleEdit, false, repo.snapshot(id).revision(), () -> fail("stale success audit")));
            assertEquals(409, conflict.getErrorCode().status());
            assertEquals(before, repo.loadVersionsForTemplate(id));
            assertEquals(next.promptVersion(), repo.findTemplateById(id).orElseThrow().currentPromptVersion());

            var duplicate = new PromptTemplateVersion(
                    "pv-502", id, first.promptVersion(), next.templateBody(), null, null, "other", next.createdAt(),
                    next.checksum(), next.promptVersion(), false);
            assertEquals(409, assertThrows(PlatformException.class, () ->
                    repo.appendVersion(proposed, duplicate, false, repo.snapshot(id).revision(), () -> fail("duplicate success audit")))
                    .getErrorCode().status());
            assertEquals(before, repo.loadVersionsForTemplate(id));
            var retry = writer.createVersion(id, "third", null, "", "editor", writer.snapshot(id).revision());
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
            fresh.updateTemplate(id, "片头1", "edit", null, List.of("花展", "开幕"), "editor", fresh.snapshot(id).revision());
            assertEquals(List.of("花展", "开幕"), repo.findTemplateById(id).orElseThrow().tags());
            String sameBytes = db.queryForObject("select tags from prompt.prompt_template where template_id=?",
                    String.class, id);
            db.update("insert into prompt.prompt_template(template_id,name,tags) values(?,?,?)",
                    "pt-887", "Legacy entry", sameBytes);
            var legacy = repo.findTemplateById("pt-887").orElseThrow();
            assertEquals(List.of("[\"花展\"", "\"开幕\"]"), legacy.tags());
            fresh.hydrateTemplate(legacy);
            fresh.updateTemplate("pt-887", "Legacy entry", "change", null, null, "editor", fresh.snapshot("pt-887").revision());
            assertEquals(sameBytes, db.queryForObject(
                    "select tags from prompt.prompt_template where template_id='pt-887'", String.class));
            assertThrows(IllegalArgumentException.class, () ->
                    fresh.updateTemplate("pt-887", "Legacy entry", null, null, List.of("a,b"), "editor", fresh.snapshot("pt-887").revision()));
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

    private AnnotationConfigApplicationContext writerContext(JdbcTemplate jdbc) {
        var context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(DataSourceTransactionManager.class,
                () -> new DataSourceTransactionManager(jdbc.getDataSource()));
        context.registerBean(PromptJdbcRepository.class, () -> new PromptJdbcRepository(jdbc));
        context.refresh();
        assertTrue(org.springframework.aop.support.AopUtils.isAopProxy(context.getBean(PromptJdbcRepository.class)));
        return context;
    }

    private JdbcTemplate catalogDb() {
        var source = new DriverManagerDataSource(jdbcUrl(), username(), password());
        source.setDriverClassName(driverClassName());
        Flyway.configure().dataSource(source).locations("classpath:db/migration")
                .schemas("public").defaultSchema("public").createSchemas(true).load().migrate();
        return new JdbcTemplate(source);
    }

    private PromptTemplateService reload(AnnotationConfigApplicationContext context) {
        var repo = context.getBean(PromptJdbcRepository.class);
        var catalog = new PromptTemplateService(Optional.of(repo), null);
        repo.loadAllTemplates().forEach(t -> catalog.restoreCatalogEntry(t, repo.loadVersionsForTemplate(t.templateId())));
        return catalog;
    }

    @Test
    void staleStatusAndOmittedTagsUseTheCommittedRow() {
        var db = catalogDb();
        try (var left = writerContext(db); var right = writerContext(new JdbcTemplate(db.getDataSource()))) {
            var a = reload(left);
            for (boolean headed : List.of(false, true)) {
                for (String op : List.of("archive", "deprecate", "activate", "update")) {
                    String key = op + "-" + headed;
                    String id = a.createTemplate("before-" + key, "desc", "demo", List.of("old"), "owner", null).templateId();
                    if (headed) a.createVersion(id, "inert", null, "", "author", a.snapshot(id).revision());
                    var b = reload(right);
                    var stale = b.snapshot(id).revision();
                    var edited = a.updateTemplate(id, "after-" + key, "changed", "revised", List.of("new,value"), "editor", a.snapshot(id).revision());
                    assertEquals(409, assertThrows(PlatformException.class,
                            () -> b.archiveTemplate(id, "b", stale)).getErrorCode().status());
                    var saved = switch (op) {
                        case "archive" -> b.archiveTemplate(id, "editor", b.snapshot(id).revision());
                        case "deprecate" -> b.deprecateTemplate(id, "editor", b.snapshot(id).revision());
                        case "activate" -> b.activateTemplate(id, "editor", b.snapshot(id).revision());
                        default -> b.updateTemplate(id, null, null, null, null, "editor", b.snapshot(id).revision());
                    };
                    assertEquals(edited.name(), saved.name());
                    assertEquals(edited.tags(), saved.tags());
                    assertEquals("owner", saved.owner());
                    assertEquals(edited.currentPromptVersion(), saved.currentPromptVersion());
                    assertEquals(op.equals("update") ? null : "revised", saved.category());
                    assertEquals(op.equals("update") ? null : "changed", saved.description());
                    for (var reader : List.of(b, reload(right))) {
                        assertEquals(saved.tags(), reader.getTemplate(id).tags());
                        assertTrue(reader.findTemplateByCode("before-" + key).isEmpty());
                        assertEquals(id, reader.findTemplateByCode("after-" + key).orElseThrow().templateId());
                        if (headed) assertEquals("inert", reader.getCurrentVersion(id).templateBody());
                    }
                }
            }
        }
    }

    @Test
    void keepRawLegacyTextBeforeCheckingRepresentability() {
        var db = catalogDb();
        try (var context = writerContext(db)) {
            db.update("insert into prompt.prompt_template(template_id,name,tags) values(?,?,?)",
                    "pt-889", "Legacy witness", "\u2003,");
            var svc = reload(context);
            assertEquals(List.of("\u2003"), svc.archiveTemplate("pt-889", "editor", svc.snapshot("pt-889").revision()).tags());
            svc.updateTemplate("pt-889", null, "note", null, List.of("\u2003"), "editor", svc.snapshot("pt-889").revision());
            assertEquals("\u2003,", db.queryForObject(
                    "select tags from prompt.prompt_template where template_id='pt-889'", String.class));
            svc.updateTemplate("pt-889", null, "clear", null, List.of(), "editor", svc.snapshot("pt-889").revision());
            assertThrows(IllegalArgumentException.class, () ->
                    svc.updateTemplate("pt-889", "lost", null, null, List.of("\u2003"), "editor", svc.snapshot("pt-889").revision()));
            assertTrue(reload(context).getTemplate("pt-889").tags().isEmpty());
            assertTrue(svc.findTemplateByCode("lost").isEmpty());
        }
    }

    @Test
    void rollbackAndMissingRowsCannotPublishEditsOrRecreateTemplates() {
        var db = catalogDb();
        var abort = new JdbcTemplate(db.getDataSource()) {
            @Override public int update(String sql, Object... args) {
                int n = super.update(sql, args);
                if (sql.stripLeading().startsWith("UPDATE prompt.prompt_template")) {
                    assertEquals(1, n);
                    throw new IllegalStateException("abort after update");
                }
                return n;
            }
        };
        try (var good = writerContext(db); var bad = writerContext(abort)) {
            var a = reload(good);
            String id = a.createTemplate("rollback-source", "", null, List.of(), "owner", null).templateId();
            var b = reload(bad);
            var before = a.getTemplate(id);
            assertEquals("abort after update", assertThrows(IllegalStateException.class, () ->
                    b.updateTemplate(id, "ghost", "", "test", List.of("trial"), "editor", b.snapshot(id).revision())).getMessage());
            assertEquals(before, a.getTemplate(id));
            assertTrue(b.findTemplateByCode("ghost").isEmpty());
            assertEquals(before, b.findTemplateByCode("rollback-source").orElseThrow());
            assertEquals("retry", a.updateTemplate(id, "retry", "", "test", null, "editor", a.snapshot(id).revision()).name());
            db.update("delete from prompt.prompt_template where template_id=?", id);
            assertThrows(PlatformException.class, () -> a.archiveTemplate(id, "editor", a.snapshot(id).revision()));
            assertTrue(a.findTemplateById(id).isEmpty());
        }
    }

    @Test
    void importedNamesResolveExactlyAfterColdRestore() {
        try (var context = writerContext(catalogDb())) {
            var a = reload(context);
            String file = "---\nname: 前---后\ntags: [\"花展,开幕\",\"甲\u2028乙\"]\n---\nHello";
            var t = a.importPromptFile(file, "example.md", "author");
            var other = a.createTemplate("前", "", null, List.of(), "author", null);
            var b = reload(context);
            assertEquals(t.templateId(), b.findTemplateByCode(PromptJdbcRepository.derivedCode("前---后")).orElseThrow().templateId());
            assertEquals(other.templateId(), b.findTemplateByCode(PromptJdbcRepository.derivedCode("前")).orElseThrow().templateId());
            assertEquals(List.of("花展,开幕", "甲\u2028乙"), b.getTemplate(t.templateId()).tags());
            assertEquals("Hello", b.getCurrentVersion(t.templateId()).templateBody());
            assertThrows(PlatformException.class, () -> b.importPromptFile(file, "example.md", "author"));
        }
    }

    @Test
    void twoWritersCanAppendOnIndependentTemplatesWithoutReusingAVersionId() {
        var db = catalogDb();
        try (var left = writerContext(db); var right = writerContext(new JdbcTemplate(db.getDataSource()))) {
            var a = reload(left);
            var first = a.createTemplate("Independent A", null, "test", List.of(), "a", null);
            var second = a.createTemplate("Independent B", null, "test", List.of(), "a", null);
            var b = reload(right);
            var one = a.createVersion(first.templateId(), "one", null, "", "a", a.snapshot(first.templateId()).revision());
            var two = b.createVersion(second.templateId(), "two", null, "", "b", b.snapshot(second.templateId()).revision());
            assertNotEquals(one.versionId(), two.versionId());
            assertEquals("1.0.0", two.promptVersion());
            assertEquals("two", reload(left).getCurrentVersion(second.templateId()).templateBody());
        }
    }

    @Test
    void readingCommittedHistoryDoesNotAcknowledgeANewHeadForAWarmWriter() {
        var db = catalogDb();
        try (var left = writerContext(db); var right = writerContext(new JdbcTemplate(db.getDataSource()))) {
            var a = reload(left);
            String id = a.createTemplate("Warm history", null, "test", List.of(), "a", null).templateId();
            a.createVersion(id, "old", null, "", "a", a.snapshot(id).revision());
            var b = reload(right);
            var seen = b.snapshot(id).revision();
            var latest = a.createVersion(id, "revised", null, "", "a", a.snapshot(id).revision());
            var access = new com.example.platform.prompt.PromptVersionAccess() {
                public com.example.platform.shared.authorization.CanonicalActor requireReader() {
                    return com.example.platform.shared.authorization.CanonicalActor.user("b", "t", java.util.Set.of(), "oidc");
                }
                public com.example.platform.shared.authorization.CanonicalActor requireEditor(String ignored) {
                    throw new AssertionError("read only");
                }
            };
            var reads = new com.example.platform.prompt.api.PromptController(b, null, access);
            assertEquals(2, reads.listVersions(id).size());
            assertEquals("revised", reads.getVersion(id, latest.promptVersion()).templateBody());
            assertThrows(PlatformException.class, () -> b.archiveTemplate(id, "editor", seen));
            assertThrows(PlatformException.class, () -> b.createVersion(id, "stale", null, "", "b", seen));
            assertEquals(2, reads.listVersions(id).size());
        }
    }

    @Test
    void confirmedEditSurvivesRestartButNeverAnInterveningWriteOrRestoration() {
        var db = catalogDb();
        try (var left = writerContext(db); var right = writerContext(new JdbcTemplate(db.getDataSource()))) {
            var a = reload(left);
            var b = reload(right);
            String id = a.createTemplate("Revision test", "before", "demo", List.of("x"), "a", null).templateId();
            db.update("update prompt.prompt_template set updated_at = timestamp '2100-01-01' where template_id=?", id);
            var initial = b.snapshot(id);
            assertEquals(initial, reload(right).snapshot(id));
            assertTrue(b.listTemplates().contains(initial.template()));
            String other = a.createTemplate("Independent", null, "demo", List.of(), "a", null).templateId();
            assertEquals(initial, b.snapshot(id));
            assertEquals(409, assertThrows(PlatformException.class, () ->
                    a.archiveTemplate(id, "a", b.snapshot(other).revision())).getErrorCode().status());
            a.updateTemplate(id, null, "after", "demo", null, "a", initial.revision());
            var seen = b.snapshot(id);
            assertEquals(initial.template().updatedAt().plusNanos(1000), seen.template().updatedAt());
            a.updateTemplate(id, null, "before", "demo", null, "a", seen.revision());
            var restored = b.snapshot(id);
            assertNotEquals(initial.revision(), restored.revision());
            for (var stale : List.of(initial, seen)) {
                assertEquals(409, assertThrows(PlatformException.class, () ->
                        b.createVersion(id, "draft", null, "", "b", stale.revision())).getErrorCode().status());
                assertEquals(restored, b.snapshot(id));
            }
            assertThrows(IllegalArgumentException.class, () -> b.archiveTemplate(id, "b", null));
            b.createVersion(id, "draft", null, "", "b", restored.revision());
            assertEquals("b", a.getCurrentVersion(id).createdBy());
            assertEquals(1, a.committedVersions(id).size());
            assertThrows(PlatformException.class, () ->
                    a.rollbackToVersion(id, "1.0.0", "a", restored.revision()));
            assertEquals(1, a.committedVersions(id).size());
        }
    }

    @Test
    void revisionCheckPrecedesHistoryAndFailedCommitCannotPublish() {
        var jdbc = catalogDb();
        try (var context = writerContext(jdbc)) {
            var service = reload(context);
            String id = service.createTemplate("Atomic recovery", null, "demo", List.of(), "a", null).templateId();
            var first = service.createVersion(id, "first", null, "", "a", service.snapshot(id).revision());
            String stale = service.snapshot(id).revision();
            var head = service.createVersion(id, "head", null, "", "b", stale);
            // A stale edit cannot resolve even a missing historical label before the row lock.
            assertEquals("PROMPT-409-002", assertThrows(PlatformException.class,
                    () -> service.rollbackToVersion(id, "1.0.99", "a", stale)).getErrorCode().code());
            String confirmed = service.snapshot(id).revision();
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    context.getBean(DataSourceTransactionManager.class));
            var aborted = tx.execute(status -> {
                var pending = service.rollbackToVersion(id, first.promptVersion(), "a", confirmed);
                assertThrows(PlatformException.class, () -> service.getVersion(pending.versionId()));
                status.setRollbackOnly();
                return pending;
            });
            assertEquals(confirmed, service.snapshot(id).revision());
            assertThrows(PlatformException.class, () -> service.getVersion(aborted.versionId()));
            assertEquals(2, service.committedVersions(id).size());
            var restored = service.rollbackToVersion(id, first.promptVersion(), "a", confirmed);
            assertEquals(aborted.promptVersion(), restored.promptVersion());
            assertEquals(head.promptVersion(), restored.previousVersion());
            assertEquals("first", restored.templateBody());
            assertEquals(restored, service.getVersion(restored.versionId()));
            assertEquals(3, reload(context).committedVersions(id).size());
        }
    }
}
