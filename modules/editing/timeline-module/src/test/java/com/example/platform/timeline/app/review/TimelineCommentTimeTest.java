package com.example.platform.timeline.app.review;

import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.timeline.api.event.TimelineReviewCommentAddedEvent;
import com.example.platform.timeline.api.review.ReviewRecords.ReviewRow;
import com.example.platform.timeline.infrastructure.review.TimelineReviewRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TimelineCommentTimeTest {
    @Test void persistedInstantIsAlsoTheReturnedAndPublishedInstant() {
        var repository = mock(TimelineReviewRepository.class);
        var reviews = mock(TimelineReviewService.class);
        var auth = mock(ReviewAuthorization.class);
        var actor = mock(CanonicalActor.class);
        var events = mock(ReviewEventPublisher.class);
        when(actor.actorId()).thenReturn("writer");
        when(auth.require("project", true)).thenReturn(actor);
        when(reviews.requireReview("review", true)).thenReturn(
                new ReviewRow("review", "project", "tenant", "revision", "writer",
                        "Review", "", "OPEN", null, null));
        when(repository.targetType("review")).thenReturn("TIMELINE");
        var service = new TimelineCommentService(repository, reviews, auth, events, null);

        var saved = service.addComment("review", "revision", null, null, "writer", "text");
        var captured = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(repository).insertComment(eq(saved.commentId()), eq("review"), isNull(),
                eq("revision"), isNull(), eq("writer"), eq("text"), captured.capture());
        var stored = captured.getValue();
        assertEquals(ZoneOffset.UTC, stored.getOffset());
        assertEquals(0, stored.getNano() % 1_000);
        assertEquals(stored.toInstant(), saved.createdAt());
        var published = ArgumentCaptor.forClass(TimelineReviewCommentAddedEvent.class);
        verify(events).publish(published.capture());
        assertEquals(saved.commentId(), published.getValue().commentId());
        assertEquals(stored.toInstant(), published.getValue().occurredAt());
    }
}
