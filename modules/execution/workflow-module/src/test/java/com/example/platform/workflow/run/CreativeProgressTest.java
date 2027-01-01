package com.example.platform.workflow.run;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.*;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.plan.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CreativeProgressTest {
    @Test
    void scopesBeforeReadingAnyStepAndPreservesExecutionDenial() {
        var store = mock(WorkflowRunStore.class);
        var actors = mock(CanonicalActorResolver.class);
        var scopes = mock(ProjectScopeQueries.class);
        var auth = mock(AuthorizationDecisionPort.class);
        var runs = new WorkflowRunService(store,null,actors,scopes,auth,null);
        var progress = new CreativeProgressService(store,runs);
        var actor = new CanonicalActor("owner",ActorType.USER,"t",Set.of(),"jwt","account");
        when(actors.resolveCurrentActor()).thenReturn(Optional.of(actor));
        when(scopes.resolveForAcceptance("t","p")).thenReturn(new ProjectScope("t","w","p"));
        var plan = new WorkflowPlanCodec().encode(new CreativePlanTest().plan());
        var inputs = RunJson.write(Map.of("intent","{}", "target","{\"clipId\":\"first\"}", "mark","{}"));
        var run = new WorkflowRunStore.Run("id","t","w","p","key","digest","{}","def",2,
                "plan",plan,inputs,"{}","RUNNING",false,null);
        when(store.find("t","id")).thenReturn(Optional.of(run));
        when(store.steps("id")).thenReturn(List.of(Map.of("step_id","review","status","WAITING","wait_kind","APPROVAL")));
        assertTrue(progress.inspect("t","other","id").isEmpty());
        assertTrue(progress.inspect("other","p","id").isEmpty());
        verifyNoInteractions(auth);
        var snapshot = progress.inspect("t","p","id").orElseThrow();
        assertEquals(List.of("review"),snapshot.pending());
        assertEquals("first",snapshot.evidence().target().required("clipId").textValue());
        assertEquals("p",snapshot.run().projectId());
        doThrow(new SecurityException()).when(auth).requireAuthorized(any());
        assertThrows(SecurityException.class, () -> progress.inspect("t","p","id"));
        verify(store,times(1)).steps("id");
        verify(store,never()).lock(any());
    }
}
