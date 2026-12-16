package com.example.platform.creative;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BriefWorkflowTest {
    @Test
    void createsOrderedCardsWithUsableDurationAndStableOccurrenceIdentity() {
        var mark = new SourceInterest.Mark(
                new SourceInterest.Source("video", "1".repeat(64), "stream"),
                "1/2", "5/2", SourceInterest.Decision.INTEREST, "Bay", "");
        var key = UUID.randomUUID();
        var stage = new BriefWorkflow.Stage("Shots", "default", "1", "Push");
        var proposal = new BriefWorkflow.Draft("Bay", List.of("A", "B"), null, null);
        var first = BriefWorkflow.storyboard(key, mark, proposal, stage);
        var next = BriefWorkflow.storyboard(key, mark,
                new BriefWorkflow.Draft("Bay", List.of("A", "C"), "Pan", null), stage);
        assertThat(first.cards()).extracting(StoryboardDraft.Card::plannedDuration).containsExactly("2/1", "2/1");
        assertThat(next.cards().getLast().id()).isEqualTo(first.cards().getLast().id());
        assertThat(next.shots().getLast().action()).isEqualTo("C");
        assertThat(next.shots().getLast().motion()).isEqualTo("Pan");
        assertThat(first.candidates().getFirst().occurrenceId()).isEqualTo(first.cards().getFirst().id());
    }
}
