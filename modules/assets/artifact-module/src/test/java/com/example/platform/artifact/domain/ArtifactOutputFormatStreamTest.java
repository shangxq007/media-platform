package com.example.platform.artifact.domain;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ArtifactOutputFormatStreamTest {
    @Test void bothInputsPreferQuickTimeAndRejectTruncatedBrands() throws Exception {
        var bytes = ByteBuffer.allocate(20).putInt(20)
                .put("ftypisom0000qt  ".getBytes(StandardCharsets.US_ASCII)).array();
        ArtifactOutputFormat.QUICKTIME.validate(bytes);
        ArtifactOutputFormat.QUICKTIME.validate(new ByteArrayInputStream(bytes), bytes.length);
        assertThrows(IllegalArgumentException.class, () -> ArtifactOutputFormat.MP4.validate(bytes));
        assertThrows(IllegalArgumentException.class, () ->
                ArtifactOutputFormat.MP4.validate(new ByteArrayInputStream(bytes), bytes.length));
        var truncated = java.util.Arrays.copyOf(bytes, 19);
        for (var format : java.util.List.of(ArtifactOutputFormat.QUICKTIME, ArtifactOutputFormat.MP4)) {
            assertThrows(IllegalArgumentException.class, () -> format.validate(truncated));
            assertThrows(IllegalArgumentException.class, () ->
                    format.validate(new ByteArrayInputStream(truncated), bytes.length));
        }
    }

    @Test void streamedMp4AcceptsValidBrandBeyondSmallHeaderBuffer() throws Exception {
        byte[] bytes = new byte[70_000];
        ByteBuffer.wrap(bytes).putInt(bytes.length);
        System.arraycopy("ftyp".getBytes(StandardCharsets.US_ASCII), 0, bytes, 4, 4);
        System.arraycopy("isom".getBytes(StandardCharsets.US_ASCII), 0, bytes, bytes.length - 4, 4);
        ArtifactOutputFormat.MP4.validate(bytes);
        ArtifactOutputFormat.MP4.validate(new ByteArrayInputStream(bytes), bytes.length);
        assertThrows(IllegalArgumentException.class, () ->
                ArtifactOutputFormat.QUICKTIME.validate(new ByteArrayInputStream(bytes), bytes.length));
    }
}
