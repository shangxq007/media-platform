package com.example.platform.web.render;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.platform.observability.monitoring.SentryMonitoringService;
import com.example.platform.operation.application.TimelineMediaClipOperationService;
import com.example.platform.operation.invocation.OperationInvocationPort;
import com.example.platform.operation.application.TimelineOperationException;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.identity.api.authorization.CanonicalActorResolver;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.web.GlobalExceptionHandler;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TimelineMediaClipOperationControllerMockMvcTest {

    private static final String TIMELINE_DIGEST = "A".repeat(43) + "=";

    private static final String APPLY_JSON = """
            {
              "request": {
                "baseRevisionId": "revision-R0",
                "baseContentHash": "%s",
                "trackId": "video-1",
                "clipId": "clip-1",

                "mediaStreamId": "stream-1",
                "artifactId": "artifact-1",
                "contentDigest": "%s",
                "sourceStart": "0/1",
                "sourceEnd": "10/1",
                "timelineStart": "0/1",
                "timelineEnd": "10/1",
                "rateNumerator": 1,
                "rateDenominator": 1,
                "direction": "FORWARD"
              },
              "expectedPlanDigest": "%s",
              "applyCommandId": "apply-1"
            }
            """.formatted(TIMELINE_DIGEST, "b".repeat(64), "c".repeat(64));

    private TimelineMediaClipOperationService service;
    private CanonicalActorResolver actorResolver;
    private OperationInvocationPort invocations;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        TenantContext.set("tenant-a");
        service = mock(TimelineMediaClipOperationService.class);
        invocations = mock(OperationInvocationPort.class);
        actorResolver = mock(CanonicalActorResolver.class);
        when(actorResolver.resolveCurrentActor()).thenReturn(Optional.of(
                CanonicalActor.user("actor-a", "tenant-a", Set.of(), "test")));
        var controller = new TimelineMediaClipOperationController(service, actorResolver, invocations);
        mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler(Optional.<SentryMonitoringService>empty()))
                .build();
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @ParameterizedTest
    @CsvSource({
            "STALE_TARGET_REF,409",
            "IDEMPOTENCY_KEY_CONFLICT,409",
            "AUTHORIZATION_DENIED,403",
            "CANDIDATE_INVALID,422",
            "SOURCE_REFERENCE_INVALID,422",
            "PERSISTENCE_FAILURE,500"
    })
    void applyMapsTypedFailureCategory(
            TimelineOperationException.Code code, int expectedStatus) throws Exception {
        when(service.preview(
                anyString(), anyString(), any(), any()))
                .thenThrow(new TimelineOperationException(code, List.of("typed failure")));

        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(APPLY_JSON))
                .andExpect(status().is(expectedStatus))
                .andExpect(jsonPath("$.errorCode").value(code.name()));
    }

    @Test
    void retiredSourceFieldRefusedBeforePreviewOrApply() throws Exception {
        String legacy = APPLY_JSON.replace("\"mediaStreamId\":", "\"mediaAssetId\":\"old-id\",\"mediaStreamId\":");
        org.junit.jupiter.api.Assertions.assertNotEquals(APPLY_JSON, legacy);
        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON).content(legacy))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(service, invocations);
    }

    @Test
    void malformedTransportIs400() throws Exception {
        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(APPLY_JSON.replace(TIMELINE_DIGEST, "not-a-digest")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_INPUT"));
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAB=",
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=="
    })
    void rejectsNoncanonicalTimelineDigest(String digest) throws Exception {
        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(APPLY_JSON.replace(TIMELINE_DIGEST, digest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_INPUT"));
    }

    @Test
    void missingAuthenticatedActorIs401() throws Exception {
        when(actorResolver.resolveCurrentActor()).thenReturn(Optional.empty());

        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(APPLY_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("UNAUTHENTICATED"));
    }

    @Test
    void unknownFailureRemains5xx() throws Exception {
        when(service.preview(
                anyString(), anyString(), any(), any()))
                .thenThrow(new RuntimeException("database unavailable"));

        mvc.perform(post("/api/tenants/tenant-a/projects/project-a/timeline-operations/add-media-clip/apply")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(APPLY_JSON))
                .andExpect(status().is5xxServerError());
    }
}
