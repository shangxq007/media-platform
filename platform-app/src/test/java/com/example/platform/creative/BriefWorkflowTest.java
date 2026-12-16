package com.example.platform.creative;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BriefWorkflowTest {
    @Test
    void rejectionNeverBecomesTheAcceptedBaseOrReissuesAnOldRefresh() {
        var draft = new BriefWorkflow.Draft("Edited", List.of("One", "Two"), "Concise", 1);
        var key = UUID.randomUUID();
        var selection = new BriefWorkflow.Selection(key, BriefWorkflow.Output.ARTICLE, 1, draft, false, 1, null);
        var accept = new BriefWorkflow.Decision(new BriefWorkflow.Choice(selection, UUID.randomUUID(),
                "first", BriefWorkflow.Verdict.ACCEPT), "author", null, null);
        var reject = new BriefWorkflow.Decision(new BriefWorkflow.Choice(selection, UUID.randomUUID(),
                "second", BriefWorkflow.Verdict.REJECT), "author", null, null);
        assertThat(BriefWorkflow.accepted(List.of(reject))).isEmpty();
        assertThat(BriefWorkflow.accepted(List.of(accept, reject))).contains(accept);
        var image = new IllustratedArticles.Image("photo", "1".repeat(64), 1);
        var doc = new IllustratedArticles.Document("Saved", List.of("One", "Three"), image);
        assertThat(BriefWorkflow.continueArticle(doc, draft))
                .isEqualTo(new BriefWorkflow.Draft("Saved", doc.paragraphs(), "Concise", null));
    }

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

    @Test
    void acceptsTheOwnersEntireTextRangeWithoutRelaxingShotsOrBriefs() {
        var lines = java.util.Collections.nCopies(100, "a".repeat(4000));
        var article = new BriefWorkflow.Draft("T".repeat(120), lines, null, null);
        assertThat(article.lines()).isEqualTo(lines);
        var single = new BriefWorkflow.Draft("T".repeat(101), List.of("a".repeat(401)), null, null);
        assertThat(single.lines()).hasSize(1);
        var key = UUID.randomUUID();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new BriefWorkflow.Selection(key, BriefWorkflow.Output.BOARD, 0, single, false, 0, null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new BriefWorkflow.Selection(key, BriefWorkflow.Output.BOARD, 0,
                        new BriefWorkflow.Draft("Title", List.of("a", "b".repeat(401)),null,null),false,0,null));
        for(var bad : List.of(List.<String>of(), List.of(" "), List.of("b".repeat(4001)), java.util.Collections.nCopies(101,"a")))
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                    new BriefWorkflow.Draft("Title",bad,null,null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new BriefWorkflow.Draft("t".repeat(121),lines,null,null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () ->
                new BriefWorkflow.Assignment(key,null,"Title",lines,null,null));
    }
}
