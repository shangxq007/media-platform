package com.example.platform.prompt;

import com.example.platform.prompt.api.PromptController;
import com.example.platform.prompt.app.PromptSafetyPolicyService;
import com.example.platform.prompt.app.PromptTemplateService;

/** Public version endpoints for the paired MockMvc transport. */
public final class PromptRouteFixture {
    private PromptRouteFixture() {}

    public static Object versionRoutes(PromptTemplateService templates, PromptSafetyPolicyService policy,
                                       PromptVersionAccess access) {
        return new PromptController(templates, policy, access);
    }
}
