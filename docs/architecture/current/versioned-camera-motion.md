# Versioned camera setups and shot motion

N91 adds project-owned authoring inputs to the N74–N90 shot workflow. A solo editor can reuse a station, scrub an animated shot, produce a preview and explicitly choose one placement for adoption. The integrated product baseline is N90-F1. G-AUDIT-STORAGE-R1 integrated the evidence policy on top of it. The N91 task-branch receipt identifies the reviewed source.

## Ownership and identity

| Record | Authoritative owner | Identity and downstream use |
|---|---|---|
| Camera setup | Project creative version library | Project-scoped UUID, revision and SHA-256 of the typed definition. Stores reference origin/frame, base camera-to-frame pose, scale declaration and perspective optics. |
| Shot motion | Same append-only library | Independent UUID and immutable revision. Pins a setup revision and one shot ID. Authoring a second move or a second shot can reuse the same station. A new revision or archival head preserves every old pin. |
| Board intent and candidate | N90 storyboard library | A versioned intent may pin a motion. Resolution verifies the shared shot ID and exact duration. Candidate identity also fixes verified artifact bytes, stream, usable window and any producing run. |
| Production, rendition, placement | N75 workflow admission, Artifact, N88 proposal and Timeline respectively | Admission fixes the evaluated samples and manifest digest. A successful upload creates a discoverable rendition. Preview and Confirm target an explicit occurrence and actual clip. Captions, track routing, retiming and 2D transforms remain editable on Timeline. |

The N90 board stores whole immutable versions and gives its embedded records board-local identity. Reusing those records for a station would bind a second board to the first board's lifetime. V9 uses one typed creative-version table for both independent definitions, the existing fingerprint utility, authenticated project authorization and compare-and-append revisions. Source bytes continue through the Artifact and Storage services. The current impact response traverses the pinned motion/setup dependencies and current board heads. Historical use and split/restore lineage remain in the revision-specific storyboard trace. A plan write never schedules production or edits the timeline.

## Frame, optics and time

The author names a reference frame with a virtual origin. Coordinates are right handed, +X right, +Y up and camera forward −Z. Local column vectors compose as T·R to the frame. The view inverts this transform. Translation is in authored metres. UNKNOWN_PHYSICAL_SCALE means the frame has no verified correspondence to physical metres. All inputs in this contract are authored. Measured and estimated tracking or calibration require their own provenance, units, uncertainty and synchronization before conversion. Physical accuracy and focus distance are unknown.

A square-pixel centred perspective gate defines width and height in mm. Focal length in mm yields horizontal and vertical angles 2 atan(gate/(2 focal)). Display fits the active gate and the preview producer requires a 16:9 gate. Independent contradictory FOV, shift, skew and distortion parameters are rejected on saved definitions. Exposure, focus blur, aperture stops and lens distortion are unsupported. The principal point of the W×H image is ((W−1)/2,(H−1)/2) in pixel-centre coordinates.

Times are reduced rational seconds. Each channel has up to 2048 strictly increasing nonnegative keys within the authored duration, including the end pose. Empty channels use station defaults. A nonempty channel holds its endpoints and interpolates linearly for position and focal length. Rotations use normalized XYZW quaternions, shortest-arc SLERP, normalized linear blending at absolute dot ≥ 0.9999995 and a deterministic W,X,Y,Z first-positive sign at exactly half a turn. Signs encode the same rotation. Authors who need a full turn must add intermediate keys. Shortening the shot past an existing key requires editing that key first.

A pinned manifest includes both revisions and digests, the frame and setup, curve keys, clock, projection, evaluation algorithm and fidelity entries. The manifest digest covers this closure, including limitations. Pose and lens projection refer to exact authored intent. The rendered landmark study approximates a scene. Source tracking quality and real calibration are unknown. N74 camera-shot.v1 retains its existing shot ID, linear millimetre endpoints, horizontal FOV in millidegrees and canonical duration fingerprint. Converting a hint to a new setup requires choosing a gate and recording that authored choice in a new revision.

