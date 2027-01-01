package com.example.platform.operation.operation;

import com.example.platform.operation.operation.OperationDefinitionVersion;

/**
 * OPERATION_MODEL_FOUNDATION_V1 (OM5/OM6/OM7/OM8/OIR4): static code-owned typed
 * OperationDefinition. Each definition owns its target contract (kind +
 * cardinality), parameter contract, OperationDefinitionVersion and lifecycle.
 * No dynamic registry; no Map schema; no String action dispatch.
 */
@org.springframework.modulith.NamedInterface("operation")
public record OperationDefinition(
        OperationDefinitionId definitionId,
        OperationDefinitionVersion version,
        Lifecycle lifecycle,
        TargetKind targetKind,
        int minCardinality,
        int maxCardinality,
        Class<? extends OperationParameters> parameterType) {

    public enum Lifecycle {
        ACTIVE,
        RETIRED
    }

    public enum TargetKind {
        TIMELINE,
        CLIP_SCOPE,
        TRANSITION,
        GROUP,
        SYNC,
        AUDIO,
        TEXT,
        ALIGNMENT
    }

    public OperationDefinition {
        if (definitionId == null || version == null || lifecycle == null || targetKind == null
                || parameterType == null) {
            throw new IllegalArgumentException("definition fields required");
        }
        if (minCardinality < 1 || maxCardinality < minCardinality) {
            throw new IllegalArgumentException("invalid cardinality contract");
        }
    }

    /** Static code-owned V1 vocabulary (exactly 25, frozen). */
    @org.springframework.modulith.NamedInterface("operation")
    public static final class V1 {
        /** H7: first vertically complete real-media authoring operation. */
        public static final OperationDefinition ADD_MEDIA_CLIP = new OperationDefinition(
                OperationDefinitionId.of("timeline.media-clip.add"),
                OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.TIMELINE,
                1, 1, OperationParameters.AddMediaClipParameters.class);
        public static final OperationDefinition MOVE = def("timeline.move", 1, Integer.MAX_VALUE, OperationParameters.MoveParameters.class);
        public static final OperationDefinition DELETE = def("timeline.delete", 1, Integer.MAX_VALUE, OperationParameters.NoParameters.class);
        public static final OperationDefinition TRIM = def("timeline.trim", 1, 1, OperationParameters.TrimParameters.class);
        public static final OperationDefinition SET_TEMPORAL_RATE = def("timeline.temporal.set-rate", 1, Integer.MAX_VALUE, OperationParameters.SetTemporalRateParameters.class);
        public static final OperationDefinition SET_TEMPORAL_DIRECTION = def("timeline.temporal.set-direction", 1, Integer.MAX_VALUE, OperationParameters.SetTemporalDirectionParameters.class);
        public static final OperationDefinition FREEZE = def("timeline.temporal.freeze", 1, 1, OperationParameters.FreezeParameters.class);
        public static final OperationDefinition SET_AUDIO_GAIN = new OperationDefinition(OperationDefinitionId.of("audio.gain.set"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.AUDIO, 1, 1, OperationParameters.AudioGainParameters.class);
        public static final OperationDefinition SET_AUDIO_MUTE = new OperationDefinition(OperationDefinitionId.of("audio.mute.set"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.AUDIO, 1, 1, OperationParameters.AudioMuteParameters.class);
        public static final OperationDefinition SET_STEREO_BALANCE = new OperationDefinition(OperationDefinitionId.of("audio.balance.set"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.AUDIO, 1, 1, OperationParameters.StereoBalanceParameters.class);
        public static final OperationDefinition CREATE_GROUP = def("timeline.group.create", 2, Integer.MAX_VALUE, OperationParameters.CreateGroupParameters.class);
        public static final OperationDefinition UPDATE_GROUP_MEMBERSHIP = new OperationDefinition(OperationDefinitionId.of("timeline.group.update-members"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.GROUP, 1, 1, OperationParameters.UpdateGroupMembershipParameters.class);
        public static final OperationDefinition REMOVE_GROUP = new OperationDefinition(OperationDefinitionId.of("timeline.group.remove"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.GROUP, 1, 1, OperationParameters.NoParameters.class);
        public static final OperationDefinition CREATE_SYNC = new OperationDefinition(OperationDefinitionId.of("timeline.sync.create"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.SYNC, 1, 1, OperationParameters.CreateSyncParameters.class);
        public static final OperationDefinition UPDATE_SYNC_ANCHOR = new OperationDefinition(OperationDefinitionId.of("timeline.sync.update-anchor"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.SYNC, 1, 1, OperationParameters.UpdateSyncAnchorParameters.class);
        public static final OperationDefinition REMOVE_SYNC = new OperationDefinition(OperationDefinitionId.of("timeline.sync.remove"), OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.SYNC, 1, 1, OperationParameters.NoParameters.class);

        private static OperationDefinition def(String id, int min, int max, Class<? extends OperationParameters> param) {
            return new OperationDefinition(OperationDefinitionId.of(id), OperationDefinitionVersion.of(1, 0),
                    Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, min, max, param);
        }

        // ROADMAP_19 (C37/FTG19): nine typed Text operations (frozen set, no 10th).
        public static final OperationDefinition ADD_TEXT_ELEMENT = textDef("timeline.text.add", OperationParameters.AddTextElementParameters.class);
        public static final OperationDefinition REMOVE_TEXT_ELEMENT = textDef("timeline.text.remove", OperationParameters.RemoveTextElementParameters.class);
        public static final OperationDefinition REPLACE_TEXT_CONTENT = textDef("timeline.text.replace-content", OperationParameters.ReplaceTextContentParameters.class);
        public static final OperationDefinition SET_TEXT_STYLE_RANGE = textDef("timeline.text.set-style-range", OperationParameters.SetTextStyleRangeParameters.class);
        public static final OperationDefinition SET_PARAGRAPH_STYLE = textDef("timeline.text.set-paragraph-style", OperationParameters.SetParagraphStyleParameters.class);
        public static final OperationDefinition SET_FONT_SELECTION = textDef("timeline.text.set-font-selection", OperationParameters.SetFontSelectionParameters.class);
        public static final OperationDefinition SET_FONT_FALLBACK_POLICY = textDef("timeline.text.set-fallback-policy", OperationParameters.SetFontFallbackPolicyParameters.class);
        public static final OperationDefinition SET_VARIABLE_FONT_AXIS = textDef("timeline.text.set-variable-axis", OperationParameters.SetVariableFontAxisParameters.class);
        public static final OperationDefinition SET_TEXT_LAYOUT = textDef("timeline.text.set-layout", OperationParameters.SetTextLayoutParameters.class);

        private static OperationDefinition textDef(String id, Class<? extends OperationParameters> param) {
            return new OperationDefinition(OperationDefinitionId.of(id), OperationDefinitionVersion.of(1, 0),
                    Lifecycle.ACTIVE, TargetKind.TEXT, 1, 1, param);
        }

        public static final java.util.List<OperationDefinition> ALL = java.util.List.of(
                ADD_MEDIA_CLIP,
                MOVE, DELETE, TRIM, SET_TEMPORAL_RATE, SET_TEMPORAL_DIRECTION, FREEZE,
                SET_AUDIO_GAIN, SET_AUDIO_MUTE, SET_STEREO_BALANCE,
                CREATE_GROUP, UPDATE_GROUP_MEMBERSHIP, REMOVE_GROUP,
                CREATE_SYNC, UPDATE_SYNC_ANCHOR, REMOVE_SYNC,
                ADD_TEXT_ELEMENT, REMOVE_TEXT_ELEMENT, REPLACE_TEXT_CONTENT,
                SET_TEXT_STYLE_RANGE, SET_PARAGRAPH_STYLE, SET_FONT_SELECTION,
                SET_FONT_FALLBACK_POLICY, SET_VARIABLE_FONT_AXIS, SET_TEXT_LAYOUT);

        private V1() {
        }
    }

    /**
     * L5 lineage vocabulary (Operation V2, Gate 1 Design Freeze): V2 = V1 + added definitions.
     *
     * <p>{@code V1} is frozen and literally unchanged; the added definition carries per-definition
     * version {@code 1.0} (V2 is a vocabulary snapshot, NOT an "Operation 2.0").
     */
    @org.springframework.modulith.NamedInterface("operation")
    public static final class V2 {
        /** L5: creates one directional source-units -> derived-units alignment. */
        public static final OperationDefinition CREATE_ALIGNMENT = new OperationDefinition(
                OperationDefinitionId.of("timeline.alignment.create"),
                OperationDefinitionVersion.of(1, 0), Lifecycle.ACTIVE, TargetKind.ALIGNMENT,
                1, 1, OperationParameters.CreateAlignmentParameters.class);

        /** V1.ALL + added definitions (fresh, additive; V1.ALL is never mutated). */
        public static final java.util.List<OperationDefinition> ALL =
                java.util.List.copyOf(java.util.stream.Stream.concat(
                        V1.ALL.stream(), java.util.stream.Stream.of(CREATE_ALIGNMENT)).toList());

        private V2() {
        }
    }

    /** Additive initialization vocabulary; the frozen V1 and V2 sets remain unchanged. */
    @org.springframework.modulith.NamedInterface("operation")
    public static final class V3 {
        public static final OperationDefinition RESTORE_REVISION = new OperationDefinition(
                OperationDefinitionId.of("timeline.revision.restore"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.RestoreRevisionParameters.class);
        public static final OperationDefinition INITIALIZE_TIMELINE = new OperationDefinition(
                OperationDefinitionId.of("timeline.initialize"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1,
                OperationParameters.InitializeTimelineParameters.class);
        public static final OperationDefinition IMPORT_TIMELINE = new OperationDefinition(
                OperationDefinitionId.of("timeline.import"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1,
                OperationParameters.ImportTimelineParameters.class);
        public static final OperationDefinition ADD_TRACK = new OperationDefinition(
                OperationDefinitionId.of("timeline.track.add"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.AddTrackParameters.class);
        public static final OperationDefinition RELOCATE_CLIP = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.relocate"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.RelocateClipParameters.class);
        public static final OperationDefinition SET_COMPOSITION_ASPECT = new OperationDefinition(
                OperationDefinitionId.of("timeline.composition.aspect.set"), OperationDefinitionVersion.of(2, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.CompositionAspectParameters.class);
        public static final OperationDefinition SET_SUBTITLE_CUE = new OperationDefinition(
                OperationDefinitionId.of("timeline.subtitle.cue.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.SubtitleCueParameters.class);
        public static final OperationDefinition REMOVE_SUBTITLE_CUE = new OperationDefinition(
                OperationDefinitionId.of("timeline.subtitle.cue.remove"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.RemoveSubtitleCueParameters.class);
        public static final OperationDefinition SET_AUDIO_FADES = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.audio-fades.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.AudioFadeParameters.class);

        public static final OperationDefinition SET_GAIN_KEYS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.gain.keyframes.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.GainParameters.class);
        public static final OperationDefinition SET_PICTURE_CHANNELS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.picture-channels.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.PictureChannelsParameters.class);
        public static final OperationDefinition SET_SCALE_KEYS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.scale.keyframes.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.ScaleParameters.class);
        public static final OperationDefinition SET_POSITION_KEYS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.position.keyframes.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.PositionParameters.class);
        public static final OperationDefinition SET_OPACITY_KEYS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.opacity.keyframes.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.OpacityParameters.class);
        public static final OperationDefinition SET_VIDEO_TRANSFORM = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.transform.set"), OperationDefinitionVersion.of(2, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.VideoTransformParameters.class);
        public static final OperationDefinition SET_PICTURE_LAYER = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.picture-layer.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.PictureLayerParameters.class);
        public static final OperationDefinition SET_SOURCE_MASK = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.mask.set"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.SourceMaskParameters.class);
        public static final OperationDefinition SET_VIDEO_EFFECT = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.effect.set"), OperationDefinitionVersion.of(2, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.VideoEffectParameters.class);
        public static final OperationDefinition REMOVE_VIDEO_EFFECT = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.effect.remove"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.NoParameters.class);
        public static final OperationDefinition CREATE_AUDIO_CROSSFADE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.audio-crossfade.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.TransitionCreateParameters.class);
        public static final OperationDefinition UPDATE_AUDIO_CROSSFADE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.audio-crossfade.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionUpdateParameters.class);
        public static final OperationDefinition DELETE_AUDIO_CROSSFADE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.audio-crossfade.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-left-to-right.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.TransitionCreateParameters.class);
        public static final OperationDefinition UPDATE_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-left-to-right.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionUpdateParameters.class);
        public static final OperationDefinition DELETE_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-left-to-right.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_HORIZONTAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-wipe.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.HorizontalWipeCreateParameters.class);
        public static final OperationDefinition UPDATE_HORIZONTAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-wipe.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.HorizontalWipeUpdateParameters.class);
        public static final OperationDefinition DELETE_HORIZONTAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-wipe.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_VERTICAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-wipe.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.VerticalWipeCreateParameters.class);
        public static final OperationDefinition UPDATE_VERTICAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-wipe.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.VerticalWipeUpdateParameters.class);
        public static final OperationDefinition DELETE_VERTICAL_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-wipe.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_EASING_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-easing.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.EasingWipeCreateParameters.class);
        public static final OperationDefinition UPDATE_EASING_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-easing.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.EasingWipeUpdateParameters.class);
        public static final OperationDefinition DELETE_EASING_WIPE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.wipe-easing.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_HORIZONTAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-push.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.HorizontalPushCreateParameters.class);
        public static final OperationDefinition UPDATE_HORIZONTAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-push.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.HorizontalPushUpdateParameters.class);
        public static final OperationDefinition DELETE_HORIZONTAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.horizontal-push.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_VERTICAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-push.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.VerticalPushCreateParameters.class);
        public static final OperationDefinition UPDATE_VERTICAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-push.update"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.VerticalPushUpdateParameters.class);
        public static final OperationDefinition DELETE_VERTICAL_PUSH = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.vertical-push.delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);

        public static final OperationDefinition CREATE_CROSS_DISSOLVE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.cross-dissolve.create"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.TransitionCreateParameters.class);
        public static final OperationDefinition UPDATE_CROSS_DISSOLVE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.cross-dissolve.update"), OperationDefinitionVersion.of(2, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionUpdateParameters.class);
        public static final OperationDefinition DELETE_CROSS_DISSOLVE = new OperationDefinition(
                OperationDefinitionId.of("timeline.transition.cross-dissolve.delete"), OperationDefinitionVersion.of(2, 0),
                Lifecycle.ACTIVE, TargetKind.TRANSITION, 1, 1, OperationParameters.TransitionDeleteParameters.class);
        /** Paste is one typed, ordered operation in a confirmed Timeline Batch. */
        public static final OperationDefinition PASTE_CLIPS = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.paste"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.PasteClipsParameters.class);
        public static final OperationDefinition SLIDE_CLIP = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.slide"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.SlideParameters.class);
        public static final OperationDefinition REPLACE_PICTURE_SOURCE = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.picture-source.replace"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.ReplacePictureSourceParameters.class);
        public static final OperationDefinition REPLACE_SHOT_RENDITION = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.shot-rendition.replace"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.ReplaceShotRenditionParameters.class);
        public static final OperationDefinition REPLACE_VOICEOVER = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.voiceover.replace"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.ReplaceVoiceoverParameters.class);
        public static final OperationDefinition SLIP_CLIP = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.slip"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.SlipParameters.class);
        public static final OperationDefinition ROLL_CUT = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.roll"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.RollCutParameters.class);
        public static final OperationDefinition RIPPLE_INSERT = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.ripple-insert"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.TIMELINE, 1, 1, OperationParameters.PasteClipsParameters.class);
        public static final OperationDefinition RIPPLE_DELETE = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.ripple-delete"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1, OperationParameters.NoParameters.class);
        /** SPLIT: one clip -> two adjacent clips, no ripple/gap/overlap. */
        public static final OperationDefinition SPLIT_CLIP = new OperationDefinition(
                OperationDefinitionId.of("timeline.clip.split"), OperationDefinitionVersion.of(1, 0),
                Lifecycle.ACTIVE, TargetKind.CLIP_SCOPE, 1, 1,
                OperationParameters.SplitParameters.class);
        public static final java.util.List<OperationDefinition> ALL =
                java.util.stream.Stream.concat(V2.ALL.stream(),
                        java.util.stream.Stream.of(INITIALIZE_TIMELINE, IMPORT_TIMELINE, RESTORE_REVISION,
                                SPLIT_CLIP, PASTE_CLIPS, SLIDE_CLIP, SLIP_CLIP, REPLACE_VOICEOVER, REPLACE_SHOT_RENDITION, REPLACE_PICTURE_SOURCE, ROLL_CUT, RIPPLE_INSERT, RIPPLE_DELETE, ADD_TRACK, RELOCATE_CLIP, SET_COMPOSITION_ASPECT, SET_OPACITY_KEYS, SET_POSITION_KEYS, SET_SCALE_KEYS, SET_PICTURE_CHANNELS, SET_GAIN_KEYS, SET_AUDIO_FADES, SET_SUBTITLE_CUE, REMOVE_SUBTITLE_CUE, SET_VIDEO_TRANSFORM,
                                SET_SOURCE_MASK, SET_PICTURE_LAYER, SET_VIDEO_EFFECT, REMOVE_VIDEO_EFFECT, CREATE_CROSS_DISSOLVE,
                                UPDATE_CROSS_DISSOLVE, DELETE_CROSS_DISSOLVE, CREATE_WIPE, UPDATE_WIPE, DELETE_WIPE,
                                CREATE_HORIZONTAL_WIPE, UPDATE_HORIZONTAL_WIPE, DELETE_HORIZONTAL_WIPE,
                                CREATE_VERTICAL_WIPE, UPDATE_VERTICAL_WIPE, DELETE_VERTICAL_WIPE,
                                CREATE_EASING_WIPE, UPDATE_EASING_WIPE, DELETE_EASING_WIPE,
                                CREATE_HORIZONTAL_PUSH, UPDATE_HORIZONTAL_PUSH, DELETE_HORIZONTAL_PUSH, CREATE_VERTICAL_PUSH, UPDATE_VERTICAL_PUSH, DELETE_VERTICAL_PUSH, CREATE_AUDIO_CROSSFADE, UPDATE_AUDIO_CROSSFADE, DELETE_AUDIO_CROSSFADE)).toList();
        private V3() {}
    }
}
