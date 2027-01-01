package com.example.platform.artifact.contract;

import java.util.UUID;

/** Immutable authored asset identity. Project access is checked by the corresponding library. */
public final class CreativeAsset {
    private CreativeAsset() {}

    @io.swagger.v3.oas.annotations.media.Schema(name="ProjectCreativeVersionPin",requiredProperties={"assetId","version","contentDigest"})
    public record Pin(UUID assetId, int version, String contentDigest) {
        public Pin {
            if (assetId == null || version < 1 || contentDigest == null || !contentDigest.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("An immutable asset version and digest are required");
        }
    }
}
