package com.example.platform.operation.application;

import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.semantics.effect.VideoTransform;

/** Applicability guard shared by the sample and versioned template planning. */
final class RoughCutSourceReel {
    static final int MAX_CLIPS = 195;

    private RoughCutSourceReel() {}

    static boolean isPlain(TimelineDocument document) {
        return AudioMix.EMPTY.equals(document.getAudioMix()) && document.getTransitions().isEmpty()
                && document.getTextElements().isEmpty() && document.getSemanticRelationships().isEmpty()
                && document.getAutomations().isEmpty()
                && document.getTracks().stream().flatMap(track -> track.clips().stream())
                        .allMatch(clip -> clip.getEffects().isEmpty() && VideoTransform.IDENTITY.equals(clip.getTransform()));
    }
}
