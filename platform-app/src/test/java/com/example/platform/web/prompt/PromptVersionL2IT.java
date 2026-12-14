package com.example.platform.web.prompt;

import com.example.platform.prompt.app.PromptTemplateService;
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
            db.update("update prompt.prompt_template set current_prompt_version = null where template_id = ?", id);
            assertThrows(PlatformException.class, () -> writer.createVersion(id, "stale", null, "", "other"));
            assertEquals(1, repo.loadVersionsForTemplate(id).size());
            assertEquals(List.of(first), writer.listVersions(id));
            db.update("update prompt.prompt_template set current_prompt_version = ? where template_id = ?",
                    first.promptVersion(), id);
            var next = writer.createVersion(id, "retry", null, "", "other");
            assertEquals(first.promptVersion(), next.previousVersion());
            assertEquals(2, repo.loadVersionsForTemplate(id).size());
        }
    }
}
