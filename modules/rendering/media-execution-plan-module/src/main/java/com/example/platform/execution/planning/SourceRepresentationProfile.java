package com.example.platform.execution.planning;

import com.example.platform.render.domain.renderplan.RenderRaster;
import com.example.platform.shared.time.MediaTime;
import java.util.List;
import java.util.Objects;

/** Immutable picture derivative of one source stream. Its original supplies independently routed audio.
 * originFactsHash binds the measured native clock, geometry, color and observed frame intervals. */
public record SourceRepresentationProfile(Purpose purpose, int generation, String streamId, int streamIndex,
        String originFactsHash, int displayWidth, int displayHeight, int rotation, RenderRaster raster,
        MediaTime sourceDuration,String inputMatrix,String inputRange) {
    public enum Purpose { EDIT_PROXY_V1, NORMALIZED_MASTER_V1, MONOCHROME_MASTER_V1 }

    public SourceRepresentationProfile {
        if (!List.of("bt709","bt601").contains(inputMatrix) || !List.of("tv","pc").contains(inputRange))
            throw new IllegalArgumentException("Unsupported representation color mapping");
        Objects.requireNonNull(purpose);
        Objects.requireNonNull(raster);
        if (generation < 1 || generation > 1000000 || streamIndex < 0 || streamId == null
                || !streamId.matches("[A-Za-z0-9.:_-]{1,192}") || originFactsHash == null
                || !originFactsHash.matches("[a-f0-9]{64}") || displayWidth < 1 || displayHeight < 1
                || !List.of(0,90,180,270).contains(rotation) || !sourceDuration.isGreaterThan(MediaTime.ZERO))
            throw new IllegalArgumentException("Invalid pinned source representation");
        if (purpose == Purpose.EDIT_PROXY_V1 && Math.max(raster.width(), raster.height()) > 480)
            throw new IllegalArgumentException("Editing proxy exceeds its profile");
        if (purpose != Purpose.EDIT_PROXY_V1 && (raster.width() < displayWidth || raster.height() < displayHeight))
            throw new IllegalArgumentException("Normalized master would reduce the displayed raster");
    }

    public String canonical() {
        return String.join("|",purpose.name(),Integer.toString(generation),streamId,Integer.toString(streamIndex),
                originFactsHash,Integer.toString(displayWidth),Integer.toString(displayHeight),Integer.toString(rotation),
                Integer.toString(raster.width()),Integer.toString(raster.height()),sourceDuration.toString(),inputMatrix,inputRange);
    }

    public static SourceRepresentationProfile parse(String value) {
        var f = value.split("\\|", -1);
        if (f.length != 13) throw new IllegalArgumentException("Incomplete source representation");
        return new SourceRepresentationProfile(Purpose.valueOf(f[0]), Integer.parseInt(f[1]), f[2], Integer.parseInt(f[3]),
                f[4],Integer.parseInt(f[5]),Integer.parseInt(f[6]),Integer.parseInt(f[7]),
                new RenderRaster(Integer.parseInt(f[8]),Integer.parseInt(f[9])),MediaTime.parse(f[10]),f[11],f[12]);
    }
}
