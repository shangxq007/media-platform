> Historical instructions. The preview upload, two-step execution and old smoke commands
> have retired. Use [the supported verification entry](../dev/verify.md) and the
> [current capability map](../architecture/ARCHITECTURE_AND_CAPABILITIES.md). These notes grant no deployment authority.

# DEV-RESUME.0 — Current Development Status

**Updated:** 2026-07-07
**Branch:** integration/vs1
**Commit:** 11769df

---

## Current Status

| Component | Classification |
|-----------|---------------|
| Control Plane | **READY** |
| Execution Plane | **PARTIAL** |
| FFmpeg Runtime | **BOOTSTRAPPED** (temporary) |
| FFmpeg Provider Config | **ENABLED** |
| Worker Strategy | in-process submit fallback |
| Artifact Metadata | **PENDING VALIDATION** |
| Artifact Output File | **NOT VERIFIED** |
| Preview Render E2E | **NOT COMPLETE** |
| OpenCue Integration | **NOT STARTED** |

## Important Clarification

**The FFmpeg runtime in platform-api is a temporary preview bootstrap strategy.** It exists to validate the minimal render execution and artifact output path before introducing OpenCue-based distributed worker scheduling. It must not be treated as the final production render architecture.

Long term:
- platform-api = control plane only
- render-worker-ffmpeg = dedicated execution image
- OpenCue = distributed scheduler

## Key Facts

- Terminal success status: **COMPLETED** (not SUCCEEDED)
- Create-only endpoint does NOT execute jobs
- Canonical execution: `POST /api/v1/render/jobs/{id}/execute`
- Smoke script: `scripts/smoke/render-execution-smoke.sh`

## Next Tasks

1. **RENDER-EXECUTION-PREFLIGHT-FIX.0** — Fix false positives, terminal status
2. **ARTIFACT-OUTPUT-VALIDATION.0** — Prove real artifact output
3. **ARTIFACT-ACCESS.0** — Define safe artifact access
4. **OPENCUE-WORKER-EXECUTION.0** — Move to OpenCue scheduling
5. **FFMPEG-RUNTIME-SPLIT.0** — Remove FFmpeg from platform-api

## Open-source Capability Reference

See [Open-source Capability Extension Blueprint](../architecture/blueprint/open-source-capability-extension-blueprint.md) for candidate tool evaluation and technology selection.

## Spring MVC Route Registration Blocker (2026-07-08)

REAL-MEDIA-INPUT.0 is PARTIAL. Upload/content endpoints return 404 despite being in compiled JAR.
See [Debug](../render/spring-mvc-route-registration-debug.md)

Do not continue REAL-MEDIA-INPUT.0 feature expansion.
Recommended next task: SPRING-BOOT-CLASSLOADER-DEEP-DIAG.0

## Outbox Boundary Review (2026-07-08)

OUTBOX-BOUNDARY-REVIEW.0: COMPLETE. Current outbox is CLEAN (no routing leakage). Module is MIXED (job orchestration co-located).
See [Outbox Boundary Review](../architecture/eventing/outbox-boundary-review.md)

Recommended next: OUTBOX-LIGHTWEIGHT-REDESIGN.0 or SPRING-BOOT-CLASSLOADER-DEEP-DIAG.0

## Outbox Module Separation (2026-07-08)

OUTBOX-MODULE-SEPARATION.0: COMPLETE. PlatformJob/PlatformTask orchestration moved to coordination subpackage.
See [Outbox Module Separation](../architecture/eventing/outbox-module-separation.md)

## Event Contract (2026-07-08)

EVENT-CONTRACT.0: COMPLETE. Platform event contract defined with naming convention, taxonomy, envelope, and payload guidelines.
See [Event Contract](../architecture/eventing/event-contract.md)

Recommended next: OUTBOX-RELAY-SPI.0 or OUTBOX-LIGHTWEIGHT-REDESIGN.0

## Outbox Relay SPI (2026-07-08)

OUTBOX-RELAY-SPI.0: COMPLETE. OutboxRelay and EventDeliveryProvider interfaces defined. Current behavior preserved.
See [Outbox Relay SPI](../architecture/eventing/outbox-relay-spi.md)

Recommended next: OUTBOX-LIGHTWEIGHT-REDESIGN.0 or CAMEL-OUTBOX-RELAY-POC.0

## Event Subscription Model (2026-07-08)

EVENT-SUBSCRIPTION-MODEL.0: DESIGN_ONLY. EventSubscription and DestinationRef models defined. Routing kept outside outbox.
See [Event Subscription Model](../architecture/eventing/event-subscription-model.md)

Recommended next: EVENT-SUBSCRIPTION-SPI.0 or WEBHOOK-DELIVERY-PROVIDER.0

## Event Subscription SPI (2026-07-08)

EVENT-SUBSCRIPTION-SPI.0: INTERFACES_ONLY. 14 types in outbox.subscription package.
See [Event Subscription SPI](../architecture/eventing/event-subscription-spi.md)