| Clock | Anchor and examples |
|---|---|
| Output → timeline | A range export starts at its pinned revision time R. At output time u, T=R+u. Both ranges are half-open. |
| Timeline → rendition | TimelineSourcePlayback.cursor delegates to canonical MediaClip. A clip at 9/2 with selected source [1/2,3) maps T=5 to source 1 at normal speed, 3/2 at 2× forward when that window is valid, or 2 at 2× reverse. A hold at 5/4 always maps to 5/4. Reverse begins at the exclusive source-end cursor and decoded sampling uses the preceding available frame. |
| Rendition → shot | Registered camera previews anchor shot zero to source zero. At R=5, u=1/4 in the normal placement above, the shot sample is 5/4. Other footage can have a known source cursor and unknown shot alignment. Board panel offsets and mutable plans confer no synchronization. |
| Shot → preview frames | Frame n samples n/24, on [0,duration). Production accepts 1–240 complete frames. Authoring and read-side sampling also expose the end pose. |

## Authoring and exchange

Open the board editor, select a shot and open **Camera and lens editor**. Choose or create a station, save motion keys at exact times and inspect the spatial view and through-camera markers. **Bind saved motion to shot draft** followed by **Save board** records a planning change. **Produce camera preview** submits a separate job. Use **Check preview delivery**, attach the rendition to the saved intent, then save the board. In the placement trace choose the actual clip, select the resulting candidate, omit the other occurrences and review the shared proposal before confirming.

Under the authenticated project prefix, POST camera-assets accepts one definition. A minimal independent HTTP request body is shown below.

```json
{"title":"Doorway","cameraSetup":{"frameId":"studio","scale":"AUTHORED_METRIC","positionM":{"x":0,"y":0,"z":0},"orientation":{"x":0,"y":0,"z":0,"w":1},"gateWidthMm":36,"gateHeightMm":20.25,"focalMm":35}}
```

Use the returned pin in shotMotion.setup. POST camera-assets/{id}/versions includes If-Match with the quoted expected version. GET camera-assets/{id}/versions/{v}/sample accepts digest and exact time, for example 5/7. The manifest and impact routes use the same pin. Authenticated MCP tools camera.list/create/read/revise/sample/manifest/impact use the same services. POST shot-deliveries/camera-preview takes the motion pin and an idempotency key. GET shot-deliveries/placement-clock takes baseRevisionId, baseContentHash, placementId, rangeStart and outputTime. Source digest checks, workflow admission and timeline editing retain their existing permission boundaries.

The existing N75 picture activity handles the pinned camera input through a locally configured producer. The packaged adapter defaults to the included camera executable. A worker fleet serving this queue needs consistent producer capability and available OpenCV and H.264 encoding. A mixed historical worker fleet has not been validated. Platform owns version and clock semantics. The provider projects the evaluated samples, encodes H.264 and registers verified bytes using its run's idempotency key. The four authored landmarks are procedural test scenery. They give depth cues and a repeatable preview, with no physical lighting, occlusion mesh, optical distortion or motion blur.

The executable OpenCV adapter exports one sampled ideal pose, a physical reference gate and a square-pixel raster to native FileStorage YAML. For a world-to-camera rotation R it writes t=−R·centre, changing optical axes to +Y down, +Z forward. Import reconstructs centre, orientation, clock, focal length and frame from the declared fields. It refuses incompatible fit, shifted principal point, skew, distortion and missing provenance. Absolute scene scale remains unknown when declared unknown. A series of poses alone cannot recover the input animation keys.

```sh
python3 scripts/interchange/opencv_camera.py export manifest.json evaluation.json view.yml
python3 scripts/interchange/opencv_camera.py import view.yml
```

## Interoperability and losses

OD-032 classification is **New comparison** for versioned curves and the executable OpenCV exchange. N90's pinned comparative inventory contains primary definitions, samples and full commit references. N91 checked the corresponding license terms and OpenLensIO document title. [Pinned specifications and executable examples](storyboard-interchange.md)

