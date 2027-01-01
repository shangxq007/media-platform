package com.example.platform.workflow.plan;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.*;
import com.example.platform.outbox.app.OutboxEventService;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.run.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CreativeReleaseTest {
    private final WorkflowRunStore store = mock(WorkflowRunStore.class);
    private final WorkflowRunStore.Run run = mock(WorkflowRunStore.Run.class);
    private final CanonicalActor actor =
            new CanonicalActor("owner", ActorType.USER, "tenant", Set.of(), "jwt", "account");
    private final CanonicalActorResolver actors = mock(CanonicalActorResolver.class);
    private final ProjectScopeQueries scopes = mock(ProjectScopeQueries.class);
    private final AuthorizationDecisionPort auth = mock(AuthorizationDecisionPort.class);
    private final OutboxEventService outbox = mock(OutboxEventService.class);
    private final WorkflowRunService service =
            new WorkflowRunService(store, mock(WorkflowAdmission.class), actors, scopes, auth, outbox);
    private final Map<String, Object> step = new HashMap<>();

    @BeforeEach
    void pending() {
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(actor));
        when(scopes.resolveForAcceptance("tenant", "project"))
                .thenReturn(new ProjectScope("tenant", "workspace", "project"));
        when(store.find("tenant", "run")).thenReturn(Optional.of(run));
        when(store.lock("run")).thenReturn(run);
        when(run.status()).thenReturn("RUNNING");
        when(run.projectId()).thenReturn("project");
        when(run.workflowPlanDigest()).thenReturn("plan");
        when(run.planJson()).thenReturn(new WorkflowPlanCodec().encode(new CreativePlanTest().plan()));
        step.put("wait_kind", "APPROVAL");
        step.put("status", "WAITING");
        when(store.lockWait("run", "w")).thenReturn(List.of(step));
    }

    @Test
    void staleFirstApprovalStopsAfterLockBeforeWrite() {
        var invalid = new IllegalArgumentException("stale");
        var actual = assertThrows(IllegalArgumentException.class, () ->
                service.releaseChecked("tenant", "run", "w", "id", true, "plan", first -> {
                    assertTrue(first);
                    var order = inOrder(store);
                    order.verify(store).lock("run");
                    order.verify(store).lockWait("run", "w");
                    throw invalid;
                }));
        assertSame(invalid, actual);
        verify(store, never()).release(any(), any(), any(), anyBoolean(), any());
        verifyNoInteractions(outbox);
    }

    @Test
    void sameActorCanReadCompletedReceiptWithoutFreshImpact() {
        step.put("release_id", "id");
        step.put("approved", true);
        step.put("released_by_json", RunJson.write(actor));
        when(run.status()).thenReturn("SUCCEEDED");
        var review = mock(WorkflowRunService.CreativeReview.class);
        service.releaseChecked("tenant", "run", "w", "id", true, "plan", review);
        verify(review).check(false);
        verify(auth, times(2)).requireAuthorized(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void noGenericBypassOrMissingReview() {
        assertThrows(IllegalArgumentException.class,
                () -> service.release("tenant", "run", "w", "id", true));
        assertThrows(IllegalArgumentException.class,
                () -> service.releaseChecked("tenant", "run", "w", "id", true, "plan", null));
        verifyNoInteractions(outbox);
    }
}
