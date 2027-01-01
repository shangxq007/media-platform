package com.example.platform.component.output;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.platform.config.render.IncrementalRenderController;
import com.example.platform.config.render.RenderJobSubmissionController;
import com.example.platform.config.render.RevisionRenderSubmissionService;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Uses the application's mapper and exception advice with both submission controllers. */
class RenderSubmissionTransportTest {
    @Test void undeclaredFieldsCannotReachEitherSubmissionPath() throws Exception {
        var submissions = mock(RevisionRenderSubmissionService.class);
        var actors = mock(CanonicalActorResolver.class);
        var mvc = MockMvcBuilders.standaloneSetup(new RenderJobSubmissionController(submissions, actors),
                new IncrementalRenderController(submissions, actors))
                .setControllerAdvice(new com.example.platform.web.GlobalExceptionHandler(Optional.empty())).build();
        var json = new com.example.platform.PlatformSerializationConfiguration().objectMapper();
        var extent = java.util.Map.of("startMillis", 0, "endMillis", 1000,
                "frameRateNumerator", 24, "frameRateDenominator", 1);
        for (boolean incremental : new boolean[]{false, true}) {
            String path = incremental ? "/api/incremental-render/plans" : "/api/render-jobs";
            var body = new java.util.HashMap<String, Object>();
            body.put(incremental ? "targetRevisionId" : "revisionId", "rev-1");
            if (incremental) {
                body.put("referenceRevisionId", "rev-0");
                body.put("referenceRenderJobId", "job-0");
            }
            body.put("profile", "default");
            body.put("outputFormat", "MP4");
            body.put("extent", extent);
            for (String field : java.util.List.of("allocationMode", "workspaceId", "tenantId", "initiator")) {
                body.put(field, "untrusted");
                mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                        .andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.detail").value("Invalid request body"))
                        .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("untrusted"))));
                body.remove(field);
            }
            var untrusted = new java.util.HashMap<String, Object>(extent);
            untrusted.put("workspaceId", "foreign");
            body.put("extent", untrusted);
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/render-jobs").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Invalid request body"));
        verifyNoInteractions(actors, submissions);
    }
}
