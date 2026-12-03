# Editable picture channels

The semantic Batch operation `timeline.clip.picture-channels.set` version 1.0 changes named channels on one explicitly selected video or verified still placement. Preview and Confirm use the same pinned revision, ordered operation, candidate hash and digest as the other clip edits. Each named channel replaces its key list. Omitting a channel preserves its ownership, key IDs and serialized fields. Empty keys explicitly clear that channel and restore its static fallback. One key holds throughout the placement.

| Channel | Key value | Static fallback |
| --- | --- | --- |
| POSITION_X, POSITION_Y | Signed integer millionths of the composition width or height, from −16 to +16 composition dimensions | Authored position |
| ZOOM | Positive integer millionths, multiplying both base scale axes | Multiplier 1 |
| SCALE_X, SCALE_Y | Effective axis scale in millionths, from 1 to 10,000,000 | Authored scale on that axis |
| ROTATION | Clockwise unwrapped microdegrees, from −3,600° to +3,600° | Authored static rotation |
| OPACITY | Finite scalar from 0 to 1 | Authored opacity |

A marked V2 transform places its pivot at the animated composition coordinates. Legacy transforms use their original rotated-bounds anchor. The sampler applies the existing source effects and source-space mask, crops the source, reflects about the cropped-source pivot, scales, rotates and places the picture. Opacity replaces the placement opacity and multiplies source alpha, clip fades and transition visibility. Independent placements have distinct bindings even when they read the same media.

Uniform zoom must keep both effective axes between 0.000001 and 10. Independent scale and uniform zoom cannot coexist. The inspector can explicitly clear zoom and generate both effective axis curves, multiplying each key by the corresponding base scale with one final rounding to a millionth. The conversion participates in the pending review. Aspect locking uses a captured pair of positive axes and a common constrained factor. Rotation interpolates the signed authored numbers. For example, 170° to 190° crosses +180° clockwise. 190° to 550° describes a complete clockwise revolution.

## Clocks and interpolation

Authored time is a rational number of seconds. For timeline time T and placement start S, the local animation clock reads T − S. The source mapping independently chooses a decoded sample using the source trim, playback rate, direction or held position. The export range's first presentation time is part of the original timeline. Changing output rate changes the sampled instants.

Keys strictly increase within the half-open placement. Each channel accepts up to 16 keys. An interval owns its outgoing easing, and the last key carries the implicit linear default. Before the first and after the last key the value holds. At an exact key the authored value wins. Between two keys the evaluated progress p determines value a + (b − a)p. Hold uses zero progress until the destination. Linear uses elapsed fraction t. Smoothstep uses t²(3 − 2t).

A cubic Bézier starts at (0,0) and ends at (1,1). Its four integer controls use millionths with 0 ≤ x1 ≤ x2 ≤ 1 and both progress coordinates bounded. The evaluators bracket the solution of x(u) = t on [0,1] for 56 binary64 bisections and evaluate y(u). This handles zero endpoint derivatives. Intermediate geometry keeps double precision through the affine transform. Pixel sampling uses pixel centers, premultiplied bilinear color and one 8-bit quantization. Shared numerical vectors are in `contracts/media/picture-channel-vectors.json`.

## Persistence and compatibility

The canonical binding uses the existing automation path and owner. Position, zoom, independent scales and rotation belong to the placement. Opacity belongs to its basic video effect. The value type `picture-scalar-local-v1` identifies local keys. An outgoing cubic stores four control integers after the interpolation name. Reading untouched legacy documents preserves their original absolute Position, uniform Scale and Opacity clocks and original renderer projection. In a mixed placement consumers convert legacy timestamps to local time while reading. Changing a channel uses its existing ID and preserves key IDs at matching times. Exact no-op replacement retains the saved bytes.

Moving a placement with new channels preserves local time and translates any absolute sibling picture keys with the placement. A start trim shifts surviving local times, preserving the original timeline phase. Trims which remove keys are rejected. Split of an animated placement requires redistributing keys or subdividing an interval and is rejected during planning in R1. Reverse and freeze change source sampling independently. Source replacement retains placement ownership and requires the replacement to pass upright square-pixel admission.

The physical execution plan carries a bounded list of authored keys. The BMF adapter evaluates those keys as output packets arrive. Raster work uses 32-row tiles and one output image per packet. The planner rejects animated extents above 2,073,600 output pixels per frame. Composition and range boundaries retain the existing output-grid admission rules. Key times may fall between output samples.

A future numeric mask edge can reuse the exact clock, outgoing interval descriptor and scalar evaluator. Its owner would remain the source mask and its values would use native-source width. A future implementation would need a versioned binding, bounds, browser sampling and executable adapter admission for that property. Current mask, crop, pivot, mirror and color fields keep their existing contracts.
