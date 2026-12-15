package com.example.platform.creative;

import com.example.platform.creative.StoryboardUses;

import com.example.platform.creative.StoryboardDraft;

import com.example.platform.creative.StoryboardLibrary;

import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.operation.application.CreativeRecipeDefinition;
import com.example.platform.creative.StoryboardDraft.*;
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

    @Test void placementImpactFollowsTheOccurrenceAndKeepsTheOriginalPins() {
        var a=intent("Traverse"); var b=new Intent("lamp","Lamp","Sweep","","",null,null,null,null,null);
        var source=new Source("artifact","1".repeat(64),"picture");var window=new Window("0","3");
        var ca=new Candidate(new UUID(0,3),a.shotId(),a.version(),source,window,"First",null,null);
        var cb=new Candidate(new UUID(0,4),b.shotId(),b.version(),source,window,"Second",null,null);
        var card=new Card(ID,null,a.shotId(),"","2",null,null,null);
        var original=new StoryboardDraft("","",null,List.of(a,b),List.of(ca,cb),List.of(card),null);
        var old=new StoryboardLibrary.Version(ID,1,"2".repeat(64),"author",original);
        var pin=new StoryboardLibrary.Pin(ID,1,old.contentDigest(),StoryboardLibrary.SelectionMode.CURRENT);
        var use=new StoryboardUses.Use("revision","track","clip","PINNED_SOURCE",ID,1,pin,ID,a.shotId(),a.version(),
                ca.id(),ca.version(),null,null,null,window,window,"revision","batch",source,"clip");
        var later=new Candidate(new UUID(0,5),a.shotId(),a.version(),source,window,"Later",null,null);
        java.util.function.Function<List<Card>,StoryboardUses.Impact> compare=cards->{
            var draft=new StoryboardDraft("","",null,List.of(a,b),List.of(ca,cb,later),cards,null);
            return StoryboardUses.compare(use,old,new StoryboardLibrary.Version(ID,2,"3".repeat(64),"author",draft));
        };
        var rebound=compare.apply(List.of(new Card(ID,null,b.shotId(),"","2",null,null,null)));
        assertEquals(StoryboardUses.OccurrenceBinding.BOUND,rebound.currentBinding());
        assertEquals(b.shotId(),rebound.currentShotId());
        assertEquals(b.version(),rebound.currentIntentVersion());
        assertEquals(a.version(),rebound.latestAdoptedShotVersion());
        assertEquals(List.of(),rebound.additionalCandidates());
        assertEquals(List.of(new StoryboardUses.CurrentAlternative(cb.id(),cb.version(),StoryboardUses.CandidateChange.NEWLY_RELEVANT)),rebound.availableCandidates());
        var unassigned=compare.apply(List.of(new Card(ID,null,null,"","2",null,null,null)));
        assertEquals(StoryboardUses.OccurrenceBinding.UNASSIGNED,unassigned.currentBinding());
        assertNull(unassigned.currentShotId());
        var removed=compare.apply(List.of());
        assertEquals(StoryboardUses.OccurrenceBinding.REMOVED,removed.currentBinding());
        assertNull(removed.currentIntentVersion());
        assertTrue(removed.availableCandidates().isEmpty());
        var annotated=compare.apply(List.of(new Card(ID,null,a.shotId(),"new note","2",null,null,null)));
        assertEquals(List.of("OCCURRENCE_NOTES_CHANGED"),annotated.changes());
        assertEquals("KEEP_ADOPTED_VERSION",annotated.review());
        assertEquals(List.of(later.id()),annotated.additionalCandidates());
    }
}
