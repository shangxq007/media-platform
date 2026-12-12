package com.example.platform.web.render;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class WorkflowPackagesTest {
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
