package com.example.platform.web.render;

import com.example.platform.artifact.contract.SurfaceScene;

/** Versioned, renderer-neutral colour/finish and the fixed lighting profile applied by this CPU adapter. */
public record SurfaceMaterialAsset(String title,String baseColor,SurfaceScene.Finish finish,String lightingProfile) {
    public static final String SUPPORTED_LIGHTING="lambert-ambient-0.34-diffuse-0.66-key(-0.4,0.8,0.7).v1";
    public SurfaceMaterialAsset {
        if(title==null||title.isBlank()||title.length()>120||baseColor==null||!baseColor.matches("#[0-9a-fA-F]{6}")
                ||finish==null||!SUPPORTED_LIGHTING.equals(lightingProfile))
            throw new IllegalArgumentException("Provide a bounded material and the supported pinned lighting profile");
        baseColor=baseColor.toLowerCase(java.util.Locale.ROOT);
    }
}
