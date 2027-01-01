package com.example.platform.config.artifact;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mockStatic;

import com.example.platform.sandbox.LocalSandboxProcess;

import com.example.platform.config.media.SourcePlaybackClock;
import com.example.platform.shared.identity.ArtifactId;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import com.example.platform.sandbox.BoundedCapture;
import com.example.platform.sandbox.SandboxCleanupObservation;
import com.example.platform.sandbox.SandboxExecutionHandle;
import com.example.platform.sandbox.SandboxExecutionObservation;
import com.example.platform.sandbox.SandboxFailure;
import com.example.platform.sandbox.SandboxFailureCode;
import com.example.platform.sandbox.SandboxExecutionResult;
import java.util.Optional;
import java.util.OptionalInt;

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

    private static SandboxExecutionObservation observed(boolean clean) {
        return new SandboxExecutionObservation(new SandboxExecutionHandle(1, java.time.Instant.EPOCH),
                java.nio.file.Path.of("."), java.time.Duration.ofSeconds(1),
                new SandboxCleanupObservation(clean, 0, java.util.List.of(), clean ? "" : "cleanup failed"));
    }

    @Test void unsuccessfulOrPartialDiagnosticsCannotAdmitSourceBytes() throws Exception {
        var ok = new BoundedCapture(report("jpeg_pipe", 640, 427, 1).getBytes(java.nio.charset.StandardCharsets.UTF_8), false);
        var empty = new BoundedCapture(new byte[0], false);
        var partial = new BoundedCapture(new byte[0], true);
        for (var error : java.util.List.of(partial, new BoundedCapture(new byte[]{65}, false))) {
            assertThrows(IllegalArgumentException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                    new SandboxExecutionResult(OptionalInt.of(0), ok, error, Optional.empty(), observed(true))));
        }
        assertThrows(IllegalArgumentException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(0), partial, empty, Optional.empty(), observed(true))));
        assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.empty(), ok, empty, Optional.empty(), observed(true))));
        var output = SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(0), ok, empty, Optional.empty(), observed(true)));
        ((com.fasterxml.jackson.databind.node.ObjectNode) output.at("/streams/0")).put("index", 0.5);
        assertThrows(IllegalArgumentException.class, () -> SourceMediaSandboxProbe.stillImage(ARTIFACT, output));
    }

    @Test void optionalFrameEvidenceNeverMasksUnverifiedCleanup() {
        var output = new BoundedCapture("{\"frames\":[]}".getBytes(java.nio.charset.StandardCharsets.UTF_8), false);
        var empty = new BoundedCapture(new byte[0], false);
        for (var observation : new SandboxExecutionObservation[] {null, observed(false)}) {
            for (int exit : new int[] {0, 1}) {
                assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.decodedFrameOutput(
                        new SandboxExecutionResult(OptionalInt.of(exit), output, empty, Optional.empty(), observation)));
            }
        }
        assertEquals(0, SourceMediaSandboxProbe.decodedFrameOutput(
                new SandboxExecutionResult(OptionalInt.of(0), output, empty, Optional.empty(), observed(true))).size());
    }

    @Test void optionalAvcAndSampleClockRequireCleanupEvenOnProcessFailure() throws Exception {
        var workspace = java.nio.file.Path.of(".");
        var source = workspace.resolve("source.bin");
        var empty = new BoundedCapture(new byte[0], false);
        var failure = Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_CRASHED, "nonzero", java.util.Set.of()));
        var raw = JSON.readTree("{\"index\":0,\"time_base\":\"1/1000\",\"sample_rate\":48000}");
        var frames = JSON.readTree("[{\"stream_index\":0,\"nb_samples\":48}]");
        try (var launcher = mockStatic(LocalSandboxProcess.class)) {
            var run = new java.util.concurrent.atomic.AtomicReference<SandboxExecutionResult>();
            launcher.when(() -> LocalSandboxProcess.execute(anyList(), eq(workspace), eq(workspace),
                    eq(java.util.Set.of(source)), anyMap(), any(), anyLong(), any())).thenAnswer(ignored -> run.get());
            for (var observation : new SandboxExecutionObservation[] {null, observed(false)}) {
                for (int exit : new int[] {0, 1}) {
                    run.set(new SandboxExecutionResult(OptionalInt.of(exit), empty, empty,
                            exit == 0 ? Optional.empty() : failure, observation));
                    assertThrows(IllegalStateException.class, () -> AvcColorSignals.elementary(workspace, source, 0));
                    assertThrows(IllegalStateException.class, () -> DecodedAudioClock.attach(workspace, source, raw, frames));
                }
            }
            run.set(new SandboxExecutionResult(OptionalInt.of(1), empty, empty, failure, observed(true)));
            assertNull(AvcColorSignals.elementary(workspace, source, 0));
            DecodedAudioClock.attach(workspace, source, raw, frames);
            assertTrue(raw.path("unverifiedSampleClock").asBoolean());
            String trace = "video_full_range_flag 1 = 1\n[Parsed_ashowinfo_0] n:0 pts:-48 fmt:s16 rate:48000 nb_samples:48";
            var stderr = new BoundedCapture(trace.getBytes(java.nio.charset.StandardCharsets.UTF_8), false);
            run.set(new SandboxExecutionResult(OptionalInt.of(0), empty, stderr, Optional.empty(), observed(true)));
            assertEquals(1, AvcColorSignals.elementary(workspace, source, 0).fullRange());
            DecodedAudioClock.attach(workspace, source, raw, frames);
            assertFalse(raw.has("unverifiedSampleClock"));
            assertEquals(-48L, frames.get(0).get("sample_pts").longValue());
        }
    }

    @Test void distinguishesRejectedInputFromSandboxFailureWithTheSameExitCode() {
        byte[] diagnostic = "source.bin: Invalid data found when processing input".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var output = new BoundedCapture(new byte[0], false);
        var error = new BoundedCapture(diagnostic, false);
        var process = Optional.of(SandboxFailure.of(SandboxFailureCode.PROCESS_CRASHED, "nonzero", java.util.Set.of()));
        var setup = Optional.of(SandboxFailure.of(SandboxFailureCode.SANDBOX_SETUP_FAILED, "setup", java.util.Set.of()));
        assertThrows(IllegalArgumentException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(1), output, error, process, observed(true))));
        assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(1), output, error, setup, observed(true))));
        assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(1), output, new BoundedCapture(diagnostic, true), process, observed(true))));
        for (var observation : new SandboxExecutionObservation[] {null, observed(false)}) {
            assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                    new SandboxExecutionResult(OptionalInt.of(1), output, error, process, observation)));
            assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                    new SandboxExecutionResult(OptionalInt.of(0), output, output, Optional.empty(), observation)));
        }
        assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(1), new BoundedCapture(new byte[0], true), error, process, observed(true))));
        assertThrows(IllegalStateException.class, () -> SourceMediaSandboxProbe.verifiedOutput(
                new SandboxExecutionResult(OptionalInt.of(139), output, error, process, observed(true))));
    }
}
