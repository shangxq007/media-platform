package com.example.platform.web.render;

import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.example.platform.operation.application.TimelineBatchCommand.Target;
import com.example.platform.operation.application.TimelineOperationStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CreativeProposalDraftTest {
    @Test void noOpReceiptAndUnboundStepHaveNullableFieldsInPublishedSchema() {
        io.swagger.v3.oas.models.media.Schema<?> commit = new io.swagger.v3.oas.models.media.ObjectSchema()
                .addProperty("newRevisionId", new io.swagger.v3.oas.models.media.StringSchema());
        io.swagger.v3.oas.models.media.Schema<?> step = new io.swagger.v3.oas.models.media.ObjectSchema()
                .addProperty("input", new io.swagger.v3.oas.models.media.Schema<>().$ref("#/components/schemas/SourceStreamInput"));
        var api = new io.swagger.v3.oas.models.OpenAPI().components(new io.swagger.v3.oas.models.Components()
                .addSchemas("BatchCommitResult", commit).addSchemas("BatchStepDescriptor", step));
        var customizer = new SemanticOpenApiConfiguration().nullableBatchResults();
        customizer.customise(api);
        customizer.customise(api);
        for (var field : List.of(commit.getProperties().get("newRevisionId"), step.getProperties().get("input"))) {
            assertEquals(2, field.getOneOf().size());
            assertEquals(java.util.Set.of("null"), ((io.swagger.v3.oas.models.media.Schema<?>) field.getOneOf().get(1)).getTypes());
        }
    }

    final Target target=new Target("subject",null,null,null,null);
    final CreativeProposalDraft.RecipeUse recipe=new CreativeProposalDraft.RecipeUse("recipe",1,"a".repeat(64),
            List.of(new Binding("detail","subject","asset","digest","stream")));
    final List<TimelineOperationStep> steps=List.of(
            new TimelineOperationStep("timeline.clip.transform.set","2.0",target,Map.of("positionXMicros",500000,"positionYMicros",550000),null),
            new TimelineOperationStep("timeline.clip.picture-channels.set","1.0",target,Map.of("channels",List.of(Map.of("property","MASK_FEATHER",
                    "keys",List.of(Map.of("time","0/1","value",55000,"easing","SMOOTHSTEP"),Map.of("time","37/29","value",155000,"easing","HOLD"))))),null));
    final ObjectMapper json=new ObjectMapper();
    CreativeProposalDraft draft(CreativeProposalDraft.Adjustment... edits) {
        return new CreativeProposalDraft("detail","main","revision","A".repeat(43)+"=",recipe,null,List.of(edits));
    }
    @Test void patchesOnlyExistingFieldAndExactRationalKeyAndPreservesRecipeAndOrdering() {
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
    @Test void localDecoderResolvesActionBeforeQuantityAcrossJvmRestarts() {
        var schema=json.valueToTree(LocalProposalInference.outputFormat(List.of("最后羽化关键帧","需要澄清","不支持")));
        assertEquals(List.of("操作","数值"),schema.path("properties").propertyStream().map(Map.Entry::getKey).toList());
    }
    @Test void modelNumbersMustBeGroundedInTheRequestedUnit() {
        var value=new java.math.BigDecimal("21.0");
        assertTrue(ProposalConversation.statedQuantity("将末帧羽化调至21%",value,false));
        assertTrue(ProposalConversation.statedQuantity("位置设为百分之21",value,false));
        assertTrue(ProposalConversation.statedQuantity("切分时间为 21 秒",value,true));
        assertFalse(ProposalConversation.statedQuantity("羽化设为21像素",value,false));
        assertFalse(ProposalConversation.statedQuantity("切分 21%",value,true));
        assertFalse(ProposalConversation.statedQuantity("移动 121%",value,false));
    }
    @Test void wireRejectsImplicitZeroRoundingAndUnknownFields() {
        for (String bad:List.of("","null","0.2","\"2\"")) {
            String fields=bad.isEmpty()?"":",\"value\":"+bad;
            assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode("{\"clipId\":\"subject\",\"field\":\"POSITION_X_MICROS\""+fields+"}",CreativeProposalDraft.Adjustment.class));
        }
        assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode("{\"clipId\":\"c\",\"field\":\"POSITION_X_MICROS\",\"value\":1,\"order\":0}",CreativeProposalDraft.Adjustment.class));
    }
}
