package com.example.platform.config.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class SourceFrameDecoderTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void oneFrameTrimKeepsTheFrameAtItsStartAndDoesNotRoundTheMidpoint() throws Exception {
        var sample = SourceFrameDecoder.midpoint(MediaTime.ofTicks(1, 24), MediaTime.ofTicks(2, 24));
        assertEquals("1/16", sample.toString());
        var selected = SourceFrameDecoder.select(probe("0.000000",
                "{\"pts\":0},{\"pts\":4},{\"pts\":8}"), 2, sample);
        assertEquals(1, selected.ordinal());
        assertEquals("1/24", selected.presentationTimestamp());
    }

    @Test
    void vfrHoldsThePreviousFrameUntilTheSuccessorIncludingAFrameThatStartsBeforeTheTrim() throws Exception {
        var probe = probe("1.000000", "{\"pts\":96},{\"pts\":104},{\"pts\":125,\"duration\":5}");
        var inside = SourceFrameDecoder.midpoint(MediaTime.ofTicks(10, 96), MediaTime.ofTicks(16, 96));
        assertEquals(104, SourceFrameDecoder.select(probe, 2, inside).pts());
        assertEquals(125, SourceFrameDecoder.select(probe, 2, SourceFrameDecoder.Fraction.of(29, 96)).pts());
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe, 2, SourceFrameDecoder.Fraction.of(34, 96)));
    }

    @Test
    void rejectsTheWrongStreamMissingPtsAndSamplesBeforeTheFirstFrame() throws Exception {
        var sample = SourceFrameDecoder.Fraction.of(1, 24);
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe("0", "{\"pts\":4}"), 0, sample));
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe("0", "{}"), 2, sample));
        assertThrows(IOException.class, () -> SourceFrameDecoder.select(probe("0", "{\"pts\":5}"), 2, sample));
    }

    private com.fasterxml.jackson.databind.JsonNode probe(String origin, String frames) throws Exception {
        return json.readTree("""
            {"streams":[{"index":2,"codec_type":"video","time_base":"1/96"}],
             "format":{"start_time":"%s"},"frames":[%s]}
            """.formatted(origin, frames));
    }
}
