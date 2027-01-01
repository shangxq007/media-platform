package com.example.platform.workflow.run;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.identity.api.authorization.*;
import com.example.platform.identity.api.project.*;
import com.example.platform.shared.authorization.*;
import com.example.platform.workflow.ShotProduction.*;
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
}
