package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;

import com.example.platform.timeline.api.review.ReviewRecords;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.platform.timeline.api.review.TimelineComments;
import com.example.platform.timeline.api.review.ReviewQueries;
import com.example.platform.timeline.api.review.TimelineReviews;
import com.example.platform.timeline.api.review.ReviewDecisions;
import com.example.platform.timeline.diff.merge.EntityKind;
import com.example.platform.timeline.diff.merge.EntityRef;
import com.example.platform.timeline.diff.merge.TimelineComment;
import com.example.platform.timeline.diff.merge.ReviewDecision;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class TimelineReviewControllerTest {

    private TimelineReviews reviewService;
    private TimelineComments commentService;
    private ReviewDecisions decisionService;
    private TimelineReviewController controller;
    private TimelineProjectAuthorizationService projectAuthorization;

    @BeforeEach
    void setUp() {
        reviewService = mock(TimelineReviews.class);
        commentService = mock(TimelineComments.class);
        decisionService = mock(ReviewDecisions.class);
        projectAuthorization = mock(TimelineProjectAuthorizationService.class);
        var actor = com.example.platform.shared.authorization.CanonicalActor.user(
                "user_1", "tenant_1", Set.of(), "test");
        when(projectAuthorization.requireWrite(any(), any())).thenReturn(actor);
        when(projectAuthorization.requireRead(any(), any())).thenReturn(actor);
        OffsetDateTime now = OffsetDateTime.now();
        when(reviewService.getReview(anyString(), nullable(String.class), anyString())).thenReturn(Optional.of(
                new ReviewRecords.ReviewRow(
                        "rvw_1", "proj_1", "tenant_1", "trev_001", "user_1",
                        "Review Title", "Review Description", "OPEN", now, now)));
        controller = new TimelineReviewController(reviewService, commentService,
                decisionService, projectAuthorization);
    }

    @Test
    void shouldCreateReview() {
        var body = new TimelineReviewController.CreateReviewRequest(
                "trev_001", "Review Title", "Review Description");
        var review = com.example.platform.timeline.diff.merge.TimelineReview.create(
                "rvw_001", "proj_1", "tenant_1", "trev_001", "user_1", "Review Title", "Review Description");

        when(reviewService.createReview(any(), any(), any(), any(), any())).thenReturn(review);
        OffsetDateTime now = OffsetDateTime.now();
        var row = new ReviewRecords.ReviewRow(
                "rvw_001", "proj_1", "tenant_1", "trev_001", "user_1",
                "Review Title", "Review Description", "OPEN", now, now);
        when(reviewService.getReview("proj_1", null, "rvw_001")).thenReturn(Optional.of(row));

        ResponseEntity<TimelineReviewController.ReviewResponse> response =
                controller.createReview("proj_1", body);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals("rvw_001", response.getBody().reviewId());
    }

    @Test
    void frameCommentUsesAuthenticatedActorAndBindsTheExactAnchor() {
        var anchor = new com.example.platform.timeline.api.review.ReviewFrameAnchor(
                com.example.platform.timeline.api.review.ReviewFrameAnchor.Side.B, "alternate", "73/24");
        var request = UUID.randomUUID();
        var body = new TimelineReviewController.AddCommentRequest(null, "trev_001", null, null, "note", anchor, request);
        var comment = new ReviewRecords.CommentRow("comment", "rvw_1", null, "trev_001", null,
                "user_1", "note", OffsetDateTime.now(), anchor, ReviewRecords.FrameCommentStatus.OPEN, "0");
        when(commentService.addFrameComment("proj_1", null, "trev_001", "user_1", "note", anchor, request))
                .thenReturn(comment);
        var response = controller.addFrameComment("proj_1", body);
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        assertEquals(anchor, response.getBody().frameAnchor());
        assertEquals("trev_001", response.getBody().revisionId());
        assertEquals(ReviewRecords.FrameCommentStatus.OPEN, response.getBody().frameStatus());
        verify(projectAuthorization).requireWrite(null, "proj_1");
    }

    @Test
    void readsOneFrameCommentWithProjectReadAndNoCaching() {
        var anchor = new com.example.platform.timeline.api.review.ReviewFrameAnchor(
                com.example.platform.timeline.api.review.ReviewFrameAnchor.Side.B, "alternate", "73/24");
        var row = new ReviewRecords.CommentRow("comment", "rvw_1", "thread", "saved-revision", null,
                "user_1", "note", OffsetDateTime.now(), anchor, ReviewRecords.FrameCommentStatus.RESOLVED, "1");
        when(commentService.findFrameComment("proj_1", "comment")).thenReturn(Optional.of(row));
        var response = controller.getFrameComment("proj_1", "comment");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("no-store", response.getHeaders().getCacheControl());
        assertEquals("comment", response.getBody().commentId());
        assertEquals("saved-revision", response.getBody().revisionId());
        assertEquals(anchor, response.getBody().frameAnchor());
        assertEquals(ReviewRecords.FrameCommentStatus.RESOLVED, response.getBody().frameStatus());
        var calls = inOrder(projectAuthorization, commentService);
        calls.verify(projectAuthorization).requireRead(null, "proj_1");
        calls.verify(commentService).findFrameComment("proj_1", "comment");
        verifyNoMoreInteractions(projectAuthorization, commentService);
    }

    @Test
    void anUnavailableFrameLinkDoesNotReturnDetails() {
        when(commentService.findFrameComment("proj_1", "other")).thenReturn(Optional.empty());
        var missing = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.getFrameComment("proj_1", "other"));
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
        when(projectAuthorization.requireRead(null, "private")).thenThrow(
                new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN));
        var denied = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.getFrameComment("private", "comment"));
        assertEquals(HttpStatus.FORBIDDEN, denied.getStatusCode());
        verify(commentService, never()).findFrameComment("private", "comment");
    }

    @Test
    void frameActionsUseProjectWritePermissionAndTheCommentIdentity() {
        var status = ReviewRecords.FrameCommentStatus.RESOLVED;
        var anchor = new com.example.platform.timeline.api.review.ReviewFrameAnchor(
                com.example.platform.timeline.api.review.ReviewFrameAnchor.Side.B, "alternate", "73/24");
        var row = new ReviewRecords.CommentRow("comment", "rvw_1", "thread", "revision", null,
                "user_1", "note", OffsetDateTime.now(), anchor, status, "1");
        when(commentService.transitionFrameComment("proj_1", "comment", status, "0"))
                .thenReturn(Optional.of(new ReviewRecords.FrameCommentTransition(row, false)));
        var response = controller.resolveFrameComment("proj_1", "comment",
                new TimelineReviewController.FrameStatusRequest("0"));
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("comment", response.getBody().commentId());
        assertEquals(anchor, response.getBody().frameAnchor());
        assertEquals(status, response.getBody().frameStatus());
        assertEquals("1", response.getBody().frameStatusVersion());
        var calls = inOrder(projectAuthorization, commentService);
        calls.verify(projectAuthorization).requireWrite(null, "proj_1");
        calls.verify(commentService).transitionFrameComment("proj_1", "comment", status, "0");
    }

    @Test
    void staleFrameActionReturnsConflictWithCurrentComment() throws Exception {
        var open = ReviewRecords.FrameCommentStatus.OPEN;
        var anchor = new com.example.platform.timeline.api.review.ReviewFrameAnchor(
                com.example.platform.timeline.api.review.ReviewFrameAnchor.Side.B, "alternate", "73/24");
        var row = new ReviewRecords.CommentRow("comment", "rvw_1", "thread", "revision", null,
                "user_1", "note", OffsetDateTime.now(), anchor, open, "2");
        when(commentService.transitionFrameComment("proj_1", "comment", ReviewRecords.FrameCommentStatus.RESOLVED, "0"))
                .thenReturn(Optional.of(new ReviewRecords.FrameCommentTransition(row, true)));
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build();
        var route = "/api/render/projects/proj_1/timeline/reviews/comments/comment/resolve";
        var result = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(route)
                        .contentType("application/json").content("{\"expectedVersion\":\"0\"}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isConflict())
                .andReturn();
        var body = new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.getResponse().getContentAsString());
        assertEquals("OPEN", body.get("frameStatus").asText());
        assertEquals("2", body.get("frameStatusVersion").asText());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(route))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
    }

    @Test
    void deniedFrameActionDoesNotReachTheOwner() {
        when(projectAuthorization.requireWrite(null, "proj_1")).thenThrow(
                new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.reopenFrameComment("proj_1", "comment",
                        new TimelineReviewController.FrameStatusRequest("1")));
        verifyNoInteractions(commentService);
    }

    @Test
    void rejectsAnUnownedReviewBeforePostingAFrameComment() {
        var anchor = new com.example.platform.timeline.api.review.ReviewFrameAnchor(
                com.example.platform.timeline.api.review.ReviewFrameAnchor.Side.A, "main", "3/1");
        when(reviewService.getReview("proj_1", null, "missing")).thenReturn(Optional.empty());
        var body = new TimelineReviewController.AddCommentRequest(null, "trev_001", null, null, "note", anchor, UUID.randomUUID());
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.addComment("proj_1", "missing", body));
        verifyNoInteractions(commentService);
    }

    @Test
    void rejectsNegativeFrameAnchorAsABadRequestBeforePosting() throws Exception {
        org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller).build()
                .perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/render/projects/proj_1/timeline/reviews/comments")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("""
                                {"revisionId":"trev_001","content":"note",
                                 "requestId":"22222222-2222-4222-8222-222222222222",
                                 "frameAnchor":{"side":"B","branch":"alternate","position":"-1/24"}}
                                """))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isBadRequest());
        verifyNoInteractions(commentService);
    }

    @Test
    void shouldApproveReview() {
        ResponseEntity<Map<String, Object>> response =
                controller.approve("proj_1", "rvw_1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("APPROVED", response.getBody().get("status"));
    }

    @Test
    void shouldCheckMergeGuard() {
        when(reviewService.checkMergeGuard("rvw_1"))
                .thenReturn(new TimelineReviews.MergeGuardResult(false, "Review is OPEN"));

        ResponseEntity<Map<String, Object>> response =
                controller.checkMergeGuard("proj_1", "rvw_1");

        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals(false, response.getBody().get("canMerge"));
    }

    @Test
    void resolveRejectsThreadOutsideOwnedReviewBeforeMutation() {
        when(commentService.resolveThread("rvw_1", "thread_foreign")).thenReturn(false);

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.resolveThread("proj_1", "rvw_1", "thread_foreign"));

        verify(commentService).resolveThread("rvw_1", "thread_foreign");
        verifyNoMoreInteractions(commentService);
    }

    @Test
    void reopenRejectsThreadOutsideOwnedReviewBeforeMutation() {
        when(commentService.reopenThread("rvw_1", "thread_foreign")).thenReturn(false);

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> controller.reopenThread("proj_1", "rvw_1", "thread_foreign"));

        verify(commentService).reopenThread("rvw_1", "thread_foreign");
    }
}
