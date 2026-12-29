package com.example.platform.config.render;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.authorization.CanonicalActor;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

class RenderJobSubmissionControllerTest {
    @Test void replayNormalizesFrameRateAndDistinguishesRaster() {
        var raster = com.example.platform.render.domain.renderplan.RenderRaster.DEFAULT;
        var full = new com.example.platform.render.domain.renderplan.RenderRaster(1920, 1080);
        String key = RenderSubmissionIdempotencyService.requestHash("rev-1", 0, 1000, 24, 1, "default", "MP4", raster);
        org.junit.jupiter.api.Assertions.assertEquals(key, RenderSubmissionIdempotencyService.requestHash(
                "rev-1", 0, 1000, 48, 2, "default", "MP4", raster));
        org.junit.jupiter.api.Assertions.assertNotEquals(key, RenderSubmissionIdempotencyService.requestHash(
                "rev-1", 0, 1000, 24, 1, "default", "MP4", full));
    }

    @Test void reservationAndCompletionRequireTheSubmissionTransaction() {
        var db = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        var service = new RenderSubmissionIdempotencyService(db);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.reserve("tenant", "project", "key", "hash"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> service.complete("tenant", "project", "key", "job", "request", "plan", "workflow", false));
        verifyNoInteractions(db);
    }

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

    @Test void formalProductRouteUsesSharedRevisionSubmissionAndPreservesReplayIdentity() throws Exception {
        var submissions = mock(RevisionRenderSubmissionService.class);
        var actors = mock(CanonicalActorResolver.class);
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(CanonicalActor.user("actor", "tenant", Set.of(), "test")));
        var result = new RenderJobSubmissionHttpResponse("job", "request", "plan", "PLANNED", "render:tenant:job", true);
        when(submissions.submit(any(), any(), any(), eq("intent-1")))
                .thenReturn(new RevisionRenderSubmissionService.Submission(true, result))
                .thenReturn(new RevisionRenderSubmissionService.Submission(false, result));
        var validator = new LocalValidatorFactoryBean(); validator.afterPropertiesSet();
        var mvc = MockMvcBuilders.standaloneSetup(new RenderJobSubmissionController(submissions, actors))
                .setValidator(validator).build();
        String body = """
                {"revisionId":"revision-1","extent":{"startMillis":0,"endMillis":2000,
                  "frameRateNumerator":24,"frameRateDenominator":1},"outputFormat":"MP4","profile":"default"}
                """;
        mvc.perform(post("/api/render-jobs").header("Idempotency-Key", "intent-1")
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.renderJobId").value("job"));
        mvc.perform(post("/api/render-jobs").header("Idempotency-Key", "intent-1")
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.renderJobId").value("job"));
        mvc.perform(post("/api/render-jobs").contentType(MediaType.APPLICATION_JSON)
                .content("{\"revisionId\":\"\",\"profile\":\"default\"}"))
                .andExpect(status().isBadRequest());
        verify(submissions, times(2)).submit(any(), any(), any(), eq("intent-1"));
    }
}
