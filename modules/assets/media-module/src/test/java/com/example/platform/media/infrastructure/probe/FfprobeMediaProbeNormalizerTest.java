package com.example.platform.media.infrastructure.probe;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.media.domain.probe.MediaProbeObservation;
import com.example.platform.media.domain.probe.MediaProbeNormalizer;
import com.example.platform.media.domain.probe.NormalizedMediaProbe;
import com.example.platform.media.domain.stream.StreamKind;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * INGEST_NORMALIZATION_BOUNDARY_V1 tests: exact rational conversion, VFR
 * representation, sentinel rejection, stream identity, re-probe stability.
 */
class FfprobeMediaProbeNormalizerTest {

    private final MediaProbeNormalizer normalizer = new MediaProbeNormalizer();

    private static final String SAMPLE = """
            {"format":{"format_name":"mov,mp4,m4a,3gp,3g2,mj2","duration":"12.50"},
             "streams":[
               {"codec_type":"video","codec_name":"h264","width":1920,"height":1080,
                "r_frame_rate":"30000/1001","time_base":"1/12800","pix_fmt":"yuv420p",
                "avg_frame_rate":"30000/1001"},
               {"codec_type":"audio","codec_name":"aac","sample_rate":"48000",
                "time_base":"1/48000","channels":2,"channel_layout":"stereo","sample_fmt":"fltp"}
             ]}
            """;

