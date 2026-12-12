package com.example.platform.web.render;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import com.example.platform.workflow.run.WorkflowRunService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class WorkflowPackagesTest {
    @Test void startRetryReturnsOnlyTheAuthorizedAcknowledgement() {
        var runs = mock(WorkflowRunService.class);
        var catalog = mock(CreativeWorkflowCatalog.class);
        var access = mock(TimelineProjectAuthorizationService.class);
        var process = new CreativeProcess(null, runs, null, catalog, null, null, null, null, access);
        var key = UUID.randomUUID();
        var intent = new CreativeProcess.Intent(key, "definition", 1, "plan", null, null,
                null, null, null, null, null, null, CreativeProcess.Repeat.ALL, 0, 0,
                Map.of("source", new ProjectCreativeVersions.Pin(UUID.randomUUID(), 1, "a".repeat(64))));
        var ack = new WorkflowRunService.View("run", "tenant", "workspace", "project", "ACCEPTED",
                "plan", null, List.of());
        when(runs.recover(eq("tenant"), eq("project"), eq(key.toString()), anyString()))
                .thenReturn(Optional.of(ack)).thenThrow(new SecurityException("start revoked"));
        assertSame(ack, process.start("tenant", "project", intent));
        assertThrows(SecurityException.class, () -> process.start("tenant", "project", intent));
        verify(access, times(2)).requireRead("tenant", "project");
        verify(runs, times(2)).recover(eq("tenant"), eq("project"), eq(key.toString()), anyString());
        verifyNoMoreInteractions(runs);
        verifyNoInteractions(catalog);
    }

    @Test void closedImport() {
        for (String raw : java.util.List.of(
                "{\"sourceProject\":\"p\",\"executable\":\"command\"}",
                "{\"sourceProject\":\"p\",\"sourceProject\":\"q\"}",
                "{\"sourceProject\":\"p\"}{}",
                "{\"sourceProject\":\"p\",\"file\":{\"pin\":{\"version\":1.1}}}"))
            assertThrows(IllegalArgumentException.class, () ->
                    WorkflowPackageController.decode(raw,WorkflowPackages.Selection.class));
    }

    @Test void missingDamagedOrIncompatibleFontCannotBind() {
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font(null,null));
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font("YWJj","wrong"));
        assertThrows(IllegalArgumentException.class, () -> WorkflowPackages.font("YWJj",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));
    }

    @Test void noCallOrChargeAuthority() {
        for(int[] limits:java.util.List.of(new int[]{1,0},new int[]{0,1},new int[]{-1,0}))
            assertThrows(IllegalArgumentException.class, () -> new CreativeProcess.Intent(
                    java.util.UUID.randomUUID(),"definition",1,"plan","rev","hash",
                    new ProjectCreativeVersions.Pin(java.util.UUID.randomUUID(),1,"a".repeat(64)),
                    "clip",new CreativeProcess.Recipe("recipe",1,"digest"),null,"Title",null,
                    CreativeProcess.Repeat.ALL,limits[0],limits[1]));
    }
}
