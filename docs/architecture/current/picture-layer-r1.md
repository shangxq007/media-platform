# Picture layer R1

Each verified video or still placement can carry one source mask. The historical straight-edge effect retains its original two local times, source-X rule and optional N81 feather. A placement without a picture-layer effect uses Normal blending. Reading a historical snapshot leaves its payload and render fingerprints intact.

## Editing contract

Use the authenticated, project-scoped semantic Batch Preview and Apply endpoints. The editing ref must be main. The operation `timeline.clip.picture-layer.set` version 1.0 takes one explicit picture target. Omit `blend` or `mask` to preserve that setting. The blend enum is NORMAL, MULTIPLY or SCREEN. A shape object contains the following required fields.

| Field | Meaning and inclusive bounds |
| --- | --- |
| shape | RECTANGLE or ELLIPSE |
| centerXMicros, centerYMicros | Millionths of original width and height, −16,000,000 through 16,000,000 |
| widthMicros, heightMicros | Full diameter or extent in corresponding source-axis millionths, 1 through 16,000,000 |
| angleMicroDegrees | Clockwise millionths of a degree in the image plane, −3,600,000,000 through 3,600,000,000 |
| featherMicros | Full transition band in millionths of the shorter original side, 0 through 500,000 |
| inverted | Boolean complement of the sampled source coverage |

New shape drafts start at the source center, with 60% width and height, zero angle, hard edge and ordinary coverage. `{"mask":{"shape":"NONE"}}` clears. Replacing a straight edge, switching shape kind, or clearing an active mask requires `acceptMaskRemoval:true`. This removes exactly its mask bindings. The old edge writer rejects an active rectangle or ellipse. Invert and blend are static and independent. Returning to unmasked Normal removes the default effect. The canonical effect key is `video.picture-layer.v1`, with stable instance ID `picture-layer-` followed by the placement ID.

The existing picture-channels operation supports MASK_CENTER_X, MASK_CENTER_Y, MASK_WIDTH, MASK_HEIGHT, MASK_ANGLE and MASK_FEATHER. The owner is the layer effect and the parameter path is `mask.v1.` followed by the numeric field name. The same 16-key per-property limit, local rational seconds, half-open placement interval, endpoint holds and outgoing interval semantics apply. Omitted channels and equal-time key IDs survive edits. One key holds throughout. An empty key array restores the static fallback. Move preserves local phase. Trims that lose keys and splitting an effected placement return a planning diagnostic. Reverse, rate and freeze affect media selection on the source clock independently of the picture clock. Rendition replacement uses the existing coverage checks.

## Sampling

At an original pixel center (x + ½, y + ½), subtract the center expressed in source pixels, then rotate by minus the authored angle. Let u and v be the resulting coordinates and rx and ry the positive half extents in pixels. The rectangle margin is min(rx − |u|, ry − |v|). The ellipse uses the radial margin (1 − √((u/rx)² + (v/ry)²)) × min(rx,ry). A hard mask retains strictly positive margins. A soft mask uses clamp(½ + margin/band, 0, 1). Inversion complements this coverage within the original source. Crop clips even inverted coverage. A center outside the source is valid. Exact quarter turns use their integral sine and cosine.

For hard masks the scanline evaluators compare the original pixel centers in doubled source millionths. They clear coordinate denominators before subtracting centers or applying the strict comparison. Static integers, sampled binary64 values and their immediate neighbours retain their exact values. Hard geometry uses rational clip time and exact affine interpolation for linear and smoothstep segments. For a cubic segment, the existing 56-step binary64 easing solution supplies one progress value, then the affine interpolation is exact. Rotation converts the sampled angle to binary64. Both evaluators reduce it to the nearest quarter turn and evaluate the same sine and cosine series through terms 21 and 20 on the remaining octant. Quarter turns and diagonals have exact directions. The integer predicates normalize the direction vector by its squared length.

Each source row has at most one interior span. Rectangles intersect two strict axis bands. For ellipses, clearing the positive radii gives a quadratic in the column index. Completing the square reduces membership to an integer squared distance strictly below an integer bound. Taking the integer square root of the bound minus one excludes equality and retains the closest interior value. Arbitrary-precision work is per row. Inversion clears the interior span and ordinary masking clears its complement. Retained source alpha keeps its original byte. Positive feather continues to use the signed-distance coverage rule above. The shared [conformance vectors](../../../contracts/media/hard-mask-vectors.json) specify pixel centers, including adjacent binary64 inputs to the raster evaluator.

Color and source blur precede masking. Coverage multiplies the original alpha once, quantized to the nearest byte. Crop is followed by the placement's mirrored and rotated affine transform. In pivot format, the crop edges use the N84 pixel-center rule. If L,T,W,H are the resulting source crop bounds, normalized crop coordinates are ((x−L)/W, (y−T)/H). Subtract the authored crop-relative pivot, apply the signed placement scales in canvas pixels, rotate clockwise, then add the canvas pivot position. Direct manipulation inverts that same map, including the displayed canvas rectangle, source aspect and applicable push displacement. The legacy transform retains its bounding-box positioning. Filtering shaped pictures uses bilinear sampling weighted by alpha. Keyed opacity replaces the static opacity. Applicable fades multiply that alpha once. Push and wipe use their established displacement and clipping rules.

## Composition and output

Track order supplies the accumulated backdrop. RGB is display-referred nonlinear SDR, using normalized component values without linear-light conversion or wide-gamut grading. BMF normalizes its intermediate H.264 media to limited-range BT.601 YUV. The browser uses its decoded canvas RGB. For straight source RGB s, backdrop b and alphas a,d, evaluate B = s for Normal, b×s for Multiply, or 1−(1−b)(1−s) for Screen. The new alpha is a+d(1−a). The premultiplied RGB is a(1−d)s+adB+(1−a)db. Transparent inputs contribute zero premultiplied color. Colored transparent texels cannot contribute to a filtered edge. Accumulate transparent RGBA layers, then flatten once onto the presentation black and draw subtitle blocks. Native mask geometry uses double precision. Translucent blend tiles use float32, and opaque backdrop tiles use the equivalent rounded integer equation. Intermediate layer rasters use RGBA8. Presentation premultiplication uses full-range RGB black. Output uses the selected supported raster, H.264 4:2:0 and the existing stereo mix.

| Path | Supported behavior |
| --- | --- |
| Mounted editor | Static fallback values and shape handles, keyed channels in the existing curve inspector, separate inversion and blend, guarded confirmation, revision-based undo/redo |
| Public HTTP | Discoverable typed operations, verified media admission, scoped revision and digest guards, preview and retryable Apply |
| Canvas draft and reopened playback | Source-space masks and accumulated RGB blend, local guides, standard backing or selectable HD backing preserving aspect |
| Formal BMF multitrack | Video and verified photographs, local-time animated geometry, range exports, existing transition, subtitle and audio stages, up to 2,073,600 output pixels per frame |
| Other execution bindings | Existing revision-pinned feasibility checks require the typed multitrack capability |

Additional numeric parameters can extend the property registry and reuse the sampler, bindings and physical projection. A future mask stack would need distinct ordered owner identities, a defined coverage-combination rule and reviewed migration semantics.
