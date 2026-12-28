package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.creative.CreativeWorkflowCatalog;

import com.example.platform.creative.CreativeProcess;

import com.example.platform.creative.WorkflowPackages;

import com.example.platform.artifact.contract.CreativeAsset;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import com.example.platform.workflow.CreativeRuns;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class WorkflowPackagesTest {
    @Test void startRetryReturnsOnlyTheAuthorizedAcknowledgement() {
        var runs = mock(CreativeRuns.class);
        var catalog = mock(CreativeWorkflowCatalog.class);
        var access = mock(TimelineProjectAuthorizationService.class);
        var process = new CreativeProcess(null, runs, null, catalog, null, null, null, null, access);
        var key = UUID.randomUUID();
        var intent = new CreativeProcess.Intent(key, "definition", 1, "plan", null, null,
                null, null, null, null, null, null, CreativeProcess.Repeat.ALL, 0, 0,
                Map.of("source", new CreativeAsset.Pin(UUID.randomUUID(), 1, "a".repeat(64))));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.node.ObjectNode wire = json.valueToTree(intent);
        assertTrue(wire.required("recipe").isNull());
        assertEquals(intent,json.convertValue(wire,CreativeProcess.Intent.class));
        wire.putObject("recipe").put("version",1);
        assertThrows(IllegalArgumentException.class, () -> json.convertValue(wire,CreativeProcess.Intent.class));
        var ack = new CreativeRuns.View("run", "tenant", "workspace", "project", "ACCEPTED",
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

    @Test void noCallOrChargeAuthority() {
        for(int[] limits:java.util.List.of(new int[]{1,0},new int[]{0,1},new int[]{-1,0}))
            assertThrows(IllegalArgumentException.class, () -> new CreativeProcess.Intent(
                    java.util.UUID.randomUUID(),"definition",1,"plan","rev","hash",
                    new CreativeAsset.Pin(java.util.UUID.randomUUID(),1,"a".repeat(64)),
                    "clip",null,new CreativeProcess.Shot(null,UUID.randomUUID(),UUID.randomUUID(),"choice"),"Title",null,
                    CreativeProcess.Repeat.ALL,limits[0],limits[1]));
    }
}
