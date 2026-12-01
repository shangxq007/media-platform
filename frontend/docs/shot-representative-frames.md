# Representative source frames

The shot-label editor reads a frame when a clip is selected on a verified saved
revision. The read is independent of label loading, draft edits and saves. It
does not create a Timeline revision, edit command, Artifact or execution job.

The authenticated project read resolves the saved revision and verifies its
snapshot hash. It resolves the exact clip and uses its Artifact ID, immutable
content digest, selected video stream and rational trim. The source bytes pass
through the same verified Artifact read used by the timeline preview. No
composited timeline pixels, user-supplied timestamps or latest-version lookup
are involved.

The sample is the exact midpoint of the half-open source range
`[trimStart, trimEnd)`. It is expressed on the zero-based source playback
clock. Zero on that clock is the earliest timed audio or video stream start
in the asset. The probe reads each stream's integer `start_pts` and rational
`time_base` and compares their products as exact fractions. Attached cover
images and non-A/V streams do not set the playback origin. The selected
video keeps its original offset from a leading audio stream, so a midpoint
before the first video frame is unavailable. If a timed stream has no exact
start, inspection returns unavailable rather than guessing from the rounded
`format.start_time`. For a video-only stream with time base `1/12288` and
first PTS `1024`, a midpoint of `1/24` maps to native tick `1536` exactly.

Inspection uses the selected stream's decoded presentation order and exact
stream ticks. It displays the last frame with a presentation timestamp at or
before the sample, up to the next frame's timestamp. For the last frame its
decoded duration determines the exclusive end. A frame already on screen at
an unaligned trim start can have a timestamp before that start. A one-frame
aligned trim such as `[1/24, 2/24)` samples at `1/16` and displays the frame
at `1/24`, not the next frame. The response returns the requested sample
and the decoded frame's native PTS as separate, reduced rational numbers of
seconds. It verifies the extracted image's PTS before returning it.

A missing source, undecodable or unsupported stream, missing presentation
timing, resource limit, or unsupported still image produces an explicit
failure with no replacement image or timestamp. The bounded decoder uses the
same local sandbox as source upload probing. No native process diagnostics,
source paths or credentials are returned to the browser. A new selection,
revision or closed editor retires the previous request, even if the editor
subsequently returns to the same clip.

## Scoped local suggestion trial

The optional editor action sends only a pinned representative PNG and a
fixed classification prompt to the workstation model. The server authenticates
the project scope, rereads the exact revision and checks the snapshot hash,
then resolves the verified asset digest, stream and trim. It checks the native
PTS, time base and SHA-256 of the actual PNG against the three owner-approved
fixture images and the visible image digest. No project, clip, source filename,
role annotation or expected answer is included in the model request.

The trial is closed by default. Setting the trial tenant and exact approved
model digest enables it for that tenant and those same three verified images
only. The sole outbound endpoint is loopback Ollama at 127.0.0.1:11439. Use
`OLLAMA_NO_CLOUD=1`. The adapter accepts the pinned `qwen2.5vl:3b` model
only and strictly validates its JSON result against the platform labels or
INSUFFICIENT_EVIDENCE. The latter is not OTHER. Provider payloads do not leave
the adapter. A single frame can be insufficient for roles that need context.

The editor ties every response to the current revision, displayed image and
request lifetime. It hashes the Base64-decoded PNG bytes after the image
loads and enables analysis only on a digest match for the current frame read.
A legacy response that omits evidence remains browse-only. The image and its
two timestamps appear after load with no model controls. Malformed evidence
is a read error, not a legacy response. A mismatch removes the image and offers a fresh read. Retiring a read also
retires pending verification and any suggestion. The verified digest is what
the editor submits, and the server independently rechecks the frame.
Inspecting or skipping changes no draft. Accept and Correct
make explicit changes to the local draft only. Save uses the existing label
version, conflict resolution and exact retry rules. No Timeline edits are
performed by the trial.
