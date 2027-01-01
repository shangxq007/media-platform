package com.example.platform.prompt;

import com.example.platform.prompt.app.PromptTemplateService;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Version-specific local rendering only. Never creates an execution. */
@Service
public class StagePromptPreview {
    private final PromptVersionAccess access;
    private final PromptTemplateService catalog;

    public StagePromptPreview(PromptVersionAccess access, PromptTemplateService catalog) {
        this.access = access;
        this.catalog = catalog;
    }

    public String preview(String template, String version, Map<String, Object> variables) {
        access.requireReader();
        if (catalog.committedVersions(template).stream().noneMatch(v -> v.promptVersion().equals(version)))
            throw new IllegalArgumentException("Choose a readable, committed prompt version");
        var result = catalog.render(template, version, variables, true);
        if (!result.missingVariables().isEmpty()) throw new IllegalArgumentException("Use title, facts and style variables only");
        return result.renderedPrompt();
    }
}
