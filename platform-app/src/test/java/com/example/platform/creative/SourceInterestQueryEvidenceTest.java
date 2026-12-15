package com.example.platform.creative;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.creative.SemanticSourceSearch;

import com.example.platform.creative.LocalSemanticQueryRunner;

import com.example.platform.creative.SourceInterest;

import com.example.platform.creative.ProjectCreativeVersions;

import com.example.platform.artifact.contract.CreativeAsset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;

class SourceInterestQueryEvidenceTest {
    private static final String SOURCE_DIGEST="1".repeat(64);
    private static final String RGB_DIGEST="2".repeat(64);
    private static final String INDEX_DIGEST="3".repeat(64);
    private static final String QUERY_DIGEST=com.example.platform.creative.ReviewedContent.digest("held-out prompt");

    private static SourceInterest.Mark mark(double cosine) {
        var source=new SourceInterest.Source("artifact-1",SOURCE_DIGEST,"video-1");
        var query=new SourceInterest.QueryEvidence("held-out prompt",QUERY_DIGEST,INDEX_DIGEST,
                "multilingual-clip-cosine.v1","multilingual-clip.frames.v2","robust-z.v1",
                "58edf8cada9e398793dca955574a48cbb7f18be2",7,"18000","1/2","2/3",RGB_DIGEST,cosine,2.5);
        return new SourceInterest.Mark(source,"1/2","2/3",SourceInterest.Decision.INTEREST,
                "boat passage","reviewed frame",query);
    }

    private static SemanticSourceSearch.DynamicResult result(SourceInterest.Source source) {
        var frame=new SemanticSourceSearch.Frame(source,"1/2","2/3","18000","1/24","0/1",
                7,RGB_DIGEST,0.315,2.5);
        return new SemanticSourceSearch.DynamicResult("MATCHES","multilingual-clip-cosine.v1",
                "multilingual-clip.frames.v2","robust-z.v1",QUERY_DIGEST,INDEX_DIGEST,
                "58edf8cada9e398793dca955574a48cbb7f18be2",true,null,List.of(frame));
    }

    @Test
    void removingASavedMarkUsesTheExactVersionAndPreservesItsObservation() {
        var assets = mock(com.example.platform.artifact.app.ArtifactProjectAuthorizationPort.class);
        var access = mock(TimelineProjectAuthorizationService.class);
        var versions = mock(ProjectCreativeVersions.class);
        var prior = new CreativeAsset.Pin(java.util.UUID.randomUUID(), 2, SOURCE_DIGEST);
        var pinned = mark(0.315);
        var kind = ProjectCreativeVersions.Kind.SOURCE_MARK;
        when(versions.read("tenant", "project", kind, prior, SourceInterest.Mark.class)).thenReturn(pinned);
        new SourceInterest(versions, assets, null, access, null).remove("tenant", "project", prior);
        verify(access).requireWrite("tenant", "project");
        verify(assets).requireRead("tenant", "project");
        verify(versions).archive("tenant", "project", kind, prior, pinned.label(), pinned);
    }

    @Test
    void sourceMarkMustMatchTheCompletedCachedQueryAndImmutableIndex() {
        var queries=mock(LocalSemanticQueryRunner.class);
        var mark=mark(0.315);
        when(queries.cachedQuery("tenant-1","project-1","held-out prompt"))
                .thenReturn(result(mark.source()));
        var sourceInterest=new SourceInterest(null,null,null,null,queries);

        assertTrue(sourceInterest.verifiedQueryEvidence("tenant-1","project-1",mark));
        assertFalse(sourceInterest.verifiedQueryEvidence("tenant-1","project-1",mark(0.316)));
        var changedModel=new SourceInterest.Mark(mark.source(),mark.start(),mark.end(),mark.decision(),mark.label(),mark.notes(),
                new SourceInterest.QueryEvidence("held-out prompt",QUERY_DIGEST,INDEX_DIGEST,
                        "multilingual-clip-cosine.v1","multilingual-clip.frames.v2","robust-z.v1",
                        "0000000000000000000000000000000000000000",7,"18000","1/2","2/3",RGB_DIGEST,0.315,2.5));
        assertFalse(sourceInterest.verifiedQueryEvidence("tenant-1","project-1",changedModel));
        verify(queries,org.mockito.Mockito.times(3)).cachedQuery("tenant-1","project-1","held-out prompt");
    }

    @Test
    void aCacheMissOrDifferentIndexCannotAuthenticateClientEvidence() {
        var queries=mock(LocalSemanticQueryRunner.class);
        var mark=mark(0.315);
        var cached=result(mark.source());
        when(queries.cachedQuery("tenant-1","project-1","held-out prompt"))
                .thenReturn(new SemanticSourceSearch.DynamicResult(cached.availability(),cached.method(),
                        cached.indexVersion(),cached.decisionPolicy(),cached.queryDigest(),"4".repeat(64),
                        cached.textModelRevision(),false,null,cached.matches()));
        var sourceInterest=new SourceInterest(null,null,null,null,queries);

        assertFalse(sourceInterest.verifiedQueryEvidence("tenant-1","project-1",mark));
    }

    @Test
    void aReviewedSourceWindowMayContainTheExactSemanticObservation() {
        var source=new SourceInterest.Source("artifact-1",SOURCE_DIGEST,"video-1");
        var frame=mark(0.315).queryEvidence();
        var window=new SourceInterest.Mark(source,"1/4","1/1",SourceInterest.Decision.INTEREST,
                "boat passage","one half second context around the observed frame",frame);
        var queries=mock(LocalSemanticQueryRunner.class);
        when(queries.cachedQuery("tenant-1","project-1","held-out prompt")).thenReturn(result(source));
        assertTrue(new SourceInterest(null,null,null,null,queries).verifiedQueryEvidence("tenant-1","project-1",window));
        assertThrows(IllegalArgumentException.class,()->new SourceInterest.Mark(source,"0","1/4",
                SourceInterest.Decision.INTEREST,"outside frame","does not contain the observation",frame));
    }
}
