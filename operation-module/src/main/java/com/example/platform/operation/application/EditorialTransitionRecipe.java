package com.example.platform.operation.application;

import com.example.platform.operation.application.EditorialTemplatePlanner.Basis;
import com.example.platform.operation.application.EditorialTemplatePlanner.Definition;
import com.example.platform.operation.application.EditorialTemplatePlanner.CutDecision;
import com.example.platform.operation.application.EditorialTemplatePlanner.Plan;
import com.example.platform.operation.application.EditorialTemplatePlanner.Selection;
import com.example.platform.operation.application.EditorialTemplatePlanner.Transition;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.shotlabels.EditorialVocabulary;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Selects proposals on existing boundaries. Does not replace clips or authored transitions. */
final class EditorialTransitionRecipe {
    private EditorialTransitionRecipe() {}

    static void validate(Definition template, Set<String> roles) {
        var policy = template.transitionPolicy();
        if (template.reel() != null || template.cuts() == null || template.cuts().isEmpty()
                || template.cuts().size() > OperationBatchRequest.MAX_STEPS || policy == null
                || !EditorialVocabulary.symbol(policy.id()) || policy.version() < 1 || policy.rules() == null
                || policy.rules().size() > OperationBatchRequest.MAX_STEPS) {
            throw new IllegalArgumentException("An existing-cut template needs cuts and a bounded transition policy version.");
        }
        var cuts = new HashSet<EditorialTemplatePlanner.Cut>();
        for (var cut : template.cuts()) {
            if (cut == null || !roles.contains(cut.from()) || !roles.contains(cut.to())
                    || cut.from().equals(cut.to()) || !cuts.add(cut)) throw new IllegalArgumentException("Invalid template cut roles.");
        }
        for (var rule : policy.rules()) {
            if (rule == null || (rule.from() != null && !template.vocabulary().contains(rule.from()))
                    || !template.vocabulary().contains(rule.to()) || !EditorialVocabulary.symbol(rule.code())
                    || rule.reason() == null || rule.reason().isBlank() || rule.reason().length() > 280) {
                throw new IllegalArgumentException("Invalid transition rule or vocabulary role.");
            }
            transitionStep(rule.transition(), "outgoing", "incoming", "transition");
        }
    }

    static Plan plan(TimelineDocument timeline, Definition template, Basis basis, Selection selection) {
        var decisions = new ArrayList<CutDecision>();
        var operations = new ArrayList<TimelineOperationStep>();
        for (var cut : template.cuts()) {
            var left = selection.selected().get(cut.from());
            var right = selection.selected().get(cut.to());
            if (left == null || right == null) {
                decisions.add(new CutDecision(cut.from(), cut.to(), null, null, null, null, "UNBOUND", "Resolve both roles to review this cut.", null));
                continue;
            }
            var at = left.clip().getEndTime();
            var leftId = left.ref().clipId();
            var rightId = right.ref().clipId();
            String reason;
            String outcome = "KEEP_HARD_CUT";
            Transition transition = null;
            if (!left.trackId().equals(right.trackId()) || !at.equals(right.clip().getStartTime())
                    || !unitForward(left.clip()) || !unitForward(right.clip())
                    || !adjacent(timeline, left.trackId(), left.clip(), right.clip())) {
                outcome = "NOT_A_SHARED_CUT";
                reason = "The selected shots do not share a supported cut on one track.";
            } else if (timeline.getTransitions().stream().anyMatch(t -> "VIDEO".equals(t.mediaType())
                    && leftId.equals(t.outgoingClipId()) && rightId.equals(t.incomingClipId()))) {
                outcome = "KEEP_TRANSITION";
                reason = "Keep the transition already authored at this cut.";
            } else {
                var rule = template.transitionPolicy().rules().stream().filter(r -> r.to().equals(cut.to())
                        && (r.from() == null ? !cut.from().equals(cut.to()) : r.from().equals(cut.from()))).findFirst().orElse(null);
                if (rule == null) {
                    reason = "The transition policy keeps this hard cut.";
                } else if (timeline.getTextElements().stream().anyMatch(t -> t.subtitleCue() != null
                        && fontTime(t.start()).compareTo(at) < 0 && at.compareTo(fontTime(t.start()).add(fontTime(t.duration()))) < 0)) {
                    reason = "Keep the hard cut because an active subtitle continues across this boundary.";
                } else if (right.clip().getEndTime().subtract(right.clip().getStartTime())
                        .compareTo(EditorialTemplatePlanner.positiveTime(rule.transition().duration())) < 0) {
                    reason = "Keep the hard cut because the incoming shot is shorter than the transition.";
                } else {
                    transition = rule.transition();
                    reason = rule.reason();
                    outcome = "SUGGEST";
                    var id = UUID.nameUUIDFromBytes(String.join("\n", basis.baseRevisionId(), basis.templateDigest(),
                            left.trackId(), leftId, rightId).getBytes(StandardCharsets.UTF_8)).toString();
                    operations.add(transitionStep(transition, leftId, rightId, id));
                }
            }
            decisions.add(new CutDecision(cut.from(), cut.to(), left.trackId(), leftId, rightId, at.toString(), outcome, reason, transition));
        }
        return new Plan(basis, selection.roles(), List.of(), List.copyOf(decisions), null, null, null,
                List.copyOf(operations), selection.issues(), List.of());
    }

    private static TimelineOperationStep transitionStep(Transition transition, String outgoing, String incoming, String id) {
        if (transition == null || transition.definitionId() == null || !transition.definitionId().startsWith("video.")) {
            throw new IllegalArgumentException("A registered video transition recipe is required.");
        }
        var operationId = "timeline.transition." + transition.definitionId().substring("video.".length()) + ".create";
        var operation = OperationDefinition.V3.ALL.stream().filter(def -> def.definitionId().value().equals(operationId))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Unsupported video transition definition."));
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("transitionId", id);
        parameters.put("incomingClipId", incoming);
        parameters.put("duration", EditorialTemplatePlanner.positiveTime(transition.duration()).toString());
        if (transition.direction() != null) parameters.put("direction", transition.direction());
        if (transition.curve() != null) parameters.put("curve", transition.curve());
        var step = EditorialTemplatePlanner.step(operationId, new TimelineBatchCommand.Target(outgoing, null, null, null, null), parameters);
        TimelineOperationWireContract.validate(operation, step, parameters);
        return step;
    }

    private static boolean adjacent(TimelineDocument timeline, String trackId, TimelineClip left, TimelineClip right) {
        var clips = timeline.getTracks().stream().filter(track -> track.trackId().equals(trackId)).findFirst().orElseThrow()
                .clips().stream().sorted(Comparator.comparing(TimelineClip::getStartTime)).toList();
        int found = clips.indexOf(left);
        return found >= 0 && found + 1 < clips.size() && clips.get(found + 1).equals(right);
    }
    private static boolean unitForward(TimelineClip clip) {
        return ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping());
    }
    private static MediaTime fontTime(com.example.platform.fonttext.typography.FontRational time) {
        return MediaTime.ofRational(time.numerator().longValueExact(), time.denominator().longValueExact());
    }
}
