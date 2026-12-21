package com.example.platform.web.render;

import com.example.platform.creative.CreativeProposalDraft;
import com.example.platform.creative.CreativeProposalDraft.*;
import com.example.platform.creative.CreativeProposalService;
import com.example.platform.creative.CreativeProposalService.*;
import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineOperationStep;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreativeProposalKeyTest {
    private final CreativeProposalService store = mock(CreativeProposalService.class);
    private final LocalProposalInference adapter = mock(LocalProposalInference.class);
    private final ProposalConversation service = new ProposalConversation(store, adapter, new ObjectMapper());
    private final UUID id = UUID.randomUUID();
    private final String hash = "A".repeat(43) + "=";
    private final Binding binding = new Binding("Subject", "first", "artifact", "a".repeat(64), "video");
    private final Target selected = new Target(binding, "0", "2");
    private final Adjustment x = new Adjustment("first", Field.POSITION_X_MICROS, null, 23000);

    private void setup(String fixture, String action, String value) {
        var times = fixture.equals("four") ? List.of("0/1","1/2","5/4","3/2") : List.of("0/1","1/2","3/2");
        var keys = times.stream().map(time -> Map.of("time",time,"value",10000*(times.indexOf(time)+1),"easing","LINEAR")).toList();
        var channel = Map.of("property","MASK_FEATHER","keys",keys);
        var target = new TimelineBatchCommand.Target("first",null,null,null,null);
        var transform = new TimelineOperationStep("timeline.clip.transform.set",target,Map.of());
        var channels = new TimelineOperationStep("timeline.clip.picture-channels.set",target,
                Map.of("channels",fixture.equals("duplicate") ? List.of(channel,channel) : List.of(channel)));
        var recipe = new RecipeUse("recipe",1,"a".repeat(64),List.of(binding));
        var draft = new CreativeProposalDraft("keys","main","r",hash,recipe,null,List.of(
                new Adjustment("first",Field.MASK_FEATHER_KEY_MICROS,"2/4",35000), x));
        when(store.discover("t","p")).thenReturn(new Discovery("p","r",hash,List.of(selected),List.of()));
        when(store.history("t","p",id)).thenReturn(List.of(new Version(id,1,null,"a",Origin.MANUAL,"digest",draft)));
        when(store.resolveForSuggestion("t","p",id,1)).thenReturn(new Resolved(List.of(transform,channels),List.of()));
        when(store.outcome("t","p",id)).thenReturn(new Outcome(id,1,false,null,null,null,null));
        when(adapter.infer(anyString(),anyList())).thenReturn(
                new LocalProposalInference.Answer(action,new BigDecimal(value),"digest",1,null,null));
    }

    private ProposalConversation.Suggestion suggest(String text, String clip) {
        return service.suggest("t","p",new ProposalConversation.Prompt(id,1,"r",clip,text));
    }

    @ParameterizedTest(name="{0}")
    @CsvFileSource(resources="/feather-keys.tsv",delimiter='\t',numLinesToSkip=1)
    void explicitKey(String caseId,String fixture,String text,String action,String value,String expected,String time,String micros) {
        setup(fixture,action,value);
        var answer = suggest(text,"first");
        assertEquals(expected,answer.status());
        if (expected.equals("CLARIFY")) {
            assertNull(answer.draft());
            return;
        }
        verify(adapter).infer(eq(text),argThat(options -> options.contains(action)));
        var replacement = new Adjustment("first",Field.MASK_FEATHER_KEY_MICROS,time,Integer.parseInt(micros));
        assertEquals(time.equals("1/2") ? List.of(replacement,x) :
                List.of(new Adjustment("first",Field.MASK_FEATHER_KEY_MICROS,"2/4",35000),x,replacement),
                answer.draft().adjustments());
    }

    @Test void ambiguousChannels() {
        setup("duplicate","第2个羽化关键帧","21");
        assertEquals("CLARIFY",suggest("第2个羽化关键帧调至21%","first").status());
    }

    @Test void changedSelectionAndDelayedRevision() {
        setup("three","第2个羽化关键帧","21");
        String text = "第2个羽化关键帧调至21%";
        assertEquals("CLARIFY",suggest(text,"second").status());
        assertEquals("CLARIFY",suggest("第"+"9".repeat(1100)+"个羽化关键帧调至21%","first").status());
        when(store.discover("t","p")).thenReturn(new Discovery("p","r",hash,List.of(selected),List.of()),
                new Discovery("p","new",hash,List.of(selected),List.of()));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->suggest(text,"first")).getStatusCode().value());
    }
}