Recommended next: WEBHOOK-DELIVERY-PROVIDER.0 or DELIVERY-ATTEMPT-MODEL.0

## Route Registration Fix (2026-07-08)

SPRING-BOOT-CLASSLOADER-DEEP-DIAG.0: COMPLETE. Root cause: Dockerfile copied JAR to wrong path.
REAL-MEDIA-INPUT.0: COMPLETE. Upload and content endpoints working.

Recommended next: TIMELINE-RENDER-MVP.0 or cleanup diagnostic code

## Timeline Render MVP (2026-07-08)

TIMELINE-RENDER-MVP.0: COMPLETE. Existing infrastructure supports timeline-based rendering.
See [Timeline Render MVP](../render/timeline-render-mvp.md)

Recommended next: BASIC-EFFECTS-DSL.0 or TIMELINE-GIT-PLANNING.0

## Basic Effects DSL (2026-07-08)

BASIC-EFFECTS-DSL.0: DOCS_ONLY. 7 MVP effects defined (trim, scale, crop, fade, volume, textOverlay, colorAdjust).
See [Basic Effects DSL](../render/basic-effects-dsl.md)

Recommended next: FFMPEG-FILTERGRAPH-COMPILER.0 or SUBTITLE-DSL-ASS.0

## FFmpeg Filtergraph Compiler (2026-07-08)

FFMPEG-FILTERGRAPH-COMPILER.0: COMPLETE. Existing infrastructure supports effect compilation.
See [FFmpeg Filtergraph Compiler](../render/ffmpeg-filtergraph-compiler.md)

Recommended next: SUBTITLE-DSL-ASS.0 or TIMELINE-GIT-PLANNING.0

## Subtitle DSL (2026-07-08)

SUBTITLE-DSL-ASS.0: DOCS_FIRST. Existing infrastructure supports subtitle rendering.
See [Subtitle DSL](../render/subtitle-dsl-ass.md)

Recommended next: TEXT-OVERLAY-SECURITY.0 or TIMELINE-GIT-PLANNING.0

## Text Overlay Security (2026-07-08)

TEXT-OVERLAY-SECURITY.0: COMPLETE. FFmpeg command argv-based, no path exposure, ASS escaping partial.
See [Text Overlay Security](../render/text-overlay-security.md)

Recommended next: ASS-GENERATOR-MVP.0 or TIMELINE-GIT-PLANNING.0

## ASS Generator MVP (2026-07-08)

ASS-GENERATOR-MVP.0: CODE_AND_TESTS. ASS escaping hardened, resource limits enforced.
See [ASS Generator MVP](../render/ass-generator-mvp.md)

Recommended next: SUBTITLE-RENDER-SMOKE.0 or TIMELINE-GIT-PLANNING.0

## Subtitle Render Smoke (2026-07-09)

SUBTITLE-RENDER-SMOKE.0: SMOKE_VERIFIED. Subtitle burn-in, escaped text, Unicode all passed.
See [Subtitle Render Smoke](../render/subtitle-render-smoke.md)

Recommended next: TIMELINE-GIT-PLANNING.0 or FONT-MANIFEST-RENDER-INTEGRATION.0

## Timeline Git Planning (2026-07-09)

TIMELINE-GIT-PLANNING.0: DOCS_ONLY. Revision model, diff, patch planned.
See [Timeline Git Planning](../timeline/timeline-git-planning.md)

Recommended next: TIMELINE-REVISION-MODEL.0 or TIMELINE-REVISION-API.0

## Timeline Revision Model (2026-07-09)

TIMELINE-REVISION-MODEL.0: EXISTING_INFRASTRUCTURE. Model already implemented.
See [Timeline Revision Model](../timeline/timeline-revision-model.md)

Recommended next: TIMELINE-REVISION-API.0 or TIMELINE-RENDER-BY-REVISION.0

## Timeline Revision API (2026-07-09)

TIMELINE-REVISION-API.0: EXISTING_API_VALIDATED. API already exists at /api/v1/render/projects/{projectId}/timeline/revisions.
See [Timeline Revision API](../timeline/timeline-revision-api.md)

Recommended next: TIMELINE-RENDER-BY-REVISION.0 or TIMELINE-DIFF-MVP.0

## Timeline Render by Revision (2026-07-09)

TIMELINE-RENDER-BY-REVISION.0: PARTIAL. Endpoint exists but tenant context issue blocks validation.
See [Timeline Render by Revision](../timeline/timeline-render-by-revision.md)

Recommended next: TIMELINE-RENDER-BY-REVISION-FIX.0 or TIMELINE-DIFF-MVP.0

## Timeline Render by Revision Fix (2026-07-09)

TIMELINE-RENDER-BY-REVISION-FIX.0: PARTIAL. Tenant context fixed, revision API working, render blocked by parser issue.
See [Timeline Render by Revision Fix](../timeline/timeline-render-by-revision-fix.md)

Recommended next: Fix TimelineRevisionRenderService parser, then re-validate
