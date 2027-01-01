package com.example.platform.media.app.sourcevisual;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class SourceVisualDescriptionCodecTest {
    private static final String V1 = """
            format=source-visual-v1
            extent=1920x1080
            par=1/1
            sample=RGB|INTERLEAVED|8|NONE|UNSPECIFIED|false
            color=parametric|wellknown:BT709|BT709|BT709|LIMITED
            alpha=NO_ALPHA
            orient=NORMAL
            scan=progressive
            hdr=absent
            """;

    @Test
    void persistedBytesAreStableWithOrWithoutContentLight() {
        for (String payload : java.util.List.of(V1,
                V1.replace("hdr=absent", "hdr=present\nhdr-contentlight=1000/1|400/1"))) {
            assertEquals(payload, SourceVisualDescriptionCodec.encode(SourceVisualDescriptionCodec.decode(payload)));
        }
    }

    @Test
    void ambiguousStateAndDuplicateFieldsAreNotReinterpreted() {
        for (String payload : java.util.List.of(V1 + "hdr=absent\n", V1 + "extent=640x480\n",
                V1 + "hdr-contentlight=1000/1|400/1\n", V1.replace("absent", "unknown"),
                V1.replace("progressive", "unknown|TOP_FIELD_FIRST"))) {
            assertThrows(IllegalArgumentException.class, () -> SourceVisualDescriptionCodec.decode(payload));
        }
    }
}
