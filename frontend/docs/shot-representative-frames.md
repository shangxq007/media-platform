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
