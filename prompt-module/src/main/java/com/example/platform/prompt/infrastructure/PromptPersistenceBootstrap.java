package com.example.platform.prompt.infrastructure;

import com.example.platform.prompt.app.PromptTemplateService;
import com.example.platform.prompt.domain.PromptTemplate;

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

    // Execution history is read in its authenticated scope, never cached at startup.
    @Override
    public void afterSingletonsInstantiated() {
        for (PromptTemplate template : repository.loadAllTemplates()) {
            templateService.restoreCatalogEntry(template, repository.loadVersionsForTemplate(template.templateId()));
        }
    }
}
