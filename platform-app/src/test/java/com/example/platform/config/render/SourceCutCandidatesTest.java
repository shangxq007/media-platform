package com.example.platform.config.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.config.media.SourcePlaybackClock.Fraction;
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
    void distinguishesNoVisibleVideoBeforeAudioLeadBoundaryFromOneFrameAndAHeldFrame() throws Exception {
        var probe = json.readTree("""
                {"streams":[
                  {"codec_type":"audio","index":0,"start_pts":1000,"time_base":"1/48000"},
                  {"codec_type":"video","index":1,"start_pts":1024,"time_base":"1/12288"}
                ],"frames":[{"pts":1024},{"pts":1536,"duration":512}]}
                """);
        assertNoVisibleVideo(probe, 1, time(0, 1), time(1, 16));
        var onFirst = SourceCutCandidates.selectWindow(probe, 1, time(1, 16), time(1, 12));
        assertEquals(List.of(1024L), onFirst.pts());
        var insideFirst = SourceCutCandidates.selectWindow(probe, 1, time(5, 64), time(1, 12));
        assertEquals(List.of(1024L), insideFirst.pts());
    }

    @Test
    void terminalFrameOverlapsOnlyUpToItsNativeExclusiveEnd() throws Exception {
        var probe = json.readTree("""
                {"streams":[{"codec_type":"video","index":0,"start_pts":100,"time_base":"1/24"}],
                 "frames":[{"pts":100},{"pts":102,"pkt_duration":1}]}
                """);
        var duringLast = SourceCutCandidates.selectWindow(probe, 0, time(5, 48), time(1, 6));
        assertEquals(List.of(102L), duringLast.pts());
        assertNoVisibleVideo(probe, 0, time(1, 8), time(1, 6));
    }

    @Test
    void trimInDoesNotCarryAnExpiredPictureAcrossAGap() throws Exception {
        for (var field : List.of("duration", "pkt_duration")) {
            var probe = json.readTree("""
                    {"streams":[{"index":2,"codec_type":"video","time_base":"1/96","start_pts":480}],
                     "frames":[{"pts":480,"%s":2},{"pts":488,"duration":4},{"pts":492,"duration":2}]}
                    """.formatted(field));
            assertNoVisibleVideo(probe, 2, time(2, 96), time(7, 96));
            assertNoVisibleVideo(probe, 2, time(6, 96), time(8, 96));
            var through = SourceCutCandidates.selectWindow(probe, 2, time(2, 96), time(13, 96));
            assertEquals(List.of(488L, 492L), through.pts());
            assertEquals(1, through.firstOrdinal());
            assertEquals(1, through.selection(0).ordinal());
            assertEquals(492, through.selection(1).pts());
            var before = SourceCutCandidates.selectWindow(probe, 2, time(1, 96), time(8, 96));
            assertEquals(List.of(480L), before.pts());
        }
    }

    private static void assertNoVisibleVideo(com.fasterxml.jackson.databind.JsonNode probe, int stream,
                                             MediaTime start, MediaTime end) {
        var error = assertThrows(SourceCutCandidates.Unavailable.class,
                () -> SourceCutCandidates.selectWindow(probe, stream, start, end));
        assertEquals("NO_VISIBLE_VIDEO_FRAMES", error.failure.name());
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
