package com.example.platform.workflow.run;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.*;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.ShotProduction.*;
import com.example.platform.workflow.plan.*;
import io.temporal.activity.Activity;
import io.temporal.activity.ActivityExecutionContext;
import io.temporal.activity.ActivityInfo;
import io.temporal.failure.ApplicationFailure;
import java.util.*;
import org.junit.jupiter.api.Test;

class ShotProductionTest {
    @Test
    void readsOnlyScopedSuccessfulPicturesAndRejectsCorruptStorage() {
        var store = mock(WorkflowRunStore.class);
        var actors = mock(CanonicalActorResolver.class);
        var scopes = mock(ProjectScopeQueries.class);
        var auth = mock(AuthorizationDecisionPort.class);
        var service = new WorkflowRunService(store, null, actors, scopes, auth, null);
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(
                new CanonicalActor("owner", ActorType.USER, "t", Set.of(), "jwt", "account")));
        when(scopes.resolveForAcceptance("t","p")).thenReturn(new ProjectScope("t","w","p"));
        var source = new Pin("source", "a".repeat(64), "track");
        var result = new Pin("result", "b".repeat(64), "other");
        var intent = new ShotRendition.Intent("camera-shot.v1", "intro", new ShotRendition.Position(0,0,0),
                new ShotRendition.Position(1,0,0), 60000, "6/1");
        String version = new ShotRendition(intent, ShotRendition.Pass.FINAL).shotVersion();
        var input = new Input("r1", "A".repeat(43)+"=", "first", version, source, intent, "FINAL", null, null);
        var envelope = RunJson.write(RunJson.inputs(RunJson.write(Map.of("shot",input))));
        var output = RunJson.write(result);
        var row = new WorkflowRunStore.ShotRun("id", "SUCCEEDED", envelope, output);
        when(store.shotRuns("t","p","id")).thenReturn(List.of(row));
        assertEquals(List.of(new ShotDelivery("id","SUCCEEDED",input,result,null)), service.shotDeliveries("t","p","id"));
        assertTrue(service.shotDeliveries("t","p","absent").isEmpty());
        var unknownPass = new WorkflowRunStore.ShotRun("id", "SUCCEEDED",
                envelope.replace("FINAL", "PRIVATE_UNKNOWN"), output);
        var error = assertThrows(IllegalArgumentException.class,
                () -> WorkflowRunService.delivery("p", unknownPass));
        assertEquals("Unsupported rendition pass", error.getMessage());
        assertNull(WorkflowRunService.delivery("p", new WorkflowRunStore.ShotRun("id","FAILED",envelope,output)).output());
        for (String bad : List.of("{}", envelope.replace(version, "0".repeat(64)), envelope.replace("shot\":", "shot\":0,\"shot\":"))) {
            assertThrows(IllegalArgumentException.class, () -> WorkflowRunService.delivery("p",
                    new WorkflowRunStore.ShotRun("id","SUCCEEDED",bad,output)));
        }
        assertThrows(IllegalArgumentException.class, () -> WorkflowRunService.delivery("p",
                new WorkflowRunStore.ShotRun("id","SUCCEEDED",envelope,"{}")));
        doThrow(new SecurityException()).when(auth).requireAuthorized(any());
        assertThrows(SecurityException.class, () -> service.shotDeliveries("t","p","id"));
        assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> service.shotDeliveries("x","p","id"));
        verify(store).shotRuns("t","p","id");
        verify(store).shotRuns("t","p","absent");
        verifyNoMoreInteractions(store);
    }

    @Test
    void processWritesRejectForeignWorkflowsPlansAndUnpinnedSteps() {
        var store = mock(WorkflowRunStore.class);
        var activities = new ShotActivities.ProcessResults(store);
        var info = mock(ActivityInfo.class);
        var context = mock(ActivityExecutionContext.class);
        when(context.getInfo()).thenReturn(info);
        var root = WorkflowPlan.Node.control("root", WorkflowPlan.Kind.SEQUENCE);
        var wait = new WorkflowPlan.Node("timer", WorkflowPlan.Kind.WAIT, null,
                new WorkflowPlan.Wait(WorkflowPlan.WaitKind.TIMER, 1), 0, 0, null, null, null, null, null, null);
        var plan = new WorkflowPlan(1, "def", 1, "t", "p", "root", List.of(root, wait),
                List.of(new WorkflowPlan.ControlEdge("root", "timer", 0)));
        var codec = new WorkflowPlanCodec();
        String step = WorkflowStepIdentity.child(WorkflowStepIdentity.root("root"), "timer");
        String forged = WorkflowStepIdentity.root("timer");
        try (var temporal = mockStatic(Activity.class)) {
            temporal.when(Activity::getExecutionContext).thenReturn(context);
            when(info.getActivityTaskQueue()).thenReturn("workflow-process");
            when(info.getWorkflowId()).thenReturn(WorkflowDispatch.workflowId("other"));
            assertThrows(ApplicationFailure.class, () -> activities.stepCompleted("run", step, null));
            when(info.getWorkflowId()).thenReturn(WorkflowDispatch.workflowId("run"));
            when(info.getActivityTaskQueue()).thenReturn("creative-process-v1");
            assertThrows(ApplicationFailure.class, () -> activities.terminal("run", "FAILED", "ERR", null));
            verifyNoInteractions(store);
            when(info.getActivityTaskQueue()).thenReturn("workflow-process");
            var shot = ShotProductionPlan.forProject("t", "p");
            when(store.lock("run")).thenReturn(pinned(shot, codec.digest(shot)), pinned(plan, "bad"),
                    pinned(plan, codec.digest(plan)));
            assertThrows(ApplicationFailure.class, () -> activities.terminal("run", "FAILED", "ERR", null));
            assertThrows(ApplicationFailure.class, () -> activities.stepCompleted("run", step, null));
            assertThrows(ApplicationFailure.class, () -> activities.waiting("run", forged, "TIMER", 1L));
            assertThrows(ApplicationFailure.class, () -> activities.waiting("run", step, "WRONG", 1L));
            assertThrows(ApplicationFailure.class, () -> activities.stepCompleted("run", forged, null));
            assertThrows(ApplicationFailure.class, () -> activities.terminal("run", "FAILED", "ERR", forged));
            verify(store, times(6)).lock("run");
            verifyNoMoreInteractions(store);
            activities.waiting("run", step, "TIMER", 1L);
            activities.stepCompleted("run", step, null);
            verify(store).waiting("run", step, "TIMER", 1L);
            verify(store).completed("run", step, null);
        }
    }

    @Test
    void unrelatedEmptyNestedForeachDoesNotProbeHypotheticalIterations() {
        var store = mock(WorkflowRunStore.class);
        var activities = new ShotActivities.ProcessResults(store);
        var root = WorkflowPlan.Node.control("root", WorkflowPlan.Kind.SEQUENCE);
        var outer = foreach("outer");
        var inner = foreach("inner");
        var timer = new WorkflowPlan.Wait(WorkflowPlan.WaitKind.TIMER, 1);
        var body = new WorkflowPlan.Node("body", WorkflowPlan.Kind.WAIT, null, timer, 0, 0,
                null, null, null, null, null, null);
        var next = new WorkflowPlan.Node("next", WorkflowPlan.Kind.WAIT, null, timer, 0, 0,
                null, null, null, null, null, null);
        var plan = new WorkflowPlan(1, "def", 1, "t", "p", "root", List.of(root, outer, inner, body, next),
                List.of(new WorkflowPlan.ControlEdge("root", "outer", 0),
                        new WorkflowPlan.ControlEdge("outer", "inner", 0),
                        new WorkflowPlan.ControlEdge("inner", "body", 0),
                        new WorkflowPlan.ControlEdge("root", "next", 1)));
        var info = mock(ActivityInfo.class);
        var context = mock(ActivityExecutionContext.class);
        when(context.getInfo()).thenReturn(info);
        when(info.getActivityTaskQueue()).thenReturn("workflow-process");
        when(info.getWorkflowId()).thenReturn(WorkflowDispatch.workflowId("run"));
        String digest = new WorkflowPlanCodec().digest(plan);
        when(store.lock("run")).thenReturn(pinned(plan, digest, "[]"), pinned(plan, digest, "[]"),
                pinned(plan, digest, "[{\"items\":[]}]"), pinned(plan, digest, "[{\"items\":[1]}]"));
        String position = WorkflowStepIdentity.root("root");
        String done = WorkflowStepIdentity.child(position, "outer");
        String step = WorkflowStepIdentity.child(position, "next");
        when(store.completedStepIds("run")).thenReturn(Set.of(done), Set.of());
        try (var temporal = mockStatic(Activity.class)) {
            temporal.when(Activity::getExecutionContext).thenReturn(context);
            activities.waiting("run", step, "TIMER", 1L);
            verify(store, never()).completedStepIds(anyString());
            String first = WorkflowStepIdentity.child(done + "/item-0", "inner");
            String nested = WorkflowStepIdentity.child(first + "/item-0", "body");
            assertThrows(ApplicationFailure.class, () -> activities.waiting("run", nested, "TIMER", 1L));
            assertThrows(ApplicationFailure.class, () -> activities.waiting("run", nested, "TIMER", 1L));
            String outside = WorkflowStepIdentity.child(first + "/item-1", "body");
            assertThrows(ApplicationFailure.class, () -> activities.waiting("run", outside, "TIMER", 1L));
            activities.waiting("run", nested, "TIMER", 1L);
            verify(store, times(4)).completedStepIds("run");
            verify(store, never()).completed(anyString(), anyString());
        }
    }

    private static WorkflowPlan.Node foreach(String id) {
        return new WorkflowPlan.Node(id, WorkflowPlan.Kind.FOREACH, null, null, 1000, 32,
                new WorkflowPlan.ValueRef(
                        id.equals("outer") ? WorkflowPlan.Source.INPUT : WorkflowPlan.Source.ITEM, "items"), null, null, null, null, null);
    }

    private static WorkflowRunStore.Run pinned(WorkflowPlan plan, String digest) {
        return pinned(plan, digest, "[]");
    }

    private static WorkflowRunStore.Run pinned(WorkflowPlan plan, String digest, String items) {
        return new WorkflowRunStore.Run("run", "t", "w", "p", "key", "request", "{}",
                plan.definitionId(), plan.definitionVersion(), digest, new WorkflowPlanCodec().encode(plan),
                RunJson.write(Map.of("items", items)), "{}", "ACCEPTED", false, null);
    }
}
