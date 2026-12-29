package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;

import com.example.platform.operation.application.TimelineBatchCommand.Target;
import com.example.platform.operation.application.TimelineOperationStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ProposalTransportTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void workflowEdgesAndProposalPlacementsKeepDistinctWireTypes() {
        var models = io.swagger.v3.core.converter.ModelConverters.getInstance(true);
        var edge = models.readAll(com.example.platform.composition.domain.CompositionModels.TemplateWorkflow.class);
        var draft = models.readAll(CreativeProposalDraft.class);
        var wire = io.swagger.v3.core.util.Json31.mapper();
        var links = wire.valueToTree(edge);
        var pins = wire.valueToTree(draft);
        assertEquals("#/components/schemas/WorkflowStepBinding",
                links.at("/TemplateWorkflow/properties/bindings/items/$ref").stringValue());
        assertEquals("#/components/schemas/Binding",
                pins.at("/CreativeProposalDraft/properties/placements/items/$ref").stringValue());
        assertEquals(java.util.Set.of("fromStep", "fromOutput", "toStep", "toInput", "type"),
                edge.get("WorkflowStepBinding").getProperties().keySet());
        assertEquals(java.util.Set.of("slot", "clipId", "artifactId", "contentDigest", "streamId"),
                draft.get("Binding").getProperties().keySet());
    }

    @Test void shotLabelSaveDocumentsTheRequiredVersionAndRevisionPins() {
        var schemas = io.swagger.v3.core.converter.ModelConverters.getInstance(true)
                .readAll(com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Save.class);
        var save = schemas.get("Save");
        assertEquals(java.util.Set.of("saveId", "expectedVersion", "document"),
                java.util.Set.copyOf(save.getRequired()));
        assertEquals(BigDecimal.ZERO, ((io.swagger.v3.oas.models.media.Schema<?>)
                save.getProperties().get("expectedVersion")).getMinimum());
        assertEquals(java.util.Set.of("schemaVersion", "projectId", "baseRevisionId", "baseContentHash", "vocabulary", "shots"),
                java.util.Set.copyOf(schemas.get("Document").getRequired()));
        assertEquals(java.util.Set.of("trackId", "clipId", "label"),
                java.util.Set.copyOf(schemas.get("TimelineLabelShot").getRequired()));
    }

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
    @Test void unknownUsageIsNotZero() throws Exception {
        assertNull(LocalProposalInference.count(json.readTree("null")));
        assertNull(LocalProposalInference.count(json.readTree("-1")));
        assertEquals(0,LocalProposalInference.count(json.readTree("0")));
        assertEquals("{\"elapsedMillis\":2}",json.writeValueAsString(new ProposalConversation.Usage(2,null,null)));
    }
    @Test void modelNumbersMustBeGroundedInTheRequestedUnit() {
        var value=new BigDecimal("21.0");
        assertTrue(ProposalConversation.statedPercent("将末帧羽化调至21%", value, "最后羽化关键帧"));
        assertTrue(ProposalConversation.statedPercent("位置设为百分之21", value, "水平位置"));
        assertTrue(ProposalConversation.statedSplit("切分时间为 21 秒", value, 1));
        assertFalse(ProposalConversation.statedPercent("羽化设为21像素", value, "最后羽化关键帧"));
        assertFalse(ProposalConversation.statedSplit("切分 21%", value, 1));
        assertFalse(ProposalConversation.statedSplit("21 秒还是 22 秒", value, 1));
        assertFalse(ProposalConversation.statedPercent("移动 121%", value, "水平位置"));
    }
    @Test void matchTheOperatorAndTheSelectedFieldBeforeDrafting() {
        var n = new BigDecimal("21");
        for (String invalid : List.of("不要调整水平位置为21%", "水平位置设为21%或31%", "末帧羽化调至21%",
                "Set the horizontal position to 21 percent or leave it", "把水平位置调到-21%", "水平位置向右移动21%"))
            assertFalse(ProposalConversation.statedPercent(invalid,n,"水平位置"),invalid);
        assertTrue(ProposalConversation.statedPercent("请把水平位置调到 21.000％！",n,"水平位置"));
        assertTrue(ProposalConversation.statedPercent("Please set the first feather keyframe to 21%",n,"首个羽化关键帧"));
        assertFalse(ProposalConversation.statedPercent("首帧羽化改为21%",n,"最后羽化关键帧"));
        for (String text : List.of("请在 1.25 秒处切一刀","Cut the clip at 1.25 s","split at 1.25 秒"))
            assertTrue(ProposalConversation.statedSplit(text,new BigDecimal("1.25"),2));
    }
    @Test void sharedSecondsAreNotAnUnambiguousTime() {
        var point=new BigDecimal("1.50");
        for (String text:List.of("1 or 1.5 seconds","1 or 1.5 s","1.5 seconds or 1.75 seconds",
                "split between 1 and 1.5 seconds","在 1 到 1.5 秒之间切开","在 1 或 1.5 秒切开",
                "在 1.5 秒或 1 切开","第 1 个片段，在 1 或 1.5 秒切开","1.5%"))
            assertFalse(ProposalConversation.statedSplit(text, point, 1),text);
        for (String text:List.of("第 1 个片段，在 1.5 秒切开","Split clip 1 at 1.5 seconds","1.5 s"))
            assertTrue(ProposalConversation.statedSplit(text, point, 1),text);
        assertFalse(ProposalConversation.statedSplit("在 1.5 秒切开", BigDecimal.TWO, 1));
    }
    @Test void mixedDurationsDoNotAuthorizeTruncationOrChoice() {
        for (String text:List.of("一秒或1.5秒","半秒到1.5秒","one second or 1.5 seconds","1.5s or half a second"))
            assertFalse(ProposalConversation.statedSplit(text, new BigDecimal("1.5"), 1));
        assertFalse(ProposalConversation.statedSplit("在 1 秒半切开", BigDecimal.ONE, 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "在一和 1.5 秒之间选一个切点",
            "在零点五和 1.5 秒之间选一个切点",
            "在 1.5 秒或半处切开",
            "在一还是 1.5 秒处切开",
            "split between a quarter and 1.5 seconds",
            "在一分 1.5 秒处切开",
            "在一小时 1.5 秒处切开",
            "split at 1.5 seconds or a quarter",
            "在两分钟 1.5 秒处切开",
            "不要在 1.5 秒切开",
            "do not split at 1.5 seconds",
            "split at 1.5 seconds or later",
            "请在三分之一或 1.5 秒处切开。",
            "Please split at 1.5 seconds unless the clip is short."
    })
    void anIsolatedNumberCannotAuthorizeASplit(String text) {
        assertFalse(ProposalConversation.statedSplit(text, new BigDecimal("1.5"), 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "请在第 1 个片段的 1.5000000 秒处切开！",
            "Please split clip 1 at 1.50 s.",
            "在第 1 个片段，1.5 秒处切开",
            "1.5 seconds"
    })
    void aSingleAbsolutePointCanBeConfirmed(String text) {
        assertTrue(ProposalConversation.statedSplit(text, new BigDecimal("1.5"), 1));
    }

    @Test void anOrdinalMustMatchTheSelectedPlacement() {
        var seconds = BigDecimal.valueOf(3);
        for (String request : List.of("Split clip 2 at 3 seconds", "在第 2 个片段的 3 秒处切开")) {
            assertTrue(ProposalConversation.statedSplit(request, seconds, 2));
            assertFalse(ProposalConversation.statedSplit(request, seconds, 1));
        }
        assertFalse(ProposalConversation.statedSplit("split at 3 seconds",
                new BigDecimal("3.0000000000000001"), 2));
        assertFalse(ProposalConversation.statedSplit("split at " + "3".repeat(1190) + " s", seconds, 2));
    }

    @Test void onlyCreationDecodesAnOptionalCanonicalKey() {
        var type=CreativeProposalController.Create.class;
        assertNull(CreativeProposalDraft.decode("{}",type).key());
        var id=java.util.UUID.randomUUID();
        String field="\"requestId\":\""+id+"\"";
        assertEquals(id,CreativeProposalDraft.decode("{"+field+"}",type).key());
        assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode("{"+field+"}",CreativeProposalController.Save.class));
        for (String body:List.of("{"+field+","+field+"}","{\"requestId\":null}","{\"requestId\":\"1-2-3-4-5\"}","{\"extra\":1}"))
            assertThrows(IllegalArgumentException.class,()->CreativeProposalDraft.decode(body,type).key());
    }
}
