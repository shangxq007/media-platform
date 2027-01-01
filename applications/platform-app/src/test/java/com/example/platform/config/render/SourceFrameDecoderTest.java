package com.example.platform.config.render;

import com.example.platform.config.media.SourcePlaybackClock.Fraction;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class SourceFrameDecoderTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void oneFrameTrimKeepsTheFrameAtItsStartAndDoesNotRoundTheMidpoint() throws Exception {
        var sample = SourceFrameDecoder.midpoint(MediaTime.ofTicks(1, 24), MediaTime.ofTicks(2, 24));
        assertEquals("1/16", sample.toString());
        var selected = SourceFrameDecoder.select(probe(0,
                "{\"pts\":0},{\"pts\":4},{\"pts\":8}"), 2, sample);
        assertEquals(1, selected.ordinal());
        assertEquals("1/24", selected.presentationTimestamp());
    }

    @Test
    void vfrHoldsThePreviousFrameUntilTheSuccessorIncludingAFrameThatStartsBeforeTheTrim() throws Exception {
        var probe = probe(96, "{\"pts\":96},{\"pts\":104},{\"pts\":125,\"duration\":5}");
        var inside = SourceFrameDecoder.midpoint(MediaTime.ofTicks(10, 96), MediaTime.ofTicks(16, 96));
        assertEquals(104, SourceFrameDecoder.select(probe, 2, inside).pts());
        assertEquals(125, SourceFrameDecoder.select(probe, 2, Fraction.of(29, 96)).pts());
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 2, Fraction.of(34, 96)));
    }

    @Test
    void rejectsTheWrongStreamMissingPtsAndSamplesBeforeTheFirstFrame() throws Exception {
        var sample = Fraction.of(1, 24);
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe(0, "{\"pts\":4}"), 0, sample));
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe(0, "{}"), 2, sample));
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe(0, "{\"pts\":5}"), 2, sample));
    }

    @Test
    void exactNativeBoundaryDoesNotRoundThePlaybackOriginDown() throws Exception {
        var probe = json.readTree("""
            {"streams":[{"index":0,"codec_type":"video","time_base":"1/12288","start_pts":1024}],
             "format":{"start_time":"0.083333"},
             "frames":[{"pts":1024},{"pts":1536},{"pts":2048}]}
            """);
        assertEquals(1024, SourceFrameDecoder.select(probe, 0, Fraction.of(511, 12288)).pts());
        assertEquals(1536, SourceFrameDecoder.select(probe, 0, Fraction.of(512, 12288)).pts());
        assertEquals(1536, SourceFrameDecoder.select(probe, 0, Fraction.of(513, 12288)).pts());
    }

    @Test
    void reverseUsesStrictPredecessorWithNonzeroOrigin() throws Exception {
        var probe = probe(480, "{\"pts\":480},{\"pts\":484},{\"pts\":488,\"duration\":4}");
        assertEquals(480, SourceFrameDecoder.select(probe, 2, Fraction.of(4, 96), true).pts());
        assertEquals(484, SourceFrameDecoder.select(probe, 2, Fraction.of(5, 96), true).pts());
        assertEquals(488, SourceFrameDecoder.select(probe, 2, Fraction.of(12, 96), true).pts());
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 2, Fraction.of(0, 96), true));
    }

    @Test
    void leadingAudioEstablishesTheSharedClockAcrossDifferentTimeBases() throws Exception {
        var probe = json.readTree("""
            {"streams":[
              {"index":0,"codec_type":"audio","time_base":"1/48000","start_pts":1000},
              {"index":1,"codec_type":"video","time_base":"1/12288","start_pts":1024},
              {"index":2,"codec_type":"video","disposition":{"attached_pic":1}}
            ],"format":{"start_time":"0.020833"},
            "frames":[{"pts":1024},{"pts":1536},{"pts":2048}]}
            """);
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 1, Fraction.of(1, 32)));
        assertEquals("1/12", SourceFrameDecoder.select(probe, 1, Fraction.of(1, 16)).presentationTimestamp());
        assertEquals("1/8", SourceFrameDecoder.select(probe, 1, Fraction.of(5, 48)).presentationTimestamp());
    }

    @Test
    void roundedFormatMetadataCannotSubstituteForAnUnknownNativeStart() throws Exception {
        var probe = json.readTree("""
            {"streams":[
              {"index":0,"codec_type":"audio","time_base":"1/48000"},
              {"index":1,"codec_type":"video","time_base":"1/12288","start_pts":1024}
            ],"format":{"start_time":"0.000000"},"frames":[{"pts":1024},{"pts":1536}]}
            """);
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 1, Fraction.of(1, 8)));
    }

    @Test
    void declaredFrameEndPreventsHoldingAcrossAnInteriorGap() throws Exception {
        var probe = probe(480,"{\"pts\":480,\"duration\":2},{\"pts\":488,\"duration\":4}");
        assertEquals(480,SourceFrameDecoder.select(probe,2,Fraction.of(1,96)).pts());
        assertThrows(IOException.class,()->SourceFrameDecoder.select(probe,2,Fraction.of(2,96)));
        assertThrows(IOException.class,()->SourceFrameDecoder.select(probe,2,Fraction.of(7,96)));
        assertEquals(488,SourceFrameDecoder.select(probe,2,Fraction.of(8,96)).pts());
        assertEquals(480, SourceFrameDecoder.select(probe, 2, Fraction.of(2, 96), true).pts());
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 2, Fraction.of(8, 96), true));
    }

    @Test
    void ambiguousPtsAndMalformedNativeDurationsNeverChooseAnArbitraryFrame() throws Exception {
        var duplicate = probe(480, "{\"pts\":480},{\"pts\":480,\"duration\":2}");
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(duplicate, 2, Fraction.of(1, 96)));
        for (var duration : List.of("null", "0", "-2", "1.5", "9223372036854775808")) {
            var invalid = probe(480, "{\"pts\":480,\"duration\":" + duration + "},{\"pts\":488}");
            assertThrows(IOException.class, () -> SourceFrameDecoder.select(invalid, 2, Fraction.of(1, 96)));
            assertThrows(IOException.class, () -> SourceCutCandidates.selectWindow(invalid, 2,
                    MediaTime.ofTicks(1, 96), MediaTime.ofTicks(7, 96)));
        }
    }

    private com.fasterxml.jackson.databind.JsonNode probe(int startPts, String frames) throws Exception {
        return json.readTree("""
            {"streams":[{"index":2,"codec_type":"video","time_base":"1/96","start_pts":%d}],
             "frames":[%s]}
            """.formatted(startPts, frames));
    }
}
