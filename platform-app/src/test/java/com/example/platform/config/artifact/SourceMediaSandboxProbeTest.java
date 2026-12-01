package com.example.platform.config.artifact;

import static org.junit.jupiter.api.Assertions.*;

import com.example.platform.config.media.SourcePlaybackClock;
import com.example.platform.shared.identity.ArtifactId;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class SourceMediaSandboxProbeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final ArtifactId ARTIFACT = new ArtifactId("photo");

    private static String report(String format, int width, int height, int frames) {
        return """
                {"format":{"format_name":"%s"},"streams":[
                    {"index":0,"codec_type":"video","codec_name":"mjpeg",
                     "width":%d,"height":%d,"nb_read_frames":"%d"}
                ]}
                """.formatted(format, width, height, frames);
    }

    @Test void oneJpegKeepsExactNativeAspectAndUsesAnEditorialHold() throws Exception {
        var facts = SourceMediaSandboxProbe.stillImage(ARTIFACT, JSON.readTree(report("jpeg_pipe", 640, 427, 1)));
        var stream = facts.streams().getFirst();
        assertEquals("photo:s0", stream.streamId());
        assertEquals("640:427", stream.displayAspectRatio());
        assertEquals("60/1", stream.duration().toString());
        assertTrue(stream.stillImage());
    }

    @Test void aTimedContainerOrAnythingOtherThanOneBoundedFrameIsNotAPhoto() throws Exception {
        for (var sample : java.util.List.of(report("mov,mp4,m4a,3gp,3g2,mj2", 640, 427, 1),
                report("jpeg_pipe", 640, 427, 2), report("jpeg_pipe", 4097, 427, 1),
                report("jpeg_pipe", 640, 427, 0))) {
            var probe = JSON.readTree(sample);
            assertThrows(IllegalArgumentException.class, () -> SourceMediaSandboxProbe.stillImage(ARTIFACT, probe));
        }
    }

    @Test void coverageUsesSignedNativeStartsAndNeverTheRoundedContainerOrigin() throws Exception {
        var streams = JSON.readTree("""
                [{"codec_type":"video","index":0,"start_pts":-1024,"time_base":"1/12288","duration_ts":368640},
                 {"codec_type":"audio","index":1,"start_pts":236000,"time_base":"1/48000","duration_ts":1153024},
                 {"codec_type":"video","index":2,"disposition":{"attached_pic":1}}]
                """);
        var origin = SourcePlaybackClock.origin(streams);
        assertEquals("-1/12", origin.toString());
        var audio = SourceMediaSandboxProbe.playbackInterval(streams.get(1), origin);
        assertEquals("5/1", audio.start().toString());
        assertEquals("10883/375", audio.end().toString());
        assertNull(SourceMediaSandboxProbe.playbackInterval(streams.get(2), origin));
    }

    @Test void noPlaybackFactWhenNativeTimingIsUnknown() throws Exception {
        var streams = JSON.readTree("""
                [{"codec_type":"video","start_pts":0,"time_base":"1/12288","duration_ts":368640},
                 {"codec_type":"audio","start_time":"5.000000","time_base":"1/48000","duration_ts":1153024}]
                """);
        assertThrows(java.io.IOException.class, () -> SourcePlaybackClock.origin(streams));
        assertNull(SourceMediaSandboxProbe.playbackInterval(streams.get(1), SourcePlaybackClock.Fraction.of(0,1)));
        var notExact = JSON.readTree("""
                {"codec_type":"audio","start_pts":240000,"time_base":"1/48000","duration":"24.021333"}
                """);
        assertNull(SourceMediaSandboxProbe.playbackInterval(notExact, SourcePlaybackClock.Fraction.of(0,1)));
    }
}
