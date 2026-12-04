package com.example.platform.execution.planning;

import com.example.platform.render.domain.renderplan.RenderRaster;
import java.util.Set;

/** Bound transformation from coded samples into displayed square pixels, plus a versioned SDR signal policy. */
public record PictureProcessing(int rotation, RenderRaster display, String range, String matrix, boolean normalizedSdr) {
    public static final String SDR_PROFILE = "sdr-601-limited-v1";
    public PictureProcessing {
        if (!Set.of(0,90,180,270).contains(rotation) || display == null && rotation != 0
                || !Set.of("unknown","limited","full").contains(range) || !Set.of("unknown","bt601","bt709").contains(matrix))
            throw new IllegalArgumentException("Unsupported picture processing");
    }
    public String canonical() {
        return String.join(":",Integer.toString(rotation),Integer.toString(display==null ? 0 : display.width()),
                Integer.toString(display==null ? 0 : display.height()),range,matrix,normalizedSdr ? "sdr1" : "source");
    }
    public static PictureProcessing parse(String encoded) {
        var parts=encoded.split(":",-1);
        if (parts.length!=6 || !Set.of("sdr1","source").contains(parts[5]))
            throw new IllegalArgumentException("Invalid picture processing");
        var w=Integer.parseInt(parts[1]);
        var h=Integer.parseInt(parts[2]);
        return new PictureProcessing(Integer.parseInt(parts[0]),w==0 && h==0 ? null : new RenderRaster(w,h),
                parts[3],parts[4],"sdr1".equals(parts[5]));
    }
}
