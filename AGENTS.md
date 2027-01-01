# AGENTS.md — Canonical Repository Instruction Authority

This file is the canonical repository instruction authority for the repository root and all
descendants. It states durable, cross-module governance only. Task branches, candidate SHAs,
acceptance gates, evidence paths and runtime session details belong to the current owner task
record and its external evidence package, never here.

## Authority and precedence

1. System and developer instructions have highest precedence.
2. Explicit user instructions override repository instructions; the task-scoped user/owner instruction
   for the current task wins over durable repository guidance.
3. Root `AGENTS.md` is the sole canonical repository instruction authority for Codex. No other
   repository instruction entry, nested override or tool adapter is active.
4. If instructions conflict, follow the higher-scope authority. For unresolved repository conflicts,
   stop implementation, record a governance finding with the exact paths and statements, and resolve
   the conflict before resuming the affected work. Do not conceal conflicts through silent edits.

## Effective Owner decisions and task authority

The current Owner decisions are indexed in
[`docs/governance/OWNER_DECISIONS.md`](docs/governance/OWNER_DECISIONS.md). That index is the
single durable decision register. Consult its applicable entries directly.

Before a governed or safety-sensitive task:

1. Read the effective Owner decisions and record the applicable decision IDs in the task evidence.
2. Read the root instructions and check for conflicting repository entry points.
3. If an older architecture/governance document conflicts with a current Owner decision, report the
   exact conflict and follow the current decision; do not silently restore the older path.
4. Do not infer broader authority from a failed Agent run or from an old task record.

