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
modify PVE, external deployment systems, production configuration or production secrets during local foundation work.

Canonical `main` is the only long-lived branch. Remote history keeps only `main`. One agent writes at
a time; concurrent integration on one branch or worktree is forbidden.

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

Before changing infrastructure, trace the supported entry, owning input, consumers, generated outputs and recovery path. Change the owner, regenerate projections and show that a failed update preserves the last usable set.

1. Consult the [capability map](docs/architecture/ARCHITECTURE_AND_CAPABILITIES.md), decisions and current handoff. Before feature work or adding a file, helper, type, table, configuration, enum, state, interface, operation, queue or workflow capability, search aliases, migrations, tests, callers and available unintegrated receipts. A missing hit is inconclusive. Resolve stale links and pending work with the evidence custodian. Trace the active entry to its writer and check versions, permissions and receipts.
2. Show the Owner the paths, symbols, consumers, tests and owners to reuse, exact changes, reasons for additions, risks and verification. Obtain explicit confirmation once per feature before edits. Existing approval covering that plan counts. Feature approval grants no publication, external action or inference. Reconfirm material changes to scope, authority, contracts or side effects.
3. Change each fact at its owner. Never add a competing writer or shadow registry, extend a retired writer or hand-edit generated results. Preserve immutable history through forward migrations, regenerate affected projections and verify parity. Keep independent authorization, validation, idempotency and receipt checks.
4. Reuse domain IDs and typed states and actions for closed sets. Keep open extension identifiers versioned and stable wire values at the boundary. Separate business decisions from translated labels, deployment values and prompts. Prefer existing generated jOOQ fields for ordinary access. Avoid universal constant holders and forwarding layers without a distinct responsibility.
5. Isolate retired paths. Move affected callers only within scope, preserve compatibility and test refusals. Escalate unresolved ownership before touching that path. At handoff link evidence, distinguish local, reviewed, integrated, published and deployed results and refresh only authorized indexes.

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

For storage-intensive work use the [supervised launcher](docs/dev/verify.md#storage-admission)
with [storage admission](scripts/dev/storage_guard.py). Check free capacity, existing reservations,
incremental peak and the applicable reserve before allocating scratch. Stop the affected operation
on refusal. On exit or restart reconcile reservations and retained resources under the
[storage lifecycle policy](docs/governance/review-evidence-packaging.md). Deletion requires specific task authority.

- L1: affected compile, targeted unit tests and affected guards.
- L2: PostgreSQL/provider/Artifact/application integration tests through the controlled launcher.
- L3: real API, Temporal, Worker, FFmpeg, browser and media-result end-to-end.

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