    @Test
    void durationIsExactRationalOfObservationString() {
        NormalizedMediaProbe probe = normalizer.normalize(
                new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, List.of(), null),
                new ArtifactId("asset-1"));
        assertThat(probe.duration()).isNotNull();
        // 12.50 -> 1250/100 -> 25/2
        assertThat(probe.duration().ticks()).isEqualTo(25L);
        assertThat(probe.duration().timeScale()).isEqualTo(2L);
        assertThat(probe.artifactId()).isEqualTo(new ArtifactId("asset-1"));
    }

    @Test
    void frameRateIsExactRational() {
        NormalizedMediaProbe probe = normalizer.normalize(
                new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, List.of(), null),
                new ArtifactId("asset-1"));
        var video = probe.streams().stream()
                .filter(s -> s.kind() == StreamKind.VIDEO).findFirst().orElseThrow();
        // 30000/1001 preserved exactly; NOT coerced to double
        assertThat(video.nominalFrameRate().numerator().longValueExact()).isEqualTo(30000);
        assertThat(video.nominalFrameRate().denominator()).isEqualTo(1001);
        assertThat(video.timeBase().numerator()).isEqualTo(1);
        assertThat(video.timeBase().denominator()).isEqualTo(12800);
    }

    @Test
    void audioStreamDescriptionIsSourceLevel() {
        NormalizedMediaProbe probe = normalizer.normalize(
                new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, List.of(), null),
                new ArtifactId("asset-1"));
        var audio = probe.streams().stream()
                .filter(s -> s.kind() == StreamKind.AUDIO).findFirst().orElseThrow();
        assertThat(audio.audio().sampleRate()).isEqualTo(48000);
        assertThat(audio.audio().channels()).isEqualTo(2);
        assertThat(audio.audio().channelLayout()).isEqualTo("stereo");
    }

    @Test
    void streamIdsAreStableAndReProbeDoesNotChangeArtifactIdentity() {
        ArtifactId artifactId = new ArtifactId("asset-1");
        NormalizedMediaProbe first = normalizer.normalize(
                new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, List.of(), null), artifactId);
        NormalizedMediaProbe second = normalizer.normalize(
                new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, List.of(), null), artifactId);
        assertThat(second.artifactId()).isEqualTo(first.artifactId());
        assertThat(second.streams()).hasSize(first.streams().size());
        assertThat(second.streams().get(0).id()).isEqualTo(first.streams().get(0).id());
        // Stream identity is minted from the Artifact identity, not the retired MediaAsset identity.
        assertThat(first.streams().get(0).id().value()).isEqualTo("asset-1:s0");
        assertThat(first.streams().get(1).id().value()).isEqualTo("asset-1:s1");
    }

    @Test
    void vfrIsExplicitNotDoubleFps() {
        String vfrJson = """
                {"format":{"format_name":"mp4","duration":"5.00"},
                 "streams":[{"codec_type":"video","codec_name":"h264","width":640,"height":360,
                   "r_frame_rate":"0/0","avg_frame_rate":"0/0","time_base":"1/1000"}]}
                """;
        NormalizedMediaProbe probe = normalizer.normalize(
                new MediaProbeObservation("ffprobe", vfrJson, true, true, false, List.of(), null),
                new ArtifactId("asset-1"));
        var video = probe.streams().get(0);
        assertThat(video.isVfr()).isTrue();
        assertThat(probe.isVfr()).isTrue();
        assertThat(video.nominalFrameRate()).isNull(); // no fake nominal rate
    }

    @Test
    void onlyVideoContributesToTheAggregateMarkerAndSnapshotsCannotBeMutated() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var media = json.readTree(SAMPLE);
        var video = (com.fasterxml.jackson.databind.node.ObjectNode) media.at("/streams/0");
        var audio = (com.fasterxml.jackson.databind.node.ObjectNode) media.at("/streams/1");
        var id = new ArtifactId("mixed");
        video.put("index", 7);
        audio.put("index", 2).put("r_frame_rate", "0/0").put("avg_frame_rate", "0/0");
        var constant = normalizer.normalizeSource(media, id);
        assertThat(constant.isVfr()).isFalse();
        assertThat(constant.streams()).noneMatch(stream -> stream.isVfr());
        video.put("r_frame_rate", "0/0");
        assertThat(normalizer.normalizeSource(media, id).isVfr()).isFalse();
        video.put("avg_frame_rate", "0/0");
        var variable = normalizer.normalizeSource(media, id);
        assertThat(variable.isVfr()).isTrue();
        assertThat(variable.streams()).extracting(stream -> stream.isVfr()).containsExactly(true, false);
        ((com.fasterxml.jackson.databind.node.ArrayNode) media.get("streams")).remove(0);
        var sound = normalizer.normalizeSource(media, id);
        assertThat(sound.isVfr()).isFalse();
        assertThat(sound.streams().getFirst().nominalFrameRate()).isNull();
        assertThat(sound.streams().getFirst().audio().sampleRate()).isEqualTo(48000);
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> sound.streams().clear());
        var warnings = new java.util.ArrayList<>(List.of("retained"));
        var observation = new MediaProbeObservation("ffprobe", SAMPLE, true, true, false, warnings, null);
        warnings.clear();
        assertThat(observation.warnings()).containsExactly("retained");
        org.junit.jupiter.api.Assertions.assertThrows(UnsupportedOperationException.class,
                () -> observation.warnings().clear());
    }

    @Test
    void invalidObservationYieldsAbsentCanonicalFieldsNotSentinels() {
        NormalizedMediaProbe probe = normalizer.normalize(
                MediaProbeObservation.failed("ffprobe", "boom"), new ArtifactId("asset-1"));
        assertThat(probe.duration()).isNull();
        assertThat(probe.streams()).isEmpty();
        assertThat(probe.normalizeRequired()).isTrue();
    }

    @Test
    void rawPayloadIsOpaqueAndNotCanonical() {
        MediaProbeObservation observation = new MediaProbeObservation(
                "ffprobe", SAMPLE, true, true, false, List.of(), null);
        // raw payload is preserved as observation, never surfaced in normalized model
        NormalizedMediaProbe probe = normalizer.normalize(observation, new ArtifactId("asset-1"));
        assertThat(probe.container()).isEqualTo("mov,mp4,m4a,3gp,3g2,mj2");
        assertThat(probe.duration().ticks()).isEqualTo(25L);
    }

    @Test
    void exactArtifactStreamIndicesSurviveReorderingAndInvalidPinsFail() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var artifact = new ArtifactId("source-a");
        var media = json.readTree(SAMPLE);
        var video = (com.fasterxml.jackson.databind.node.ObjectNode) media.at("/streams/0");
        var audio = (com.fasterxml.jackson.databind.node.ObjectNode) media.at("/streams/1");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> normalizer.normalizeSource(media, artifact));
        video.put("index", 7);
        audio.put("index", 2);
        var facts = normalizer.normalizeSource(media, artifact);
        assertThat(facts.streams()).extracting(s -> s.id().value()).containsExactly("source-a:s7", "source-a:s2");
        audio.put("index", 7);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> normalizer.normalizeSource(media, artifact));
        audio.put("index", 2);
        var format = (com.fasterxml.jackson.databind.node.ObjectNode) media.path("format");
        for (String bad : List.of("-1.1", "9223372036854775808", "1e9")) {
            format.put("duration", bad);
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> normalizer.normalizeSource(media, artifact));
        }
    }

    @Test
    void rawObservationsCannotMixOrRepeatIndicesOrInventTimeBases() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var artifact = new ArtifactId("source-mixed");
        for (var malformed : List.of(
                SAMPLE.replace("{\"codec_type\":\"video\"", "{\"index\":1,\"codec_type\":\"video\""),
                SAMPLE.replace("{\"codec_type\":\"audio\"", "{\"index\":0,\"codec_type\":\"audio\""),
                SAMPLE.replace("{\"codec_type\"", "{\"index\":2,\"codec_type\""),
                SAMPLE.replace("{\"codec_type\"", "{\"index\":0.5,\"codec_type\""),
                SAMPLE.replace("\"time_base\":\"1/48000\",", ""),
                SAMPLE.replace("1/12800", "unknown"), SAMPLE.replace("1/12800", "1/0"))) {
            var observation = new MediaProbeObservation("ffprobe", malformed, true, true, false, List.of(), null);
            var result = normalizer.normalize(observation, artifact);
            assertThat(result.streams()).isEmpty();
            assertThat(result.duration()).isNull();
            assertThat(result.normalizeRequired()).isTrue();
        }
        var missing = json.readTree(SAMPLE);
        ((com.fasterxml.jackson.databind.node.ObjectNode) missing.at("/streams/0")).put("index", 0).remove("time_base");
        ((com.fasterxml.jackson.databind.node.ObjectNode) missing.at("/streams/1")).put("index", 1);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> normalizer.normalizeSource(missing, artifact));
    }
}
