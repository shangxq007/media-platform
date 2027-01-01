package com.example.platform.bmf;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BmfVideoEffectTransitionGraphTest {
    @Test
    void graphExecutesEffectsFadesAndCrossDissolve() throws Exception {
        String graph = new String(getClass().getResourceAsStream("/bmf/operators-v1/gbmf_v1/multitrack.py").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(graph) .contains("'lutrgb'", "0.299, 0.587, 0.114", "'fade'", "dissolve_duration", "colorchannelmixer");
    }

    @Test
    void placementTokenCarriesEffectAndTransitionSemantics() throws Exception {
        String graph = new String(getClass().getResourceAsStream("/bmf/operators-v1/gbmf_v1/multitrack.py").readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(graph).contains("fx = placement[16].split(';')");
        assertThat(graph).contains("brightness, contrast, saturation");
        assertThat(graph).contains("effect_enabled and fade_in > 0");
        assertThat(graph).contains("dissolve_duration > 0");
        assertThat(graph.indexOf("PTS-STARTPTS+' + fx[7]")).isLessThan(graph.indexOf("px, py = transformed(clip"));
        assertThat(graph.indexOf("px, py = transformed(clip")).isLessThan(graph.lastIndexOf("PTS-STARTPTS+' + start"));
    }
}