| Upstream revision and maturity | Representation and rights | Decision or conversion loss |
|---|---|---|
| OpenUSD 72d7fe3b8e67, published UsdGeom implementation | UsdGeomCamera and xformOpOrder. Tomorrow Open Source Technology License 1.0 with separately listed components. | Honour stage units, up axis, transform stack and timeCodesPerSecond. Camera aperture/focal length in tenths of a scene unit need both scale and gate. Offsets and arbitrary transform stacks exceed this slice. |
| SMPTE RIS OSVP CamDKit 1.0.1, 0362321d0372 | BSD-3-Clause toolkit, static/dynamic examples and generated schemas. The repository uses OpenTrackIO in published schema/tool names and OpenTrackingIO in its README. These are industry reference materials. | Ordered transforms, timing source and quality matter. Convert Z-up, +Y-forward tracking only with an explicit frame registration and clock anchor. Simple Euler-to-quaternion conversion loses turn counts. |
| OpenLensIO model, same pinned repository | PDF filename v1-0-1, title page **Version 1.0.0, 17 February 2025**. Project toolkit licence is distinct from claims about a standalone publication. | Distortion direction, overscan and principal/distortion centre have physical meaning. N91 refuses unsupported calibration rather than generating measurements. |
| Blender 7236b0c1dec0, production DCC | GPL project source. Camera data, animation drivers and object transform are separate. | Evaluate sensor fit, aspect, shift and dependencies first. Baked samples lose constraints, curves and drivers. |
| glTF 2.0, 9c901fa53d79, published Khronos specification | Khronos specification copyright and document-specific terms. Implementations and samples have separate licences. Perspective yfov is vertical radians, node transforms compose along parents. | Centred gate plus aspect maps to yfov. Physical gate/focal pair, focus, and cubic tangents cannot be reconstructed from yfov alone. |
| Alembic 2ebcd3c27dca, implemented cache format | BSD-3-Clause. CameraSample, ordered XformSample and time sampling. | Convert aperture cm to mm, resolve sample timing. Baked cache samples do not identify original authored keys. |
| OpenCV 44d43ef1f137, executed with OpenCV 4.13.0 | Apache-2.0. FileStorage, Rodrigues, projectPoints and per-model distortion parameters. | Centred ideal projection and rigid pose round-trip under explicit gate and raster. Calibration, lens coefficients and unknown physical scale are not inferred. |
| COLMAP 950bddb2a43a, reconstruction implementation | BSD-3-Clause. World-to-camera pose, per-camera model and reconstruction coordinates. | Recover centre as −Rᵀt. Require scale/coordinate ties before physical claims. Other camera models need measured residuals. |
| OpenTimelineIO 802d79bf2d92, implemented editorial interchange | Apache-2.0. RationalTime, TimeRange and external media references. | Carry explicit time origin, clip range and rate. Timeline endpoints alone do not identify shot zero or reconstruct camera intent. |

## N92 and later consumers

N92 can pin a scene and dependency closure alongside the camera manifest, register the scene frame and units, then project the same depth controls at the same times. The resulting shaded rendition goes through the same candidate and single-placement confirm flow. N93 can consume a motion manifest plus text while reporting each camera requirement as exact, approximate, unsupported or unknown. A later splat renderer additionally needs reconstruction scale, view coverage and occlusion validity. A missing scene binding, calibration or unsupported lens effect must stay visible in the resulting fidelity report. The current review covers procedural perspective previsualization.

## Editing and save recovery

The camera panel keeps separate drafts for the reusable setup and shot motion. Save or discard each independently. Revising a setup leaves the motion on its original setup revision. The sampled pose and through-camera view use that pinned setup. Set a typed key at its shot-local time or discard the input before moving the playhead. An outstanding asset or binding read locks both editors. Cancel the read to keep editing the previous selection. Save or discard outstanding work before switching shots, boards, revisions or closing the panel.

A successful save returns the authoritative asset ID, version and digest immediately. If the library list then fails to refresh, **Retry camera list** repeats the read and keeps any subsequent edits. A competing revision retains the losing local draft. A lost save response leaves the outcome unknown. Inspect the saved revisions before resuming editing. Title matches alone cannot establish which request created an asset.
