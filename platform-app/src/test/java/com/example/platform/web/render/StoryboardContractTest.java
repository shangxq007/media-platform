package com.example.platform.web.render;

import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.web.render.StoryboardDraft.*;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StoryboardContractTest {
    private static final UUID ID=UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static Intent intent(String requirement) {
        var camera=new ShotRendition.Intent("camera-shot.v1","passage",new ShotRendition.Position(-600,0,0),
                new ShotRendition.Position(600,0,0),60000,"3/1");
        return new Intent("passage","Sail","Traverse the inlet","Wide horizon","Observe the crossing",null,
                List.of(),List.of(),List.of(new Constraint("subject.action",Priority.REQUIRED,requirement)),camera);
    }
    @Test void independentCameraAndCreativeGoldens() {
        // Reference oracle uses big-endian length framing for N74 and compact UTF-8 record JSON for creative intent.
        var first=intent("Traverse the inlet");
        assertEquals("12cfa6da17dde95f0501071deaff866935ec09059d008d6e928db00f37aa24be",first.cameraVersion());
        assertEquals("c916bed88350f4b798f0b758b30b486a46071ed7101e083a7d337a4fcef269a7",first.version());
        var changed=intent("Return through the inlet");
        assertNotEquals(first.version(),changed.version());
        assertEquals(first.cameraVersion(),changed.cameraVersion());
    }
    @Test void panelsHaveAnInclusiveConceptualEndpointAndOneOccurrenceDuration() {
        var end=new Panel(ID,"conceptual end",null,"10/4");
        var middle=new Panel(new UUID(0,2),"turn",null,"1");
        var start=new Panel(new UUID(0,3),"enter",null,"0");
        var occurrence=new Card(ID,null,"passage","", "5/2",null,null,List.of(start,middle,end));
        assertEquals("5/2",occurrence.plannedDuration());assertEquals("5/2",end.localTime());
        assertThrows(IllegalArgumentException.class,()->new Card(ID,null,"passage","","2",null,null,List.of(end)));
        assertThrows(IllegalArgumentException.class,()->new Card(ID,null,"passage","","5/2",null,null,List.of(end,middle)));
        assertThrows(IllegalArgumentException.class,()->new Card(ID,null,"passage","","5/2",null,null,List.of(start,start)));
        assertThrows(IllegalArgumentException.class,()->new Window("5/2","5/2"));
    }
    @Test void boardOrderAndUnrelatedProseAreOutsideTheShotDigest() {
        var s=intent("Traverse the inlet");
        var a=new Card(ID,null,s.shotId(),"", "5/2",null,null,List.of());
        var b=new Card(new UUID(0,4),null,s.shotId(),"later","2",null,null,List.of());
        var first=new StoryboardDraft("","One",null,List.of(s),null,List.of(a,b),null);
        var second=new StoryboardDraft("","Two",null,List.of(s),null,List.of(b,a),null);
        assertNotEquals(CreativeRecipeDefinition.digest(first),CreativeRecipeDefinition.digest(second));
        assertEquals(first.shots().getFirst().version(),second.shots().getFirst().version());
        assertThrows(IllegalArgumentException.class,()->new StoryboardDraft("","",null,List.of(s,s),null,null,null));
    }
}
