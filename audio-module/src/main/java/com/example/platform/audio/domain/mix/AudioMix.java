package com.example.platform.audio.domain.mix;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/**
 * AUDIO_V2 (A2/A7/A8): canonical audio mix state — the single Audio V2 mix
 * authority. A mix owns a master bus and an ordered list of typed audio routes
 * (clip → mix → master). Deterministic: route order is preserved (semantic),
 * every route references a distinct input (no duplicate input ids — a clip
 * contributes exactly once). No provider config, no FFmpeg syntax, no Media
 * source metadata.
 */
public record AudioMix(
        AudioMasterBus masterBus,
        List<AudioRoute> routes) {

    public static final AudioMix EMPTY = new AudioMix(AudioMasterBus.master(), List.of());

    public AudioMix {
        Objects.requireNonNull(masterBus, "masterBus");
        routes = routes == null ? List.of() : List.copyOf(routes);
        // Preserve first-occurrence diagnostic order even for overlapping duplicates.
        var counts = new LinkedHashMap<AudioMixInput, Integer>();
        for (var route : routes) counts.merge(route.input(), 1, Integer::sum);
        counts.forEach((key, count) -> {
            if (count > 1) throw new IllegalArgumentException("duplicate audio route input: " + key);
        });
    }

    public static AudioMix of(AudioMasterBus masterBus, List<AudioRoute> routes) {
        return new AudioMix(masterBus, routes);
    }

    public static AudioMix empty() {
        return EMPTY;
    }

    public AudioMix withRoutes(List<AudioRoute> newRoutes) {
        return new AudioMix(masterBus, newRoutes);
    }

    /**
     * Deterministic canonical representation (route order preserved; each route
     * toString is deterministic). Used for semantic content / hashing.
     */
    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("AudioMix{master=").append(masterBus).append(",routes=[");
        for (int i = 0; i < routes.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(routes.get(i));
        }
        return sb.append("]}").toString();
    }
}
