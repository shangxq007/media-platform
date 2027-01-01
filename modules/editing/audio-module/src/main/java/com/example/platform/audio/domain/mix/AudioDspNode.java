package com.example.platform.audio.domain.mix;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * AUDIO_V2 (A9/A16): bounded canonical DSP node.
 *
 * <p>Expresses WHAT processing is requested, provider-neutral. Never holds
 * FFmpeg filter strings or provider syntax. The bounded catalog for this
 * milestone: GAIN, EQ, COMPRESSOR, LIMITER (per frozen contract; broader DAW
 * plugin ecosystems are out of scope).
 */
public record AudioDspNode(
        DspNodeType type,
        List<AudioDspParam> params) {

    public AudioDspNode {
        Objects.requireNonNull(type, "type");
        params = params == null ? List.of() : List.copyOf(params);
        // Preserve first-occurrence diagnostic order even for overlapping duplicates.
        var counts = new LinkedHashMap<String, Integer>();
        for (var param : params) counts.merge(param.name(), 1, Integer::sum);
        counts.forEach((key, count) -> {
            if (count > 1) throw new IllegalArgumentException("duplicate DSP param name: " + key);
        });
    }

    public static AudioDspNode of(DspNodeType type, AudioDspParam... params) {
        return new AudioDspNode(type, List.of(params));
    }

    public enum DspNodeType {
        GAIN,
        EQ,
        COMPRESSOR,
        LIMITER
    }

    /**
     * Deterministic canonical representation: {@code type:name=value,...}.
     */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder(type.name());
        for (AudioDspParam p : params) {
            sb.append(':').append(p.name()).append('=').append(p.value());
        }
        return sb.toString();
    }
}
