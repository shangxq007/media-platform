package com.example.platform.timeline;

import com.example.platform.timeline.app.TimelineRevisionQueryService;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.infrastructure.review.TimelineReviewRepository;
import com.example.platform.timeline.app.review.*;
import static org.mockito.Mockito.mock;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** Installs the real review collaborators without exposing their persistence classes. */
public final class ReviewTimelineFixture {
    private ReviewTimelineFixture() {}

    public static void install(AnnotationConfigApplicationContext context) {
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
}
