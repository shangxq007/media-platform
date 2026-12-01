package com.example.platform.config.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.config.render.SourceFrameDecoder.Fraction;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class SourceCutCandidatesTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void windowKeepsOnlyTheFrameCoveringTrimInAndLaterFramesStrictlyBeforeTrimOut() throws Exception {
        var probe = probe(1024, "1/12288", 1024, 1536, 2048, 2560, 3072);
        var atBoundary = SourceCutCandidates.selectWindow(probe, 0, time(1, 12), time(1, 6));
        assertEquals(2, atBoundary.firstOrdinal());
        assertEquals(List.of(2048L, 2560L), atBoundary.pts());
        var partialFrame = SourceCutCandidates.selectWindow(probe, 0, time(7, 96), time(1, 8));
        assertEquals(1, partialFrame.firstOrdinal());
        assertEquals(List.of(1536L, 2048L), partialFrame.pts());
        assertEquals("1/12", partialFrame.clock().origin().toString());
        assertEquals("1/12", partialFrame.clock().playback(2048).toString());
    }

    @Test
    void exactSplitMappingHandlesRateAndReverseSourceBounds() {
        var playback = Fraction.of(3, 2);
        var start = time(4, 1);
        var in = time(1, 1);
        var out = time(5, 2);
        var forward = ConstantRateTemporalMapping.of(3, 2, PlaybackDirection.FORWARD);
        var reverse = ConstantRateTemporalMapping.of(3, 2, PlaybackDirection.REVERSE);
        assertEquals("13/3", SourceCutCandidates.splitTime(start, forward, in, out, playback).toString());
        assertEquals("14/3", SourceCutCandidates.splitTime(start, reverse, in, out, playback).toString());
    }

    @Test
    void differenceUsesUnsignedLumaAndIgnoresUnrelatedFrames() {
        int pixels = SourceCutCandidates.PIXELS;
        byte[] grayscale = new byte[4 * pixels];
        java.util.Arrays.fill(grayscale, pixels, 3 * pixels, (byte) 240);
        java.util.Arrays.fill(grayscale, 3 * pixels, 4 * pixels, (byte) 200);
        assertEquals(240 * pixels, SourceCutCandidates.difference(grayscale, 1));
        assertEquals(0, SourceCutCandidates.difference(grayscale, 2));
        assertEquals(SourceCutCandidates.MIN_DIFFERENCE, SourceCutCandidates.difference(grayscale, 3));
    }

    @Test
    void rejectsAmbiguousTimestampsAndDoesNotSilentlyTruncateOversizedWindows() throws Exception {
        assertThrows(IOException.class, () -> SourceCutCandidates.selectWindow(
                probe(0, "1/24", 0, 1, 1), 0, time(0, 1), time(2, 1)));
        var tooLong = probe(0, "1/24", LongStream.rangeClosed(0, SourceCutCandidates.MAX_FRAMES).toArray());
        var error = assertThrows(SourceCutCandidates.Unavailable.class, () -> SourceCutCandidates.selectWindow(
                tooLong, 0, time(0, 1), time(200, 1)));
        assertEquals(SourceCutCandidates.Failure.FRAME_LIMIT, error.failure);
    }

    private static MediaTime time(long n, long d) {
        return MediaTime.ofTicks(n, d);
    }

    private com.fasterxml.jackson.databind.JsonNode probe(long start, String timeBase, long... pts) throws IOException {
        String frames = LongStream.of(pts).mapToObj(ptsValue -> "{\"pts\":" + ptsValue + "}")
                .collect(Collectors.joining(","));
        return json.readTree("""
                {"streams":[{"codec_type":"video","index":0,"start_pts":%d,"time_base":"%s"}],"frames":[%s]}
                """.formatted(start, timeBase, frames));
    }
}
