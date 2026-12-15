package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;

import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.example.platform.operation.application.TimelineBatchCommand.Target;
import com.example.platform.operation.application.TimelineOperationStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProposalTransportTest {
    final ObjectMapper json=new ObjectMapper();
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
}
