package com.example.platform.creative;

import com.example.platform.creative.SemanticSourceSearch;

import com.example.platform.creative.LocalSemanticQueryRunner;

import com.example.platform.creative.SourceInterest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.times;

import com.example.platform.artifact.app.ArtifactProjectAuthorizationPort;
import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.creative.ReviewedContent;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class SemanticSourceSearchTest {
    private static SemanticSourceSearch.Frame frame(String id, double z) {
        var source = new SourceInterest.Source(id, "a".repeat(64), "video");
        return new SemanticSourceSearch.Frame(source, "0", "1/24", "0", "1/24", "0",
                0, "b".repeat(64), 0.22, z);
    }

    @Test
    void aReadMissNeverStartsEncodingAndRechecksProjectAccess() {
        var assets = mock(ArtifactProjectAuthorizationPort.class);
        var runner = mock(LocalSemanticQueryRunner.class);
        when(runner.cachedQuery("t","p","query")).thenReturn(SemanticSourceSearch.DynamicResult.unavailable());
        var search = new SemanticSourceSearch(assets, mock(ArtifactSourceFactsQuery.class), runner);
        assertEquals("UNANALYSED", search.search("t","p","query").availability());
        verify(runner).cachedQuery("t","p","query");
        verifyNoMoreInteractions(runner);
        verify(assets, times(2)).requireRead("t","p");
    }

    @Test
    void unavailableLeaderCannotPromoteRemainingCandidates() {
        var assets = mock(ArtifactProjectAuthorizationPort.class);
        var facts = mock(ArtifactSourceFactsQuery.class);
        var runner = mock(LocalSemanticQueryRunner.class);
        var peak = frame("leader", 3);
        var weak = frame("other", 0.2);
        when(runner.cachedQuery("t","p","query")).thenReturn(new SemanticSourceSearch.DynamicResult(
                "RELATIVE_PEAKS","multilingual-clip-cosine.v1","multilingual-clip.frames.v2",
                SemanticSourceSearch.POLICY, ReviewedContent.digest("query"), "c".repeat(64), "d".repeat(40),
                true,null,List.of(peak,weak)));
        var search = new SemanticSourceSearch(assets, facts, runner);
        assertEquals("SOURCE_UNAVAILABLE", search.search("t","p","query").availability());
        var available = Optional.of(mock(ArtifactSourceFacts.class));
        var digest = ContentDigest.sha256("a".repeat(64));
        when(facts.findForRepresentation("t","p",new ArtifactId("other"),digest)).thenReturn(available);
        var filtered = search.search("t","p","query");
        assertEquals("LOW_CONFIDENCE", filtered.availability());
        assertEquals("UNCALIBRATED", filtered.eventPresence());
        assertEquals(List.of(weak), filtered.matches());
        assertEquals("WEAK", weak.evidence());
        when(facts.findForRepresentation("t","p",new ArtifactId("leader"),digest)).thenReturn(available);
        var visible = search.search("t","p","query");
        assertEquals("RELATIVE_PEAKS",visible.availability());
        assertEquals("UNCALIBRATED",visible.eventPresence());
        assertEquals("RELATIVE_PEAK",visible.matches().getFirst().evidence());
    }
}
