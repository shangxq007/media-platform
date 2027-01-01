package com.example.platform.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class SpaFallbackControllerTest {
    @Test void capabilityNoticeHasAnExactReadOnlyDocumentRoute() throws Exception {
        var server = MockMvcBuilders.standaloneSetup(new SpaFallbackController()).build();
        server.perform(get("/capabilities").accept("text/html"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
        server.perform(get("/capabilities").accept("application/json"))
                .andExpect(status().isNotAcceptable());
        server.perform(post("/capabilities")).andExpect(status().isMethodNotAllowed());
        server.perform(get("/api/capabilities")).andExpect(status().isNotFound());
        server.perform(get("/capabilities/other")).andExpect(status().isNotFound());
    }

    @Test void renderOperationsSupportsHtmlRefreshWithoutCatchingApiOrAssets() throws Exception {
        var server = MockMvcBuilders.standaloneSetup(new SpaFallbackController()).build();
        server.perform(get("/operations/renders").accept("text/html"))
                .andExpect(status().isOk()).andExpect(forwardedUrl("/index.html"));
        server.perform(get("/operations/renders").accept("application/json"))
                .andExpect(status().isNotAcceptable());
        server.perform(post("/operations/renders")).andExpect(status().isMethodNotAllowed());
        for (String path : new String[]{"/operations/renders/other", "/operations/unknown",
                "/api/render-jobs", "/api/operations/renders", "/assets/missing.js"}) {
            server.perform(get(path).accept("text/html")).andExpect(status().isNotFound());
        }
    }

    @Test void canonicalNleRouteLoadsTheReactApplicationDocument() throws Exception {
        MockMvcBuilders.standaloneSetup(new SpaFallbackController()).build()
                .perform(get("/w/workspace-1/projects/project-1/edit"))
                .andExpect(status().isOk())
                .andExpect(forwardedUrl("/index.html"));
    }
}