For a new core model or material shared-contract change, record the applicability and evidence required by [OD-032](docs/governance/OWNER_DECISIONS.md#od-032-applicability-and-evidence) before freeze. For cross-domain version dependencies and selective updates, apply [OD-033](docs/governance/OWNER_DECISIONS.md#od-033-dependencies-and-updates).

Task records contain the frozen Git baseline, authorized scope, required real gates, independent
review scope, and stop conditions. A task may not widen its own authorization.

## Current product and execution facts (CURRENT)

These are navigation facts; source, executable contracts and accepted ADRs remain the authority for
behaviour and semantics. Deeper detail lives in
[docs/architecture/current/architecture-entrypoint.md](docs/architecture/current/architecture-entrypoint.md).

- Formal full render submission is `POST /api/render-jobs`; incremental render submission is
  `POST /api/incremental-render/plans`. Both converge on one revision-pinned submission service.
- MCP media tools and the React render workbench call those same formal application services; they
  never re-derive planning, binding, provider or completion semantics.
- Refused legacy: `/api/first-render` probe routes are retired. First Render remains only an
  automation/E2E scenario exercised through the formal entries.
- `render_submission_idempotency` is the single formal render-submission idempotency table. Render
  owns the job lifecycle and final-output acceptance; Artifact owns commit/fencing; native Execution
  owns fenced attempts/completions; Temporal owns scheduling. No second execution authority exists.
- Timeline changes only through Operation. Revision CAS and identity consistency are mandatory.
- C20 determinism, C21 cache hook and C22 incremental replanning are formal planning/binding
  capabilities, not experiments.
- Subtitle burn-in is executed by the formal FFmpeg provider (hard subtitles only). Full multilingual
  subtitle management remains a future product capability.
- The current execution architecture is frozen: see
  [execution architecture principles](docs/architecture/current/execution-architecture-principles.md).

## Repository and worktree governance

Use one owned branch and one linked worktree per active task unless the owner explicitly authorizes
another topology. Never develop features directly on canonical `main`; keep `main` clean except
during explicitly authorized serialized integration.

Freeze an exact candidate commit and tree before verification; any later history change requires
renewed verification. Integrate accepted candidates by fast-forward only unless explicitly
authorized. Preserve dirty, unique or owner-created work before any cleanup or retirement.

Do not use `git reset --hard`, `git clean`, wildcard deletion, force branch deletion, destructive
batch cleanup, manual ref updates, rebases, squashes or cherry-picks unless the owner task explicitly
authorizes the operation and evidence proves preservation and scope.

Do not fetch, pull, push, publish, deploy or mutate remote refs unless explicitly authorized. Do not
modify PVE, GitOps, production configuration or production secrets during local foundation work.

Canonical `main` is the only long-lived branch. Remote history keeps only `main`.

For authorized parallel work, one coordinator records the pinned base, dependencies, allowed paths
and ownership of each contract and generated output. Treat each bounded subtask as one task with
one writing agent, its own branch and a separate linked worktree. Parallel edits require disjoint
paths and semantic ownership. Serialize overlapping work and wait for required inputs to freeze.

The coordinator serializes shared Git operations and local candidate assembly. Never bypass locks
or integrate concurrently on one branch or worktree. Review each frozen change, then independently
review and retest the exact assembled commit and tree. Parallel work grants no integration,
publication or deployment authority.

## Architecture, API, security and domain authority

Source code, executable contracts, controller/DTO definitions, migration bytes, package metadata and
architecture guards are authoritative for implemented behaviour. Accepted ADRs and canonical-contract
documents are authoritative for accepted semantics. Generated diagrams, inventories and reports are
derived evidence, never authorities.

Do not modify the frozen platform kernel, stable SPI, Product, Timeline, ExecutionJob/ExecutionTask/
ExecutionCommand, execution lifecycle, StorageRuntime, ProductRuntime, ProducerRuntime or Flyway V1
semantics unless the owner task explicitly authorizes governance alignment for that authority.

Do not introduce Artifact Runtime, a new graph runtime, compatibility or shadow-authority paths,
provider-owned platform contracts, or provider/backend/environment/storage-provider identity in
public APIs. Public platform contracts may expose provider-neutral capability identity/version,
input/output contracts, supported media/assets, execution mode, summarized eligibility/availability,
estimated cost/quota, cancellation/retry characteristics and Application/Template Workflow
compatibility. Provider IDs, manifests, ExecutionBackend and WorkerRuntime identities, worker nodes,
internal registry topology and provider-specific configuration schemas remain internal unless a
separate owner decision authorizes a distinct internal/admin contract.

The Capability Registry is the authority for capability registration and internal provider
resolution. Applications and Template Workflows depend only on platform Capability Contracts and
never redefine provider/backend semantics.

Every API endpoint must enforce canonical authenticated tenant/workspace scope. Free-form tenant or
workspace identifiers are never an authority override. Never expose signed URLs, local filesystem
paths, credentials or private environment dumps in public responses or evidence.

## Repository root

Reserve the root for repository instructions and overview, supported entry points, required
discovery files and directories with current consumers. Reuse existing locations. Follow the
[root admission rules](docs/development/canonical-baseline.md#repository-root) for additions,
renames, type changes and retirement. Document owner, consumer, placement and verification.
Review the exact policy and tests in the same change. Retire obsolete entries. Keep generated
output in ignored build locations and private inputs, caches, handoffs and reports out of Git.

## Reuse before feature work

1. Consult the [capability map](docs/architecture/ARCHITECTURE_AND_CAPABILITIES.md), decisions and current handoff. Before feature work or adding a file, helper, type, table, configuration, enum, state, interface, operation, queue or workflow capability, search aliases, migrations, tests, callers and available unintegrated receipts. A missing hit is inconclusive. Resolve stale links and pending work with the evidence custodian. Trace the active entry to its writer and check versions, permissions and receipts.
2. Show the Owner the paths, symbols, consumers, tests and owners to reuse, exact changes, reasons for additions, risks and verification. Obtain explicit confirmation once per feature before edits. Existing approval covering that plan counts. Feature approval grants no publication, external action or inference. Reconfirm material changes to scope, authority, contracts or side effects.
3. Change each fact at its owner. Never add a competing writer or shadow registry, extend a retired writer or hand-edit generated results. Preserve immutable history through forward migrations, regenerate affected projections and verify parity. Keep independent authorization, validation, idempotency and receipt checks.
4. Reuse domain IDs and typed states and actions for closed sets. Keep open extension identifiers versioned and stable wire values at the boundary. Separate business decisions from translated labels, deployment values and prompts. Prefer existing generated jOOQ fields for ordinary access. Avoid universal constant holders and forwarding layers without a distinct responsibility.
5. Apply OD-007 before the first supported production baseline. Keep one current format. A development fixture alone creates no compatibility duty. Name the consumer, evidence, scope and exit for each exception. Preserve supported contracts, actual history, applied migrations, uncertain effects, accounting and recovery. Test rejection without side effects. Escalate unresolved ownership before touching that path. At handoff link evidence, distinguish local, reviewed, integrated, published and deployed results and refresh only authorized indexes.
6. For materialized media use Artifact as the sole identity and lifecycle owner. Pin the exact Artifact, digest, stream and source range in edits. Keep creative intent and clip IDs independent and preserve historical pins. Do not add a parallel registry, writer, resolver, authorization path or dual-ID contract. Reuse typed media facts, sandbox probing and authorized Operation, Render and Delivery paths. See [OD-040](docs/governance/OWNER_DECISIONS.md#od-040-materialized-media) and the [capability map](docs/architecture/ARCHITECTURE_AND_CAPABILITIES.md).
7. Extend the existing owner first. Trace consumers, dependencies and pending integrations. Prefer packages within an existing project. One Gradle project may host multiple Spring Modulith application modules. Preserve each module’s public interfaces, allowed dependencies, write authority and tests. Justify a separate project with a real consumer and a tested distribution, reuse or isolation requirement. Follow the [module placement rules](docs/development/canonical-baseline.md#module-placement-and-repository-layout).
8. Use Operation for edits and pin Revision for replay. Storage owns bytes and placement. Delivery authorizes retrieval. Reuse the graph algorithms, BMF and FFmpeg providers, typed contracts, Worker management and binding. Capability documentation, compatible registration, Worker readiness and user permission are distinct. Pin one eligible implementation per node. A projection cannot grant rights, quote unsupported costs, run work or charge.
9. [OD-041](docs/governance/OWNER_DECISIONS.md#od-041-retirement-and-preservation) requires explicit Owner authorization to revive a retired system.

## Change-scope discipline

Keep each task inside its authorized scope. Do not expand a documentation, governance, test or
feature task into unrelated cleanup. Do not modify production source, tests, build files, application
configuration, database migrations or runtime behaviour unless explicitly authorized. Do not weaken,
disable, bypass or relabel tests to pass a gate. Prefer existing services and contracts after
inspecting the current code.

## Verification and delivery

Use the repository verification entry [scripts/dev/verify](scripts/dev/verify) and its L1/L2/L3
levels; the definitions live in [docs/dev/verify.md](docs/dev/verify.md). Run `preflight` before heavy
or integration work and do not start full E2E when a required environment precondition is absent.

- L1: affected compile, targeted unit tests and affected guards.
- L2: PostgreSQL/provider/Artifact/application integration tests through the controlled launcher.
- L3: real API, Temporal, Worker, FFmpeg, browser and media-result end-to-end.

Retire callers, registration, exclusive code, fixtures, tests, dependencies, CI selectors,
configuration, generation, docs and capability rows together. Transfer unique assertions to the
surviving owner. Correct obsolete guards and acceptance assumptions at source. Verify discovery,
negative controls and preserved history. Run `python3 scripts/dev/verify guards`, the
[affected checks](docs/dev/verify.md) and the real user journey on the frozen version.

Choose the narrowest L1/L2/L3 checks that prove the change and its consumers. Expand uncertain
impact conservatively. Verify selectors, guards and failure propagation. Empty selections and
missing current evidence cannot pass. Record justified non-applicability. Run equivalent checks
once per compatible context while preserving distinct assertions and mandatory fresh tests.
Keep scenarios outside production ownership and use formal Render submission for E2E.

Default to verified, immutable shared images, dependencies and eligible build outputs.
Bind artifacts to the candidate, effective inputs and actual role. Isolate writable state.
Run required checks afresh. On a missing or invalid mandatory supply, stop the affected step
before expensive work. Never silently pull, reload, fully copy or rebuild the environment.
A full independent rebuild requires a documented purpose, applicable authority, a measured
reservation and cleanup. A normal output miss rebuilds only the affected tasks.
Follow the [reuse and isolation rules](docs/dev/verify.md#reuse-and-isolation).
Report actual reuse, fresh execution, peak allocation, elapsed time, retained bytes and delayed recovery.

Before storage-intensive work, run the [supported preflight](docs/dev/verify.md#storage-admission)
and use the [storage-aware launcher](scripts/dev/storage_guard.py). Declare evidence, recovery
inputs and task-private scratch. Check live capacity, outstanding reservations, incremental peak
and the protected reserve. Reserve before allocation. Reuse verified immutable inputs and preserve
required isolation. On success, failure, interruption or restart, reconcile retained objects and
reservations, verify actual space returned and stop unexplained repeated growth. Remove only
verified disposable objects under applicable task-specific authority. Preserve protected and
uncertain data. Use a retention allowlist. At each exit automatically reconcile and reclaim
eligible, predeclared scratch owned by that run. A missing allowlist entry alone grants
no permission to delete. Reconcile interruptions at the next supervised start. Follow the
[storage lifecycle and recovery policy](docs/governance/review-evidence-packaging.md#storage-lifecycle).

Run `python3 scripts/dev/verify preflight --level l1 --json` for L1 and
`./gradlew regenerateJooqSchema` for authorized jOOQ regeneration with approved PostgreSQL inputs.
Use the supervisor's existing state across worktrees. If admission is unavailable, stop allocation.

Record commit, tree, command, exit code, tool versions and log locations. Never call cached or reused
results fresh; label overlapping evidence. Governance-only changes must not claim product or runtime
validation.

Before finalizing a governed task, record current branch, HEAD, tree, worktree status, applicable
instruction inventory, exact changed paths, commands/results and the final candidate SHA and parent.
Stop at explicit blockers, destructive or irreversible actions, unresolved authority conflicts or
missing owner decisions.

## Evidence and secrets

Use the [review evidence packaging and retention policy](docs/governance/review-evidence-packaging.md) for portable review packages, verifiable restoration and end-of-task storage accounting. Record the applicable Owner decisions and authority for any retirement.

Do not place credentials, secrets, private environment dumps or hidden reasoning in repository files
or evidence. Evidence must be sufficient to verify scope, hashes, commands and outcomes without
unrelated private data.

## Instruction governance guard

Keep only the root `AGENTS.md` as the repository entry for Codex. Do not add alternate instructions,
overrides or per-tool copies. Historical reports and product Agent contracts have no authority over
repository work. The [instruction guard](scripts/governance/check-instruction-governance.py) and its
self-test run through `scripts/dev/verify guards`. They check the instruction inventory, precedence
and contradictory rules independently of product runtime behaviour.
