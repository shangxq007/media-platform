package com.example.platform.prompt.infrastructure;

import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.domain.PromptExecutionRun;
import com.example.platform.prompt.domain.PromptTemplate;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Loads JDBC-backed prompt data into the in-memory service cache on startup.
 */
@Component
public class PromptPersistenceBootstrap implements SmartInitializingSingleton {

    private final PromptJdbcRepository repository;
    private final PromptTemplateService templateService;

    public PromptPersistenceBootstrap(PromptJdbcRepository repository,
                                      PromptTemplateService templateService) {
        this.repository = repository;
        this.templateService = templateService;
    }

    // Populate the catalog and both ID sequences before the web server can accept edits.
    @Override
    public void afterSingletonsInstantiated() {
        for (PromptTemplate template : repository.loadAllTemplates()) {
            templateService.restoreCatalogEntry(template, repository.loadVersionsForTemplate(template.templateId()));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void hydrateFromDatabase() {
        for (PromptExecutionRun run : repository.loadAllExecutions()) {
            templateService.hydrateExecution(run);
        }
    }
}
