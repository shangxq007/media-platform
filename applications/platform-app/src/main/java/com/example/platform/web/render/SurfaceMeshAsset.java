package com.example.platform.web.render;

import com.example.platform.artifact.contract.SurfaceScene;

/** Independently versioned mesh geometry with its author supplied import provenance. */
public record SurfaceMeshAsset(String title,String importOrigin,String sourceUnit,double unitToMetres,
                               SurfaceScene.Mesh geometry) {
    private static final java.util.regex.Pattern SAFE_ORIGIN = java.util.regex.Pattern.compile(
            "(?:hand-authored|source-asset|licensed-source):[A-Za-z0-9][A-Za-z0-9._-]{0,119}");
    public SurfaceMeshAsset {
        if(title==null||title.isBlank()||title.length()>120||importOrigin==null||!SAFE_ORIGIN.matcher(importOrigin).matches()
                ||sourceUnit==null||!sourceUnit.matches("[A-Za-z][A-Za-z0-9._-]{0,31}")
                ||!Double.isFinite(unitToMetres)||unitToMetres<=0||unitToMetres>100||geometry==null)
            throw new IllegalArgumentException("Use a safe provenance token such as hand-authored:model-a, declare source units, and supply bounded geometry");
    }
}
