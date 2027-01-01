package com.example.platform.config.artifact;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.config.media.SourcePlaybackClock;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class DecodedSourceCoverageTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void audioUsesPresentedSamplesNotStretchedPacketDurationOrAudioEnergy() throws Exception {
        var stream = JSON.readTree("""
                {"index":2,"codec_type":"audio","start_pts":0,"time_base":"1/48000","sample_rate":"48000","duration_ts":4096}
                """);
        var frames = JSON.readTree("""
                [{"stream_index":2,"pts":0,"nb_samples":1024,"duration":3072},
                 {"stream_index":0,"pts":0,"duration":512},
                 {"stream_index":2,"pts":3072,"nb_samples":1024,"duration":1024}]
                """);
        var origin = SourcePlaybackClock.start(stream);
        var bounds = SourceMediaSandboxProbe.playbackInterval(stream, origin);
        var observed = DecodedSourceCoverage.read(frames, stream, origin, bounds);
        assertEquals(2, observed.intervals().size());
        var gap = observed.firstMissing(MediaTime.ZERO, bounds.end()).orElseThrow();
        assertEquals(MediaTime.ofTicks(1024, 48000), gap.start());
        assertEquals(MediaTime.ofTicks(3072, 48000), gap.end());

        var samplesPresent = JSON.readTree("""
                [{"stream_index":2,"pts":0,"nb_samples":1024,"duration":3072},
                 {"stream_index":2,"pts":1024,"nb_samples":2048},
                 {"stream_index":2,"pts":3072,"nb_samples":1024,"duration":1024}]
                """);
        assertTrue(DecodedSourceCoverage.read(samplesPresent, stream, origin, bounds)
                .firstMissing(MediaTime.ZERO, bounds.end()).isEmpty());
    }

    @Test void picturePreservesExplicitVariableFrameHoldsOnTheCommonClock() throws Exception {
        var streams = JSON.readTree("""
                [{"index":0,"codec_type":"video","start_pts":120,"time_base":"1/24","duration_ts":10},
                 {"index":1,"codec_type":"audio","start_pts":0,"time_base":"1/48000"}]
                """);
        var frames = JSON.readTree("""
                [{"stream_index":0,"pts":120,"duration":4},
                 {"stream_index":0,"pts":124,"pkt_duration":1},
                 {"stream_index":0,"pts":127,"duration":3}]
                """);
        var origin = SourcePlaybackClock.origin(streams);
        var bounds = SourceMediaSandboxProbe.playbackInterval(streams.get(0), origin);
        var observed = DecodedSourceCoverage.read(frames, streams.get(0), origin, bounds);
        assertEquals(2, observed.intervals().size());
        assertEquals(MediaTime.ofTicks(120, 24), observed.intervals().getFirst().start());
        assertEquals(MediaTime.ofTicks(125, 24), observed.intervals().getFirst().end());
        assertEquals(MediaTime.ofTicks(127, 24), observed.intervals().getLast().start());
        assertEquals(MediaTime.ofTicks(130, 24), observed.intervals().getLast().end());
    }

    @Test void missingExactDecodeTimingDoesNotTurnMetadataIntoCoverage() throws Exception {
        var stream = JSON.readTree("""
                {"index":0,"codec_type":"video","start_pts":120,"time_base":"1/24","duration_ts":10}
                """);
        var origin = SourcePlaybackClock.start(stream);
        var bounds = SourceMediaSandboxProbe.playbackInterval(stream, origin);
        for (var invalid : new String[] {"[]", "[{\"stream_index\":0,\"pts\":120}]",
                "[{\"stream_index\":0,\"pts_time\":\"5.0\",\"duration\":10}]"}) {
            assertNull(DecodedSourceCoverage.read(JSON.readTree(invalid), stream, origin, bounds));
        }
    }
}
