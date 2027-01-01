# Owner Decisions — Effective Authority Index

> **Status:** ACTIVE. This is the single index of current Owner decisions.
> Historical architecture documents do not automatically override these decisions.
> Task-specific scope and exceptions live in the current Owner task record, not here.

| ID | Decision | Status | Scope | Exception / condition |
|---|---|---|---|---|
| OD-001 | Canonical Timeline is the only editing authority for time-based works. Untimed documents own their structure and independent revision commands. | ACTIVE | Product, Web, Agent, MCP, rendering | None. |
| OD-002 | Timeline changes only through canonical Operation. Document commands cannot write Timeline and must preserve equivalent authorization, explicit adoption, CAS and replay. | ACTIVE | All editing entry points | Migration/repair tooling requires explicit Owner approval. |
| OD-003 | Revisions preserve CAS, idempotent replay and deterministic identity. | ACTIVE | Operation apply, Revision persistence | No silent retry or non-CAS write. |
| OD-004 | BMF is the preferred provider for new media-graph processing. | ACTIVE | New audio/video graph capabilities | Existing FFmpeg functionality is preserved; no implicit fallback. |
| OD-005 | Formal path is RenderPlanning → PhysicalPlanning → ProviderBinding → Temporal → Provider → Artifact/Delivery. | ACTIVE | All render features | No parallel RenderJob or independent mix task. |
| OD-006 | AudioMix is formal domain semantics, not a browser/provider-local configuration. | ACTIVE | Timeline, Preview, BMF | Provider may compile it, not redefine it. |
| OD-007 | No compatibility layer is added solely for pre-production historical data. | ACTIVE | Domain/API evolution | Owner-approved migration is the exception. |
| OD-008 | One task has one writing Agent and a bounded, explicit scope. | ACTIVE | Task execution | A separate read-only reviewer is allowed. Each separately assigned subtask has one writer, branch and worktree. Parallel work requires disjoint write scopes, isolated resources and satisfied dependencies. One coordinator arranges independent review, serializes integration under OD-009 and reruns combined tests. |
| OD-009 | Git integration, push and protected-work cleanup require explicit Owner authorization. | ACTIVE | Repository/worktrees/remote | Fast-forward only unless explicitly authorized. |
| OD-010 | Independent review and real E2E evidence are required for product acceptance. | ACTIVE | Product tasks | A review session with no verdict is not APPROVE. |
| OD-011 | Embedded video audio participates only through an explicit Canonical AudioRoute. | ACTIVE | Multi-video timelines | No implicit mixing of all video sources; explicit route avoids double-counting. |
| OD-012 | Canonical composition uses a versioned, fixed-point, resolution-independent space. Canonical Operation authors aspect and transform. Render requests specify a separate compatible output raster. | ACTIVE | Timeline, NLE preview, planning and native projection | Unsupported composition, raster and effect semantics fail closed. |
| OD-013 | Authored composition aspect is a reduced exact positive rational. Presets resolve to that value, and a verified source display aspect can initialize it as a fixed value. | ACTIVE | Timeline, NLE, render admission | Preview and output require an exact compatible raster. A canonically valid ratio can have no supported output. |
| OD-014 | Agent, MCP, frontend, external applications and Workflow consume stable semantic Query and Operation contracts. Generic invocation retains domain-specific semantics. | ACTIVE | Semantic interface direction | This decision does not authorize broad interface implementation. |
| OD-015 | BMF is preferred for multi-capability media analysis as well as rendering. | ACTIVE | Media analysis direction | Future analysis uses shared decode, safe frame reuse, independent sampling, typed observations, independent result commitment and selective reuse. |
| OD-016 | Platform-owned Workflow semantics coordinate Query, Analyze, Generate, Plan, Apply, Render, Evaluate, Review and Delivery. Temporal provides durable execution infrastructure. | ACTIVE | Workflow direction | Workflow definitions and native execution graphs retain distinct boundaries. |
| OD-017 | Future Parameter Channels, keyframes, automation and Auto Reframe build on exact composition and authored temporal semantics. | ACTIVE | Dynamic parameter direction | Scope and implementation require a separate Owner task. |
| OD-018 | Use one PostgreSQL application database with domain schemas, one write owner for each business state, one Flyway chain and one jOOQ generator. Preserve cross-domain local transactions. | ACTIVE | Persistence and execution | API, Worker, migration and read-only access have distinct privileges. |
| OD-019 | Codex freezes and pushes the task candidate. ChatGPT independently reviews the remote source and retained evidence. | ACTIVE | Candidate delivery | Owner acceptance and integration require separate authorization. Add no new machine architecture gates at this stage. |
| OD-020 | Preserve the canonical applied V1 and upgrade it through V2. Transition the known historical V1 into an independently initialized target in isolation. | ACTIVE | G2.2 database lineages | Match both catalog and history. Shared rollout requires separate authorization. |
| OD-021 | Binding evaluates exact capability support and interoperability across the plan, then applies a deterministic versioned policy. Prefer BMF among legal choices and honor explicit restrictions. | ACTIVE | #22, Restore, Worker Fabric | A replacement Worker must execute the pinned implementation and distribution. Provider substitution requires a new binding. |
| OD-022 | High-frequency media analysis prefers local pretrained models. External API capabilities complement the same platform execution foundation. Optimize sharing, fusion and sampling only under preserved semantics and result ownership. | ACTIVE | Media Analysis Foundation and performance measurement | Model weights, versions, licenses and hardware remain open. OD-015 governs observations and independent result commitment. |
| OD-023 | Extensible creative definitions give each Transition, Effect and Animation a platform-owned semantic identity, version, typed contract and capability requirements. | ACTIVE | NLE Core R1 | Authored instances pin the definition. Definition discovery and UI availability are separate from executable capability. |
| OD-024 | Unified parameter channels bind an instance identity and a definition-owned parameter key to its typed constant or authored dynamic value. | ACTIVE | Temporal editing | OD-017 and the existing exact time and interpolation contracts govern future keyframes, tracking and procedural sources. |
| OD-025 | Declarative creative compositions combine versioned primitives and parameters into reusable effects and transitions. | ACTIVE | Creative composition | Presets configure primitives. Composition describes creative meaning and providers implement it through the existing execution foundation. |
| OD-026 | Creative Packs distribute declarative presets, resources and typed compositions, with separately admitted executable implementations where required. | ACTIVE | Creative distribution | A pack update preserves references and meaning in existing revisions. |
| OD-027 | Creative semantic conformance requires that each implementation reproduce platform-defined parameter, geometry, timing and interpolation semantics. | ACTIVE | Provider admission | OD-021 governs feasibility and selection. Unsupported semantics require explicit rejection. |
| OD-028 | Use the [review evidence packaging and retention policy](review-evidence-packaging.md). | ACTIVE | Task evidence, corrections, independent review and Owner handoff | Retain verified originals and supply every decisive input on first delivery. |
| OD-029 | Keep creative semantics platform-owned. Bind operator contents and stage-specific placement to physical execution. Select CPU, compute, hardware decode and hardware encode independently. | ACTIVE | BMF planning, Worker admission, reproducibility and operator verification | GPU execution requires a measured implementation and explicit transfer and loss handling. [Execution guide](../architecture/current/bmf-operator-execution.md) |
| OD-030 | Authorize a workspace-scoped, authenticated native Worker administration API and mounted page. Installed support, local disclosure, central versioned approval, current acknowledgement and atomic admission are separate decisions. | ACTIVE | Direct enrollment, on-host limits, Temporal routing and fenced native execution | Physical placement remains internal. Delegated pools may advertise aggregate eligibility and own farm placement. [Operator guide](../architecture/current/native-worker-administration.md) |
| OD-031 | Use independently invocable, versioned results as the native capability boundary. Compatible formats, geometry and stage limits qualify a binding. Keep per-frame kernels provider-local. Administration assesses exact offers and grants each binding independently. | G-BMF-R1-F2 V2 | Adopted for native Workers; future placement and new contracts require separate decisions. |
| OD-032 | Before freezing a new core model or a material change to a shared contract, compare its semantics with relevant mature open-source implementations and published standards. Adopt compatible conventions and record justified differences and interoperability limits. | ACTIVE · Owner approved | All shared domains, including creative authoring, editing, camera, scene, assets, analysis, generation and workflows. | The platform owns identity, intent, versions, authorization, adoption and canonical editing. See the applicability and evidence rules below. |
| OD-033 | Trace consequential cross-domain relationships in both directions through typed references to exact versions. Each domain retains ownership of its facts. Identify the affected uses and the reason to review. Require an explicit, selective, authorized update of adopted work. | ACTIVE · Owner approved | Shared dependencies, creative plans, production inputs, observations and renditions, adoption, revision-specific use and export. | Preserve historical bindings and receipts. New upstream versions may prompt review. Production and editing require their own commands. Extends OD-001–003, OD-014–018, OD-026 and PROVENANCE_LINEAGE_V1. |
| OD-034 | Plan audit storage from task start, preserve unique and sealed evidence and its restoration closure, and retire verified duplicate materializations or private scratch within explicit authority. Distinguish actual filesystem recovery, estimates and transfer reduction. | Integrated · G-AUDIT-STORAGE-R1, 84205e79 | Local verification, audit retention and Owner handoff | Implements [the evidence storage policy](review-evidence-packaging.md) with OD-009 and OD-028. Historical cleanup remains bounded by its Owner mandate. |
| OD-035 | Delegate by action. Initial eligibility covers scoped reads of stored evidence, saving drafts, preparing proposals, preview with any review write declared, and waiting for human review. Start only individually authorized, version-pinned, bounded local production steps with no egress. Inspect or cancel only expressly delegated runs. | ACTIVE · Owner approved | Built-in and external agents, under OD-014, OD-016 and OD-033. | Require explicit human authorization for adoption, generic edits, Undo/Redo, final export and external publication. Exclude these from autonomy. Without narrow enforcement, withhold the action and hand off to an authorized person. Never substitute broad project WRITE. |
| OD-036 | Obtain separate egress and cost consent before sending. Specify recipient, processing location, purpose, exact data or versions, permitted classes, duration, invocation limit and cost ceiling. Consent may enumerate a bounded batch. Local reuse requires unexpired in-scope authorization. | ACTIVE · Owner approved | Transfers and charges, including free outbound traffic for egress consent. | Renew approval for a changed recipient, wider scope, increased budget or extra charge outside consent. Reconcile unknown outcomes before any new submission. This policy grants no transfer or purchase. |
| OD-037 | Fence and alert on unresolved jobs. Only the restricted reconciliation service verifies original ledger evidence, exact holder-bound proof of non-send or authoritative job-specific provider evidence. Preserve matching-job, idempotent settlement. Timeout, empty replies or process exit alone cannot prove physical termination. | ACTIVE · Owner approved | Unknown execution outcomes. On-call staff may inspect scoped redacted state, receipt references, occupancy and last-check time, initiate verification, isolate and escalate. | No staff access to raw keys or proofs. No forced success, manual capacity release, resubmission, refund or publication. |
| OD-038 | Creators can author and resume workflows on the Web, independently or with help. A person can take over a proposed change and edit its reviewable difference. Keep manual editing independent. | ACTIVE · Owner approved | Web, page AI, personal Agent, MCP and HTTP use the same versioned definitions and permissions. Separate view layout, workflow control and rendering. | Use typed edits and optional templates with roles and parameters. Retire independent Recipes and programmable authoring languages. Keep creative choices in versioned content. |
| OD-039 | Retire the independent Marketplace and cross-content Production Sets. Preserve private collections, team sharing and independent delivery by revision. | ACTIVE · Owner supersession | Preserve project-owned shots, camera setups, motion, storyboard occurrences, renditions and their exact dependencies under OD-033. Only confirmed operations change the edit. | A shared reference grants no additional rights to inspect, adapt, redistribute, pay, execute or publish. Rebind local permissions, credentials and budgets. |
| OD-040 | [Materialized media](#od-040-materialized-media) use Artifact identity. | ACTIVE · Owner supersession | Supersedes separate MediaAsset and AssetVersion identity for materialized content. |
| OD-041 | [Retirement and preservation](#od-041-retirement-and-preservation) | ACTIVE · Owner supersession | Internal pre-production formats, authorities and packaging | Preserve protected consumers, records and effects. |

### OD-041 Retirement and preservation

SUPERSEDES only the presumption of permanent support for internal development formats in earlier
acceptance requirements. Apply OD-007 until the first supported production baseline. OD-040's
historical verification rule still protects real pins, original bytes and unresolved references.
Keep OD-020, all applied migrations, revision CAS, replay, undo, comparison, restore as new history,
creative versions, scoped access and single settlement. A fresh empty store cannot prove absence.

Keep OD-038 through OD-040. SUPERSEDES requirements to retain platform GraphQL, alternate
Product or Producer writers, dedicated cluster paths or independent scheduler, cloud resource,
composite resource, config and datasource projects. Preserve proven scheduling, recovery, retry
and reference obligations at their owners. The application owns configuration and the default jOOQ
context. Keep non-cluster Workers, real authentication, independent distribution boundaries and
versioned creative assets. This decision sets scope. It does not certify implementation or delivery.
Reintroduction needs a new explicit Owner decision.

### OD-040 Materialized media

Artifact owns admission, immutable content identity, provenance and lifecycle. Storage owns bytes
and placement. A new content version has its own Artifact linked to its predecessor. Edits identify
the exact Artifact and digest, stream and source range. Only authorized, reviewed Operation changes
can retarget a clip. As with OpenTimelineIO clips and media references, occurrence identity and
source ranges are distinct from media identity. A locator alone cannot reconstruct a scoped pin.
Verify historical bytes in their original format and isolate any unresolved link. See the
[capability map](../architecture/ARCHITECTURE_AND_CAPABILITIES.md) and [verification entry](../dev/verify.md).

### OD-033 dependencies and updates

Record relation type, direction, scope, logical identity, immutable version and available digest. Distinguish actual membership in a selected revision, original adoption evidence, later association and uncertain ancestry. Explain changed dependencies at the most specific provable level. Separate potential impact, observed failure and alternative availability. Scope discovery to current grants. Keep proved historical paths readable under those grants. Make selective updates through the existing review, concurrency, mutation and receipt owners. Derived lookup structures must disclose scope, consistency and rebuild strategy. A project-wide graph, conversion of all legacy records and automation of production are independent decisions.


### OD-032 applicability and evidence

Record **New comparison** when semantics, units, identity, persistence, interchange, versioning or dependency ownership materially change. Select references for the problem. Inspect primary definitions, schemas and serialized examples. Record the upstream revision, source path, assumptions, tested observations and open questions. For each material mapping identify the current owner, direction, conditions, fidelity, decision, example or test and remaining loss. Distinguish feasibility, implemented conversion and measured round trips. A consequential invariant needs an independent expected value or a negative test.

Record **Reuse** with a link and the assumptions that still hold. Revisit affected rows when a new consumer, upstream change or observed loss invalidates them. Record **Outside scope** with one sentence for work that leaves shared contracts intact. Existing domains are revisited when touched or when evidence warrants it. Ordinary choices use existing task authorization. Authority conflicts and irreversible choices use existing escalation rules.

Preserve source rights and provenance. Assess licensing and attribution for copied code, redistributed fixtures or new dependencies. Study alone confers no runtime, transfer or installation permission. OD-001–003, OD-014, OD-018 and OD-023–028 retain their respective authorities.

## Creative project direction and older decisions

OD-001–003 and OD-014 govern manual and assisted adoption. OD-004–006, 011–013, 015–016 and 021–022 govern render, analysis and source feasibility. OD-017 and 023–027 give the basis for versioned creative definitions and reusable compositions. See the [creation roadmap](../architecture/governance/project-state/creation-roadmap.md) for the adopted delivery order and the [capability review](../architecture/governance/project-state/creation-capabilities.md) for implemented limits. OD-007–010 and 018–020 continue to apply across these paths.

The September decision digest includes conversation-only choices, alternatives and historical replacements. The private task ledger reconciles its 131 IDs to current records or open questions. Of 131 distinct definitions, 24 align with effective principles, 66 have partial support, 11 have a changed boundary or priority, 2 are explicitly superseded and 28 lack current evidence. An older proposal alone grants no product, publication, infrastructure or model-use authorization. In particular, the early BMF proof of concept has been overtaken by OD-004/015/021. The preference still requires legal binding. Cost evidence, rights checks and project access retain their domain owners.

## Change control

- IDs are stable and never reused for a different decision.
- Superseding a decision requires a new ID and an explicit `SUPERSEDES` note.
- Agents must report conflicts with this index instead of silently choosing an older document.
- Product/API/security/database exceptions require an explicit Owner decision; an Agent may not
  self-authorize them.

## N91-F1 integration and N92–N94 review state

The 2026-12-05 Owner dispatch approved the exact N91-F1 main fast-forward and the four N92–N94 review refs. The local model and CPU approvals were limited to the dispatch's original media and finite execution budget. OD-032, OD-033 and OD-034 apply. The three milestones are candidates for independent assessment. Their scope and remaining evidence reside in the joint delivery receipt.

The Owner accepted the independent CHANGES_REQUIRED conclusion and authorized F1 on the existing joint branch. The original four reviewed revisions remain historical anchors. The F1 image and query grants apply only to the explicitly approved local inputs and finite call counts. Integration requires a separate Owner decision after independent review.
