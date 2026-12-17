package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset.Pin;
import com.example.platform.creative.RevisionDesk.*;
import com.example.platform.timeline.api.revision.RevisionGraph;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RevisionDeskTest {
    private final UUID id = UUID.randomUUID();
    private final Scope scope = new Scope(new Tenant("t"),new Workspace("w"),new Project("p"));
    private final ArticlePin one = new ArticlePin(id,1,"a".repeat(64));
    private final ArticlePin two = new ArticlePin(id,2,one.contentDigest());

    @Test void contentIsNotIdentity() {
        var a = new ArticleRef(scope,new ArticleId(id),one);
        var b = new ArticleRef(scope,new ArticleId(id),two);
        var graph = new RevisionGraph<ArticleRef>(r -> r.equals(b) ? List.of(a) : List.of());
        assertNotEquals(a,b);
        assertTrue(graph.isAncestor(a,b));
        assertFalse(graph.isAncestor(b,a));
        assertEquals(Set.of(a),graph.bestBases(a,b));
        assertThrows(IllegalArgumentException.class, () -> new BoardRef(scope,new BoardId(UUID.randomUUID()),new BoardPin(id,1,one.contentDigest())));
        assertFalse(graph.isAncestor(new ArticleRef(new Scope(scope.tenant(),scope.workspace(),new Project("other")),new ArticleId(id),one),b));
    }

    @Test void rejectsMixedDecisionsAndRetainsAmbiguousBases() {
        assertThrows(IllegalArgumentException.class, () -> new BoardDecision(Domain.BOARD,new BoardPin(id,2,two.contentDigest()),0,
                Action.LABELS,null,null,null,3,null));
        assertThrows(IllegalArgumentException.class, () -> new RevisionEdit("cut",1,id,"notes"));
        var graph = new RevisionGraph<Integer>(i -> i > 2 ? List.of(1,2) : List.of());
        assertEquals(Set.of(1,2),graph.bestBases(3,4));
        assertTrue(Arrays.stream(TimelineRevisionQueries.class.getMethods())
                .noneMatch(m -> m.getName().equals("updateAnnotation")));
    }

    @Test void persistedIntentKeepsItsDomainAndRejectsMixedCommands() throws Exception {
        var command = new ArticleDecision(Domain.ARTICLE,two,0,Action.RESTORE,one,null,null,null,null);
        var stored = new RevisionRecord(id,command,new Pin(id,3,one.contentDigest()));
        assertEquals(stored,ReviewedContent.decode(ReviewedContent.value(stored),RevisionRecord.class));
        assertThrows(IllegalArgumentException.class, () -> new ArticleDecision(Domain.ARTICLE,two,0,Action.CONNECT,
                null,null,null,null,new SourceChoice(one,0,id,Resolution.REPLACE)));
        assertThrows(IllegalArgumentException.class, () -> new ArticleDecision(Domain.ARTICLE,two,null,Action.RESTORE,
                one,null,null,null,null));
    }

    @Test void scalarScopePreservesStoredKeysAndNestedDifferences() {
        assertEquals(ReviewedContent.fingerprint(Map.of("tenant","t","workspace","w","project","p")),
                ReviewedContent.fingerprint(scope));
        assertNotEquals(RevisionDesk.fields(Map.of("script","")),RevisionDesk.fields(Map.of()));
        assertNotEquals(RevisionDesk.fields(Map.of("camera",List.of(2))),RevisionDesk.fields(Map.of("camera",List.of(5))));
    }

    @Test void resolutionRequiresExactlyOneTerminalFact() {
        var intent = new ArticleDecision(Domain.ARTICLE,two,0,Action.RESTORE,one,null,null,null,null);
        var receipt = new RevisionRecord(id,intent,new Pin(id,3,one.contentDigest()));
        assertTrue(new OperationResolution(true,null).closed());
        assertEquals(receipt,new OperationResolution(false,receipt).receipt());
        assertThrows(IllegalArgumentException.class, () -> new OperationResolution(false,null));
        assertThrows(IllegalArgumentException.class, () -> new OperationResolution(true,receipt));
    }

    @Test void editsCountUnicodeCodePointsAndPreserveSpelling() {
        String name = "中🌱é".repeat(20), text = "🌱".repeat(4000);
        for (UUID card : Arrays.asList(null,id)) {
            Integer paragraph = card == null ? 0 : null;
            var edit = new RevisionEdit(name,paragraph,card,text);
            assertEquals(name,edit.name());
            assertEquals(text,edit.text());
            assertThrows(IllegalArgumentException.class, () -> new RevisionEdit(name+"a",paragraph,card,text));
            assertThrows(IllegalArgumentException.class, () -> new RevisionEdit(name,paragraph,card,text+"a"));
            assertThrows(IllegalArgumentException.class, () -> new RevisionEdit("　 ",paragraph,card,text));
        }
        IllustratedArticles.Document.validateText(name,List.of(text));
    }
}
