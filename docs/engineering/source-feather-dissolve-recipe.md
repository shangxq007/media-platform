# Composable source feather and dissolve

At a shared video cut the editor can expand a versioned source feather recipe into four existing Batch v2 operations. The registered cross dissolve preserves the outgoing picture using its ordinary source handle. The incoming clip receives its ordinary source-space mask, position keys and scale keys. The initial incoming framing comes from its saved transform. The ending scale and canvas offsets control the push-in without changing crop, source mapping, placement, or audio routing. These channels remain independently editable after reopening.

Position keys anchor the top-left of the rotated bounds. The recipe builds those bounds in composition pixels from the saved scale, rotation and authored canvas aspect, then subtracts half their growth. X and Y are converted back using their own canvas dimensions. With no requested offset, the center stays fixed throughout the linear push-in to within fixed-point position rounding. A requested end offset translates the center in canvas axes, independent of the incoming rotation.

The preset defaults are in `transition-compositions/source-feather-dissolve.v1.json`. Preset selection changes those data values. It does not select an alternate renderer or an alternate operation pipeline. There is no required template object in the committed Timeline.

Authorized clients list project-scoped presets at `GET /api/render/projects/{projectId}/timeline/transition-composition-recipes`. They submit a pinned content hash, batch UUID, preset ID, outgoing and incoming clip IDs, and optional setting overrides to `POST /api/render/projects/{projectId}/timeline/revisions/{revisionId}/transition-composition-plan`. The returned canonical candidate and the ordered Batch v2 request/digest are read-only. Clients re-preview and confirm that exact batch using the ordinary Batch v2 entry points.

## Picture contract

- Let `x = (column + 1/2) / nativeWidth` on the uncropped decoded source raster. The normalized edge `e` is sampled by exact linear interpolation and holds before and after its authored clip-local key interval.
- Feather width `F` is the full width in millionths of the original picture, within 0–500000. With zero width, `x < e` keeps the source pixel and equality stays outside. This is the existing N78-F2 strict pixel-center rule.
- With positive width use `h = min(F / 2, e, 1 - e)` after converting width to a normalized fraction. A nonzero `h` gives coverage `clamp((e + h - x) / (2*h), 0, 1)`. At endpoints where `h` is zero, use the hard rule. The symmetric band narrows at the picture bounds so the first and last keys fully close and open the mask.
- Quantize coverage to a byte with half-up rounding, then multiply source alpha by that coverage with half-up rounding. Apply ordinary source color operations, including blur when present, before the mask. Apply crop, scaling, position and other normal clip transforms to the masked picture. The ordinary dissolve's uniform alpha multiplies the incoming coverage and the outgoing handle is composited underneath. The dissolve's duration and the two framing endpoints use the existing exact timeline clock.
- Chrome and BMF sample the same source-grid mask. Their resampling and delivery encoding may produce small differences on the output raster. Output crops and range exports do not reset the authored mask or framing clock.

The recipe applies at an eligible same-track cut with forward 1× video and available outgoing picture handle. It does not replace existing incoming mask or framing keys. The ordinary mask editor exposes feather width and allows a width-only edit without rewriting animation, clip timing or routing.
