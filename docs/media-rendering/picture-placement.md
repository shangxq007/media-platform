# Picture placement

A picture placement belongs to one clip. Batch v2 exposes it through `timeline.clip.transform.set` version 2.0. A transform edits the spatial mapping of a sampled picture. Source selection, playback direction, holds, soundtrack and duration use the clip's existing temporal and routing contracts.

## Coordinates and evaluation

Composition and displayed-source origins are the upper left. X increases to the right and Y down. A pixel with integer indices (i,j) has center (i+½,j+½). Both formats store integers in millionths of an axis, a degree or opacity. Positive rotation is clockwise in square composition pixels. Position limits are ±16 composition dimensions, each scale is positive and at most 10, and rotation is in [−180°,180°). A uniform scale multiplies both axes.

For `composition-transform-micro-v2` the additional required object `pivot` contains `xMicros`, `yMicros`, `mirrorX` and `mirrorY`. The pivot lies in the unit square of the **cropped picture, before mirroring**. Position is the composition coordinate of that pivot. Reflection changes handedness without changing scale signs. Aspect lock preserves the ratio of the two base scales during an edit.

Normalized crop edges describe a half-open source rectangle. For source dimension N the first included center index is ceil(N·left−½) and the exclusive last index is ceil(N·right−½). An interval smaller than one pixel with no included center samples one addressable pixel at its leading edge. At rasterization the selected source fills the destination rectangle with dimensions (W·scaleX,H·scaleY) on a W by H composition. This explicit stretch also defines placement when source and composition aspects differ. Source-display orientation and sample aspect belong to media decoding. The authored rotation is applied once after cropping.

For a point q normalized inside the crop, let p be the pivot, P the evaluated position in composition pixels, D the diagonal matrix of destination dimensions multiplied by the evaluated scale channel, M the diagonal mirror signs and R the clockwise rotation matrix. The output point is **P + R D M (q−p)**. The inverse is **p + M D⁻¹ Rᵀ (output−P)**. Canvas pointer coordinates are relative to the displayed composition rectangle. The editor uses its actual CSS width and height. A host's offset, external letterboxing and display scale consequently cancel out.

Source effects, source-space mask and feather run before the spatial mapping. Layer opacity uses the existing opacity curve when authored, followed by fades and transition alpha. Transition push displacements are in composition pixels. Wipes clip in composition space. Each placement has its own transform even when its source and sampled picture are shared.

## Existing revisions and interactive changes

`composition-transform-micro-v1` retains its ten scalar fields, its original raster behavior, and the top-left position of its rotated bounding box. Reading, playback and saving unrelated edits preserve that representation. To convert its position to a center pivot, add half of the rotated rectangle's width and height to the legacy position at the editing playhead. To relocate an existing pivot, map the new cropped-source coordinate through the old transform and use that output point as the new position. Both operations preserve framing at the edit time up to fixed-point rounding.

Position keys remain absolute positions with their existing rational times and interpolation. Moving an animated placement proposes a constant translation of those keys in the same batch. Scale keys multiply the static scales and opacity keys supply absolute opacity. A change of animated scale origin keeps the playhead framing and can alter the trajectory at other times. The inspector describes these changes and requires explicit agreement. Preview and dragging are local or read-only. Confirm submits the exact reviewed batch against its revision and digest. The static reset restores full crop, unit scale, no reflection, zero rotation, centered canvas framing and static opacity.

The format supplies an affine basis for future parameter channels. Perspective, shape warps and generalized animation curves require additional contracts.
