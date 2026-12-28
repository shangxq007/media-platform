package com.example.platform.creative;

import com.example.platform.creative.CreativeProposalDraft;

import com.example.platform.operation.application.TimelineBatchCommand.Binding;
import com.example.platform.operation.application.TimelineBatchCommand.Target;
import com.example.platform.operation.application.TimelineOperationStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.platform.timeline.canonical.*;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationCurve;
import com.example.platform.timeline.canonicalmodel.CanonicalAutomationKeyframe;
import com.example.platform.timeline.semantics.effect.*;
import com.example.platform.shared.time.MediaTime;

class CreativeProposalDraftTest {
    final Target target=new Target("subject",null,null,null,null);
    final List<Binding> placements =
            List.of(new Binding("detail","subject","asset","digest","stream"));
    final List<TimelineOperationStep> steps=List.of(
            new TimelineOperationStep("timeline.clip.transform.set","2.0",target,Map.of("positionXMicros",500000,"positionYMicros",550000),null),
            new TimelineOperationStep("timeline.clip.picture-channels.set","1.0",target,Map.of("channels",List.of(Map.of("property","MASK_FEATHER",
                    "keys",List.of(Map.of("time","0/1","value",55000,"easing","SMOOTHSTEP"),Map.of("time","37/29","value",155000,"easing","HOLD"))))),null));
    final ObjectMapper json=new ObjectMapper();
    CreativeProposalDraft draft(CreativeProposalDraft.Adjustment... edits) {
        return new CreativeProposalDraft("detail","main","revision","A".repeat(43)+"=",placements,null,List.of(edits));
    }
    @Test void patchesOnlyExistingFieldAndExactRationalKeyAndPreservesSourceAndOrdering() {
        var original=json.valueToTree(steps);
        var result=draft(new CreativeProposalDraft.Adjustment("subject",CreativeProposalDraft.Field.POSITION_X_MICROS,null,520000),
                new CreativeProposalDraft.Adjustment("subject",CreativeProposalDraft.Field.MASK_FEATHER_KEY_MICROS,"74/58",210000)).resolve(steps,json);
        var expected=original.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)expected.at("/0/parameters")).put("positionXMicros",520000);
        ((com.fasterxml.jackson.databind.node.ObjectNode)expected.at("/1/parameters/channels/0/keys/1")).put("value",210000);
        assertEquals(expected,json.valueToTree(result.operations()));
        assertEquals(original,json.valueToTree(steps));
        assertEquals(List.of(500000,155000),result.changes().stream().map(CreativeProposalDraft.Delta::defaultValue).toList());
    }
    @Test void missingPlacementTimeOrDuplicatedFieldFailsWithoutChangingAnySourceStep() {
        var original=json.valueToTree(steps);
        var edit=new CreativeProposalDraft.Adjustment("subject",CreativeProposalDraft.Field.POSITION_X_MICROS,null,30000);
        assertThrows(IllegalArgumentException.class,()->draft(edit,edit).resolve(steps,json));
        assertThrows(IllegalArgumentException.class,()->draft(edit,new CreativeProposalDraft.Adjustment("another",edit.field(),null,0)).resolve(steps,json));
        assertThrows(IllegalArgumentException.class,()->draft(edit,new CreativeProposalDraft.Adjustment("subject",
                CreativeProposalDraft.Field.MASK_FEATHER_KEY_MICROS,"38/29",1)).resolve(steps,json));
        assertEquals(original,json.valueToTree(steps));
    }
    @Test void wireRejectsImplicitZeroRoundingAndUnknownFields() {
        for (String bad:List.of("","null","0.2","\"2\"")) {
            String fields=bad.isEmpty()?"":",\"value\":"+bad;
            assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode("{\"clipId\":\"subject\",\"field\":\"POSITION_X_MICROS\""+fields+"}",CreativeProposalDraft.Adjustment.class));
        }
        assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode("{\"clipId\":\"c\",\"field\":\"POSITION_X_MICROS\",\"value\":1,\"order\":0}",CreativeProposalDraft.Adjustment.class));
    }
    @Test void discoversExistingLocalFeatherBeforeItsFirstAdjustmentAndOnlyWritesRequestedFields() {
        var document=mock(TimelineDocument.class);
        var track=mock(TimelineTrack.class);
        var clip=mock(TimelineClip.class);
        when(document.getTracks()).thenReturn(List.of(track));
        when(track.type()).thenReturn(TrackType.VIDEO);
        when(track.clips()).thenReturn(List.of(clip));
        when(clip.getSourceKind()).thenReturn("MEDIA_STREAM");
        when(clip.getClipId()).thenReturn(TimelineClipId.of("subject"));
        when(clip.getArtifactId()).thenReturn("asset");
        when(clip.getContentDigest()).thenReturn("digest");
        when(clip.getMediaStreamId()).thenReturn("stream");
        when(clip.getStartTime()).thenReturn(MediaTime.parse("8/1"));
        when(clip.getTransform()).thenReturn(new VideoTransform(123,456,1000000,1000000,0,0,1000000,0,1000000,
                1000000,new VideoTransform.Pivot(500000,500000,false,false)));
        var curve=new CanonicalAutomationCurve("curve",PictureLayer.owner("subject"),"mask.v1.featherMicros",
                PictureChannel.VALUE_TYPE,"HOLD",List.of(
                new CanonicalAutomationKeyframe("a",MediaTime.ZERO,55000,"HOLD"),
                new CanonicalAutomationKeyframe("b",MediaTime.parse("37/29"),155000,"LINEAR")));
        when(document.getAutomations()).thenReturn(List.of(curve));
        var x=new CreativeProposalDraft.Adjustment("subject",CreativeProposalDraft.Field.POSITION_X_MICROS,null,520000);
        var first=draft(x);
        assertEquals(1,first.authoredValues(document,json,false).size());
        var options=first.resolve(first.authoredValues(document,json,true),json);
        assertEquals(2,options.operations().size());
        var keys=json.valueToTree(options.operations().getLast().parameters()).at("/channels/0/keys");
        assertEquals("37/29",keys.get(1).get("time").asText());
        var feather=new CreativeProposalDraft.Adjustment("subject",CreativeProposalDraft.Field.MASK_FEATHER_KEY_MICROS,"74/58",188000);
        var second=draft(feather);
        var preview=second.resolve(second.authoredValues(document,json,false),json);
        assertEquals(1,preview.operations().size());
        assertEquals(155000,preview.changes().getFirst().defaultValue().intValue());
        var changed=json.valueToTree(preview.operations().getFirst().parameters()).at("/channels/0/keys");
        assertEquals(keys.get(0),changed.get(0));
        assertEquals(188000,changed.get(1).get("value").intValue());
        assertEquals("HOLD",changed.get(0).get("easing").asText());
        assertEquals("LINEAR",changed.get(1).get("easing").asText());
        assertEquals(preview,second.resolve(second.authoredValues(document,json,false),json));
        assertEquals(155000,curve.keyframes().getLast().value());
        when(clip.getMediaStreamId()).thenReturn("other");
        assertThrows(IllegalArgumentException.class,()->second.authoredValues(document,json,true));
    }
}
