---
metadata_schema_version: 1
document_id: "architecture-current-product-execution-paths"
title: "Current Product Execution Paths"
artifact_type: "ARCHITECTURE_DOCUMENT"
domain: "architecture-governance"
authority_class: "NORMATIVE_SUPPORTING"
lifecycle_state: "ACTIVE"
acceptance_state: "ACCEPTED"
owner: "architecture-governance"
document_version: "1.0"
created_at: "2026-11-15"
last_reviewed_at: "2026-11-15"
review_cadence_days: 30
supersedes: []
superseded_by: []
canonical_contracts: ["api", "schema-intent"]
source_of_truth_domains: ["architecture", "api-contracts", "database-schema"]
retention_class: "PERMANENT"
generated: false
generated_by: null
do_not_edit: false
requires_explicit_approval: false
blocks_v5: false
---

# Current Product Execution Paths

Every statement here is **CURRENT** and verified against source, executable contracts and accepted
contracts. Source code, controller/DTO definitions, migration bytes and guards remain the authority
for implemented behaviour; this page only names the current paths so agents stop rediscovering or
re-implementing them. Historical reports and dated reviews are not evidence for these statements.

## Storyboard planning and adoption

Project planning versions preserve narrative scenes, spatial setting references, shot intents and candidate pins. The mounted workspace, authenticated project HTTP and MCP use the same planning and N88 proposal services. Explicit confirmation invokes the existing Operation batch transaction. Updated inputs are reviewable per placement. Formal output is a separate request for an exact revision. [Authoring, provenance and time conventions](storyboard-interchange.md)

## Formal render paths

1. **Ordinary (full) render** is `POST /api/render-jobs`
   ([RenderJobSubmissionController](../../../applications/platform-app/src/main/java/com/example/platform/config/render/RenderJobSubmissionController.java)).
   The request carries only `revisionId`, `extent`, `outputFormat` and `profile`; tenant and initiator
   come from the authenticated context. An optional `Idempotency-Key` header is honoured.
2. **Incremental render** is `POST /api/incremental-render/plans`
   ([IncrementalRenderController](../../../applications/platform-app/src/main/java/com/example/platform/config/render/IncrementalRenderController.java)).
   It converges on the same `RevisionRenderSubmissionService` acceptance chain.
3. **MCP media tools** (`McpMediaToolsController`) call the same application services for revision
   queries, clip Operations, render submission, job reads, delivery and Artifact access. They never
   choose a provider, graph or backend.

## First Render end-to-end scenario

4. First Render exercises the production path end to end. It owns **no** production Controller,
   orchestration service, database table, workflow type or idempotency store. The retired
   `/api/first-render/**` probe route is absent from production source and is protected by
   [the architecture guard](../../../scripts/check-architecture-drift.sh). The
   [verification launcher](../../../scripts/dev/verify) delegates the scenario to the
   [isolated render stack](../../../scripts/dev/_local_validation/render_stack.py).
   Follow [First Render](../../testing/first-render.md) for prerequisites and output checks.

## Planning, binding and execution authority

5. **C20 determinism, C21 cache hook and C22 incremental replanning are formal planning/binding
   capabilities**, accepted in the roadmap-20 RenderPlan/RenderGraph contract. They are implemented
   through the render planning/binding services, not as experimental side paths.
6. **The formal worker and Artifact Authority are the only execution-submission system.** Render owns
   job transitions, history and final-output acceptance; native Execution owns fenced
   attempts/completions; Artifact owns commit and fencing; Storage owns bytes; Temporal owns scheduling,
   retry and cancellation. No compatibility or shadow execution adapter exists.
7. **Check the selected engine before diagnosing missing captions.** The
   [repository architecture rules](../../../AGENTS.md) assign hard subtitle burn-in to the
   formal FFmpeg provider. This responsibility is still open for the packaged runtime. The pinned
   [FFmpeg provider](../../../providers/ffmpeg-provider-module/src/main/java/com/example/platform/ffmpeg/FfmpegCpuProvider.java) does
   not register `subtitle.rasterize` because the bundled binary lacks `drawtext`.
   [The runtime test](../../../providers/ffmpeg-provider-module/src/test/java/com/example/platform/ffmpeg/FfmpegClosedLoopIntegrationTest.java)
   compares its filter inventory with registration. A font on the host cannot add that capability.
   For editable captions follow the saved revision through
   [materialization](../../../modules/rendering/render-module/src/main/java/com/example/platform/render/domain/renderplan/DefaultRenderMaterializer.java),
   [BMF lowering](../../../providers/bmf-provider-module/src/main/java/com/example/platform/bmf/BmfCpuTranscodeLowerer.java) and
   [multitrack composition](../../../providers/bmf-provider-module/src/main/python/gbmf_v1/multitrack.py).
   Check the [subtitle scenario](../../testing/first-render.md) against the downloaded master.
8. **`render_submission_idempotency` is the single formal render-submission idempotency table**
   ([V1__baseline.sql](../../../applications/platform-app/src/main/resources/db/migration/V1__baseline.sql)). The
   retired `first_render_idempotency` table and its generated jOOQ classes no longer exist.

## What is not an entry

Legacy render create/start, pipeline-incremental, cache presign, outbound-copy, the old direct
`/api/timeline-git/render-jobs` creation path and the `/api/first-render/**` probe are removed. Do not
re-introduce compatibility adapters, shadow authorities or provider selection in public APIs; the
architecture guards enforce these boundaries.
