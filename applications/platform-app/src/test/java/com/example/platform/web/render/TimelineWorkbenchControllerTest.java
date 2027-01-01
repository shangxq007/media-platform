package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.example.platform.identity.api.authorization.AuthorizationDeniedException;
import com.example.platform.shared.authorization.AuthorizationDecision;
import com.example.platform.shared.authorization.CanonicalActor;
import org.springframework.web.server.ResponseStatusException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.platform.timeline.api.review.TimelineComments;
import com.example.platform.timeline.api.review.ReviewRecords;
import com.example.platform.timeline.api.review.TimelineReviews;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.app.TimelineRevisionDiffQuery;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TimelineWorkbenchControllerTest {

    private TimelineRevisionQueries revisions;
    private TimelineRevisionDiffQuery differences;
    private TimelineReviews reviewService;
    private TimelineComments comments;
    private TimelineProjectAuthorizationService authorization;
    private TimelineWorkbenchController controller;

    @BeforeEach
    void setUp() {
        TenantContext.set("tenant-a");
        revisions = mock(TimelineRevisionQueries.class);
        differences = mock(TimelineRevisionDiffQuery.class);
        reviewService = mock(TimelineReviews.class);
        comments = mock(TimelineComments.class);
        authorization = mock(TimelineProjectAuthorizationService.class);
        controller = new TimelineWorkbenchController(
                revisions,
                differences,
                reviewService,
                comments,
                authorization);
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private TimelineWorkbenchController scopedWorkbench() {
        var gate = new TimelineProjectAuthorizationService(request ->
                "project-a".equals(request.resource().projectId())
                        ? AuthorizationDecision.allow("TEST_ALLOW")
                        : AuthorizationDecision.deny("TEST_DENY", "TEST", "project not authorized"),
                () -> Optional.of(CanonicalActor.user("reader", "tenant-a", java.util.Set.of("VIEWER"), "test")));
        return new TimelineWorkbenchController(revisions, differences, reviewService, comments, gate);
    }

    @Test
    void projectReviewSummaryUsesAuthorizedOwnerOnly() {
        when(reviewService.summarizeProject("project-a", "tenant-a"))
                .thenReturn(new ReviewRecords.ProjectReviewSummary(0, 0, 0, 0, 0, 0));
        var summary = scopedWorkbench().reviewWorkspace("project-a", "timeline-a");
        assertEquals(new TimelineWorkbenchController.ReviewWsDto(0, 0, 0, 0, 0), summary);
        verify(reviewService).summarizeProject("project-a", "tenant-a");
        verifyNoInteractions(revisions, differences, comments);
        org.mockito.Mockito.verifyNoMoreInteractions(reviewService);
    }

    @Test
    void projectSummaryDeniesMissingAndForeignTenantBeforeAnyReads() {
        var workbench = scopedWorkbench();
        TenantContext.clear();
        assertThrows(ResponseStatusException.class,
                () -> workbench.reviewWorkspace("project-a", "timeline-a"));
        TenantContext.set("tenant-b");
        assertThrows(ResponseStatusException.class,
                () -> workbench.reviewWorkspace("project-a", "timeline-a"));
        verifyNoInteractions(revisions, differences, reviewService, comments);
    }

    @Test
    void foreignProjectDeniedBeforeEveryWorkbenchRead() {
        var workbench = scopedWorkbench();
        assertThrows(AuthorizationDeniedException.class, () -> workbench.workbench("other", "t"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.reviewWorkspace("other", "t"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.reviewDetail("other", "t", "r"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.diffPreview("other", "t", "a", "b"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.conflicts("other", "t", "a", "b", "c"));
        verifyNoInteractions(revisions, differences, reviewService, comments);
    }

    @Test
    void detailRejectsForeignProjectReviewBeforeCommentsOrThreadsDisclosure() {
        when(reviewService.getReview("project-a", "tenant-a", "review-b"))
                .thenReturn(Optional.empty());

        var response = controller.reviewDetail("project-a", "timeline-a", "review-b");

        assertEquals(404, response.getStatusCode().value());
        verify(authorization).requireRead("tenant-a", "project-a");
        verify(reviewService).getReview("project-a", "tenant-a", "review-b");
        verifyNoInteractions(comments);
        org.mockito.Mockito.verifyNoMoreInteractions(reviewService);
    }

    @Test
    void workspaceListsOnlyExplicitAuthorizedTenantAndProject() {
        when(revisions.listFacets("project-a", "tenant-a"))
                .thenReturn(new TimelineRevisionQueries.RevisionFacets(List.of(), List.of()));
        when(reviewService.summarizeProject("project-a", "tenant-a"))
                .thenReturn(new ReviewRecords.ProjectReviewSummary(23, 1, 1, 1, 27, 5));

        var response = controller.workbench("project-a", "timeline-a");

        assertEquals(200, response.getStatusCode().value());
        assertEquals(new TimelineWorkbenchController.WorkbenchDto("timeline-a", 0, 27, 5), response.getBody());
        verifyNoInteractions(comments);
        verify(authorization).requireRead("tenant-a", "project-a");
        verify(reviewService).summarizeProject("project-a", "tenant-a");
    }

    @Test
    void sidebarGroupsOnceAndKeepsEmptyThreadsAndUnthreadedCommentsSeparate() {
        var sidebar = new ReviewWorkspaceController(reviewService, comments,
                mock(com.example.platform.timeline.api.review.ReviewDecisions.class), authorization);
        var now = java.time.OffsetDateTime.parse("2026-01-01T12:00:00Z");
        when(reviewService.getReview("project-a", "tenant-a", "r")).thenReturn(Optional.of(
                new ReviewRecords.ReviewRow("r","project-a","tenant-a","rev","actor","title",null,"OPEN",now,now)));
        when(comments.listThreads("r")).thenReturn(List.of(
                new ReviewRecords.ThreadRow("x", "r", null, null, "OPEN", now),
                new ReviewRecords.ThreadRow("y", "r", null, null, "RESOLVED", now)));
        when(comments.listComments("r")).thenReturn(List.of(
                new ReviewRecords.CommentRow("1","r","x","rev",null,"actor","first",now,null,null,null),
                new ReviewRecords.CommentRow("2","r",null,"rev",null,"actor","standalone",now,null,null,null),
                new ReviewRecords.CommentRow("3","r","x","rev",null,"actor","last",now.plusDays(1),null,null,null)));
        assertEquals(List.of(
                new ReviewWorkspaceController.ReviewThreadDto("x", null, "OPEN", 2, now.plusDays(1).toString()),
                new ReviewWorkspaceController.ReviewThreadDto("y", null, "RESOLVED", 0, null)),
                sidebar.threads("project-a", "r"));
        verify(authorization).requireRead("tenant-a", "project-a");
        verify(comments).listThreads("r");
        verify(comments).listComments("r");
        org.mockito.Mockito.verifyNoMoreInteractions(comments);
    }
}
