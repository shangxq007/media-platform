package com.example.platform.config.artifact;

import static org.junit.jupiter.api.Assertions.*;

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
}
