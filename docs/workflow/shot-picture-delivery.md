# Project shot deliveries

Use the project editor’s **Shot placement** selector to choose a registered picture and request a production pass. Reopen the project and choose the delivery to inspect its picture, placement, requested revision and source pins. Preview and Confirm use the project’s existing Batch v2 endpoint.

An authenticated HTTP client lists the same deliveries with `GET /api/tenants/{tenantId}/projects/{projectId}/shot-deliveries`. POST to that collection with an `Idempotency-Key` and a JSON body containing `baseRevisionId`, `baseContentHash`, `placementId` and `pass`. Project WRITE and workflow.execution.start authorize POST. On first admission and exact retry, HTTP 202 returns `{"runId":"<uuid>","admission":"ACCEPTED"}`. This acknowledges the original request throughout the run’s lifetime. Reusing the key with different input returns HTTP 400. Clients retain the acknowledgment if a later read fails. Project delivery listing and run detail require workflow.execution.read in the project scope. GET on the collection returns the supported pass names and the project deliveries. The service resolves the shot intent and previous pin from that immutable revision. Read the collection again to retrieve the completed run’s proposed pin.

For a completed delivery, build one `timeline.clip.shot-rendition.replace` step. Use `request.placementId` as its clip target. Supply `request.shotVersion`, the three `from*` fields from `request.previous`, the three destination fields from `proposed`, and the returned `runId` as `deliveryRunId`. Submit a new batch ID for Preview. A stale base requires review against the new HEAD. Each caller must use the digest returned for its own reviewed batch. Revision history retains the run ID and both pins. The picture delivery is the producing run’s `picture` step.

## MCP review

Authenticate at `POST /api/mcp/media`, initialize the MCP session and discover the tools with `tools/list`. Call `shot_delivery.list` with the project ID. Each completed delivery carries the producing run ID, requested revision and hash, target placement, shot version, and previous and proposed picture pins.

Call `shot_delivery.preview_replacement` with that project ID and the run ID returned by discovery. The tool resolves the project's current timeline HEAD. The returned `delivery.request.baseRevisionId` identifies the workflow's original request. The returned `preview.baseRevisionId` and `preview.baseContentHash` identify the revision used for Batch v2 validation. The response includes the ordered operation and its server-issued Preview digest. Project and workflow read permissions apply to both calls. Reopen the project in the editor to inspect the picture and preview the current placement before Confirm.

## Worker entry points

Workflow admission persists a single production plan and its outbox intent. The process worker runs the existing workflow interpreter on the shot-delivery queue. Launch it with the application Boot jar, Temporal endpoint and namespace, and the worker datasource credentials. The JVM entry is `java -Dloader.main=com.example.platform.runtime.shot.ShotWorkflowWorker -cp <platform-app.jar> org.springframework.boot.loader.launch.PropertiesLauncher`.

The picture activity adapter requires Python, the Temporal SDK and curl. Start it with `python scripts/workflows/shot_picture_worker.py --temporal <address> --namespace <namespace> --api <project-api-origin> --token-file <project-credential-file> --producer <executable>`. The local executable receives an admitted shot request JSON path and an output MP4 path. It must produce repeatable bytes for the same input. The adapter validates the accepted digest, stream and shot identity after uploading to the regular source-media endpoint. Its per-run upload key survives activity retries. The review package includes a reproducible producer and its input scene.

## Experimental, opt-in 2× upscaling of a project source

Select a timed, forward 1× picture under **Shot placement**. Set the exact half-open **Source in** and
**Source out** values and choose **Upscale picture 2×**. The existing delivery endpoint accepts
`pass: "SUPER_RESOLUTION_2X"` with an `enhancement: {start, end}` interval. The input pins the
revision, placement, original artifact digest and selected stream. The editor reads
`GET /shot-deliveries/picture-requirement` in the same project scope with the revision ID,
content hash and placement ID. It shows the placement, any extra picture read after the cut
by an outgoing video transition, and the proposed interval. It preserves an explicitly entered
shorter interval and shows the uncovered range. Admission rejects such a request before creating
a run. Replacement Preview uses the same picture requirement against its own pinned revision.
Admission and delivery discovery do not mutate the timeline. A fresh authorized editor can rediscover the completed result in the
project delivery list and scrub both pictures at the same original source instant. Explicitly
acknowledge the comparison before Preview, then explicitly confirm any replacement. The
original remains in the project. Experimental upscaling is not a quality guarantee.

The first worker implementation accepts short, frame-aligned, zero-origin constant-frame-rate
video with an even square-pixel raster. Requests are at most four seconds. This CPU implementation
also bounds the selected input raster × frame count to 1.6 million pixels. The worker checks the
actual input and output timestamps and geometry and fails closed if it cannot satisfy the request.
There is no resize fallback. The output is a video-only project source artifact. The separate audio
track or route remains the sound authority.

Use the same Batch v2 picture replacement step, with the producing `deliveryRunId` and
`sourceOrigin` set to the delivered interval start. The operation verifies the receipt for the exact
placement and both pins. It subtracts that origin from the clip's source in and out because the
derivative starts at zero. Timeline placement, clip identity and existing independently routed audio
stay unchanged. Preview and Cancel do not write. Ordinary revision CAS, exact Apply replay and
history Undo govern the accepted edit. MCP Preview uses the same source origin and batch service.

To enable the pass, start the existing Python picture worker with `--super-resolution <executable>`.
The executable receives the admitted request JSON, the digest-checked source MP4 and the destination
MP4. A wrapper runs `scripts/workflows/bmf_super_resolution_2x.py` via the installed BMF 0.2.0 Python
3.9.2 runtime, appending the local, pinned `RealESRGAN_x2plus.pth` as the fourth argument. This
implementation uses CPU PyTorch 2.7.1, float32 inference, and the official weight digest embedded in
the adapter. Installation must provide PyTorch in that runtime and FFprobe on the worker path.
The worker accepts the adapter's machine-readable output receipt only if the source and destination
digests and range match. The worker log retains model, weight and runtime provenance without making
them part of the project API or public operation.
