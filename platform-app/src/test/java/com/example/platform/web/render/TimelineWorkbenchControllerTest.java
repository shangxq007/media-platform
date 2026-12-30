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
import com.example.platform.timeline.api.review.ReviewQueries;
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
    private ReviewQueries reviews;
    private TimelineReviews reviewService;
    private TimelineComments comments;
    private TimelineProjectAuthorizationService authorization;
    private TimelineWorkbenchController controller;

    @BeforeEach
    void setUp() {
        TenantContext.set("tenant-a");
        revisions = mock(TimelineRevisionQueries.class);
        differences = mock(TimelineRevisionDiffQuery.class);
        reviews = mock(ReviewQueries.class);
        reviewService = mock(TimelineReviews.class);
        comments = mock(TimelineComments.class);
        authorization = mock(TimelineProjectAuthorizationService.class);
        controller = new TimelineWorkbenchController(
                revisions,
                differences,
                reviewService,
                reviews,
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
        return new TimelineWorkbenchController(revisions, differences, reviewService, reviews, comments, gate);
    }

    @Test
    void projectReviewSummaryUsesAuthorizedOwnerOnly() {
        var summary = scopedWorkbench().reviewWorkspace("project-a", "timeline-a");
        assertEquals(new TimelineWorkbenchController.ReviewWsDto(0, 0, 0, 0, 0), summary);
        verify(reviews).listOwnedByProject("project-a", "tenant-a", 20);
        verifyNoInteractions(revisions, differences, reviewService, comments);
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
        verifyNoInteractions(revisions, differences, reviews, reviewService, comments);
    }

    @Test
    void foreignProjectDeniedBeforeEveryWorkbenchRead() {
        var workbench = scopedWorkbench();
        assertThrows(AuthorizationDeniedException.class, () -> workbench.workbench("other", "t"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.reviewWorkspace("other", "t"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.reviewDetail("other", "t", "r"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.diffPreview("other", "t", "a", "b"));
        assertThrows(AuthorizationDeniedException.class, () -> workbench.conflicts("other", "t", "a", "b", "c"));
        verifyNoInteractions(revisions, differences, reviews, reviewService, comments);
    }

    @Test
    void detailRejectsForeignProjectReviewBeforeCommentsOrThreadsDisclosure() {
        when(reviews.findOwnedById("review-b", "project-a", "tenant-a"))
                .thenReturn(Optional.empty());

        var response = controller.reviewDetail("project-a", "timeline-a", "review-b");

        assertEquals(404, response.getStatusCode().value());
        verify(authorization).requireRead("tenant-a", "project-a");
        verify(reviews).findOwnedById("review-b", "project-a", "tenant-a");
        verifyNoInteractions(comments, reviewService);
        org.mockito.Mockito.verifyNoMoreInteractions(reviews);
    }

    @Test
    void workspaceListsOnlyExplicitAuthorizedTenantAndProject() {
        when(revisions.listFacets("project-a", "tenant-a"))
                .thenReturn(new TimelineRevisionQueries.RevisionFacets(List.of(), List.of()));
        when(reviews.listOwnedByProject("project-a", "tenant-a", 20)).thenReturn(List.of());

        var response = controller.workbench("project-a", "timeline-a");

        assertEquals(200, response.getStatusCode().value());
        verify(authorization).requireRead("tenant-a", "project-a");
        verify(reviews).listOwnedByProject("project-a", "tenant-a", 20);
    }
}
