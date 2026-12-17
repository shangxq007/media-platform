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
    private final Pin one = new Pin(id,1,"a".repeat(64));
    private final Pin two = new Pin(id,2,one.contentDigest());

    @Test void contentIsNotIdentity() {
        var a = new ArticleRef(scope,new ArticleId(id),one);
        var b = new ArticleRef(scope,new ArticleId(id),two);
        var graph = new RevisionGraph<ArticleRef>(r -> r.equals(b) ? List.of(a) : List.of());
        assertNotEquals(a,b);
        assertTrue(graph.isAncestor(a,b));
        assertFalse(graph.isAncestor(b,a));
        assertEquals(Set.of(a),graph.bestBases(a,b));
        assertThrows(IllegalArgumentException.class, () -> new BoardRef(scope,new BoardId(UUID.randomUUID()),one));
        assertFalse(graph.isAncestor(new ArticleRef(new Scope(scope.tenant(),scope.workspace(),new Project("other")),new ArticleId(id),one),b));
    }

    @Test void rejectsMixedDecisionsAndRetainsAmbiguousBases() {
        assertThrows(IllegalArgumentException.class, () -> new RevisionDecision(Domain.BOARD,two,0,
                Action.LABELS,null,null,null,3,null));
        assertThrows(IllegalArgumentException.class, () -> new RevisionEdit("cut",1,id,"notes"));
        var graph = new RevisionGraph<Integer>(i -> i > 2 ? List.of(1,2) : List.of());
        assertEquals(Set.of(1,2),graph.bestBases(3,4));
        assertTrue(Arrays.stream(TimelineRevisionQueries.class.getMethods())
                .noneMatch(m -> m.getName().equals("updateAnnotation")));
    }

    @Test void scalarScopePreservesStoredKeysAndNestedDifferences() {
        assertEquals(ReviewedContent.fingerprint(Map.of("tenant","t","workspace","w","project","p")),
                ReviewedContent.fingerprint(scope));
        assertNotEquals(RevisionDesk.fields(Map.of("script","")),RevisionDesk.fields(Map.of()));
        assertNotEquals(RevisionDesk.fields(Map.of("camera",List.of(2))),RevisionDesk.fields(Map.of("camera",List.of(5))));
    }
}
