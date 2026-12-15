package com.example.platform.timeline.api.review;

import com.example.platform.timeline.app.TimelineRevisionQueryService;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.infrastructure.review.TimelineReviewRepository;
import com.example.platform.timeline.app.review.*;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import com.example.platform.timeline.TimelineEventBoundaryTest;
import com.example.platform.timeline.api.event.TimelineOutboxEvents;
import com.example.platform.outbox.app.*;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.List;

/** Installs the real review collaborators without exposing their persistence classes. */
public final class ReviewTimelineFixture {
    private ReviewTimelineFixture() {}

    public static void install(AnnotationConfigApplicationContext context) {
        context.registerBean(OutboxEventRouter.class,()->new OutboxEventRouter(List.of(new TimelineOutboxEvents())));
        context.registerBean(TimelineRevisionRepository.class);
        context.registerBean(TimelineSnapshotService.class);
        context.registerBean(TimelineRevisionQueryService.class, () -> new TimelineRevisionQueryService(
                context.getBean(TimelineRevisionRepository.class), context.getBean(TimelineSnapshotService.class),
                mock(com.example.platform.timeline.app.TimelineRevisionDiffService.class)));
        context.registerBean(TimelineReviewRepository.class);
        context.registerBean(ReviewAuthorization.class);
        context.registerBean(TimelineReviewQueries.class);
        context.registerBean(TimelineReviewService.class);
        context.registerBean(TimelineCommentService.class);
        context.registerBean(ReviewDecisionService.class);
        context.registerBean(ReviewEventPublisher.class);
    }

    public static List<String> retiredEvents() {
        return TimelineEventBoundaryTest.OLD;
    }

    public static String decisionId(Object payload) {
        return payload instanceof com.example.platform.timeline.api.event.TimelineReviewApprovedEvent x?x.decisionId():
      payload instanceof com.example.platform.timeline.api.event.TimelineReviewRejectedEvent x?x.decisionId():
      ((com.example.platform.timeline.api.event.TimelineReviewChangesRequestedEvent)payload).decisionId();
    }

    public static void rejectAppend(OutboxEventService outbox) {
        doThrow(new IllegalStateException("append failed")).when(outbox).append(any());
    }

    public static void rejectComment(OutboxEventService outbox) {
        doThrow(new IllegalStateException("comment append rejected")).when(outbox).append(argThat(a->a.type()==com.example.platform.timeline.api.event.TimelineOutboxEvents.REVIEW_COMMENTADDED));
    }

    public static void interruptAfterInsert(OutboxEventService outbox, JdbcTemplate jdbc,
            java.util.concurrent.atomic.AtomicReference<String> written) {
        doAnswer(call->{String event=(String)call.callRealMethod();written.set(event);
            assertEquals(1,jdbc.queryForObject("select count(*) from infrastructure.outbox_events where id=?",Integer.class,event));
            throw new IllegalStateException("after real event insert");}).when(outbox).append(any());
    }
}
