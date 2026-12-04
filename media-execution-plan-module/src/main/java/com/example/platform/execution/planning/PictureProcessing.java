package com.example.platform.execution.planning;

import com.example.platform.render.domain.renderplan.RenderRaster;
import java.util.Set;

/** Bound transformation from coded samples into displayed square pixels, plus a versioned SDR signal policy. */
public record PictureProcessing(int rotation, RenderRaster display, String range, String matrix, boolean normalizedSdr,
        com.example.platform.shared.time.MediaTime firstPicture, int clockScale) {
    public static final String SDR_PROFILE = "sdr-601-limited-v1";
    public PictureProcessing {
        if (firstPicture==null || clockScale<1 || clockScale % firstPicture.timeScale()!=0)
            throw new IllegalArgumentException("Unsupported exact source picture clock");
        if (!Set.of(0,90,180,270).contains(rotation) || display == null && rotation != 0
                || !Set.of("unknown","limited","full").contains(range) || !Set.of("unknown","bt601","bt709").contains(matrix))
            throw new IllegalArgumentException("Unsupported picture processing");
    }
    public PictureProcessing(int rotation, RenderRaster display, String range, String matrix, boolean normalizedSdr) {
        this(rotation,display,range,matrix,normalizedSdr,com.example.platform.shared.time.MediaTime.ZERO,1);
    }
    public String canonical() {
        return String.join(":",Integer.toString(rotation),Integer.toString(display==null ? 0 : display.width()),
                Integer.toString(display==null ? 0 : display.height()),range,matrix,normalizedSdr ? "sdr1" : "source",firstPicture.toString(),Integer.toString(clockScale));
    }
    public static PictureProcessing parse(String encoded) {
        var parts=encoded.split(":",-1);
        if (parts.length!=8 || !Set.of("sdr1","source").contains(parts[5]))
            throw new IllegalArgumentException("Invalid picture processing");
        var w=Integer.parseInt(parts[1]);
        var h=Integer.parseInt(parts[2]);
        return new PictureProcessing(Integer.parseInt(parts[0]),w==0 && h==0 ? null : new RenderRaster(w,h),
                parts[3],parts[4],"sdr1".equals(parts[5]),com.example.platform.shared.time.MediaTime.parse(parts[6]),Integer.parseInt(parts[7]));
    }
}
