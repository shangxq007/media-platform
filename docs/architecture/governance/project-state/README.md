# Project State — Repository Canonical Project Memory

Status: MUTABLE GOVERNANCE INDEX SET (v1, bootstrap revision 2)
Location: `docs/architecture/governance/project-state/`
Persisted by: PROJECT_ARCHITECTURE_STATE_V1 CONSOLIDATED GOVERNANCE BOOTSTRAP REVISION 2

Start with the [Owner decisions](../../../governance/OWNER_DECISIONS.md) and the
[capability map](../../../../ARCHITECTURE_AND_CAPABILITIES.md). In the mutable registry,
REJECTED statements are historical. RESOLVED items may record cancellation. Neither state
establishes implementation or approval. Read validation status on the tested subject.

## 1. Why project-state exists

The repository is the durable project-memory authority. Long-running
conversation memory is a convenience cache, not project authority. A future
Codex session must be able to read the repository and answer "where
are we, what is closed, what is next, which architecture is adopted, which
technologies are adopted vs POC vs reference, what was consciously deferred,
which validation projects prove the platform" without depending on
conversation history.

This directory is the machine-navigable entry point for that recovery.

## 2. Canonical memory principles (V1)

- REPOSITORY_IS_CANONICAL_PROJECT_MEMORY_AUTHORITY_V1
- CONVERSATION_MEMORY_IS_A_CONVENIENCE_CACHE_NOT_PROJECT_AUTHORITY_V1
- DISCUSSION_ADOPTION_IS_DISTINCT_FROM_REPOSITORY_PERSISTENCE_V1
- CURRENT_STATE_INDEX_IS_MUTABLE_BUT_HISTORY_IS_GIT_VERSIONED_V1
- ARCHITECTURE_DECISIONS_HAVE_STABLE_IDS_V1
- ROADMAP_STATUS_MUST_REFERENCE_CONCRETE_REPOSITORY_EVIDENCE_V1
- DEFERRED_WORK_MUST_BE_EXPLICITLY_INDEXED_NOT_LEFT_TO_MEMORY_V1
- VALIDATION_PROJECTS_ARE_FIRST_CLASS_GOVERNANCE_ARTIFACTS_V1
- TECHNOLOGY_CANDIDATE_IS_DISTINCT_FROM_ADOPTED_ARCHITECTURE_DEPENDENCY_V1
- REPOSITORY_STATE_MUST_DISTINGUISH_ADOPTED_PERSISTED_DEFERRED_AND_POC_V1

Conversation memory exists and is useful as temporary working context; it is
simply not the durable authority. The repository is.

## 3. Files in this directory

Mutable indexes (update in place; history is Git-versioned):

| File | Content |
|---|---|
| current-state.yaml | Compact current project snapshot: SHAs, roadmap status, next step |
| architecture-registry.yaml | Stable-ID index of adopted architecture principles (9A-9AC) |
| roadmap-tracks.yaml | Cross-cutting tracks (not milestone renumbering) |
| foundation-inventory.yaml | Technology/foundation choices with one primary status each |
| product-reference-inventory.yaml | Product/competitor references (REFERENCE, never dependency) |
| deferred-items.yaml | Consciously deferred work (must never silently disappear) |
| validation-inventory.yaml | First-class validation projects with metrics and triggers |

Immutable historical evidence (do NOT edit; correct via new governance record):

- Accepted milestone publications and final-review records under
  `docs/architecture/governance/` (e.g. `roadmap-21-execution-graph-planning-final-review-and-integration.md`,
  `roadmap-22-*-amendment-*.md`, `roadmap-22-epoch-3-*.md`, `first-real-media-cut-v1.md`)
- Frozen decision-recovery contracts (e.g. `roadmap-22-executable-task-worker-fabric-decision-recovery.md`)
- Canonical contracts under `docs/architecture/governance/canonical-contracts/`
- ADRs under `docs/architecture/adr/`
- The consolidation record `docs/architecture/governance/project-architecture-state-v1-consolidated-governance-bootstrap-revision-2.md`

## 4. Recover the creation project

| Question | Maintained record |
|---|---|
| Who can authorize work or change semantics? | [Root instructions](../../../../AGENTS.md), then [effective decisions](../../../governance/OWNER_DECISIONS.md) and the [architecture entry](../../current/architecture-entrypoint.md). |
| Where is integrated product work? | Read `creation_handoff` in [current-state.yaml](current-state.yaml). Compare its commit and tree to freshly fetched main and the named external integration receipt. Fields below that section preserve the Roadmap #22 checkpoint consumed by its phase guards. |
| What can a creator actually do? | [Creation capabilities and traced handoff](creation-capabilities.md). Resolve symbols at the integrated revision. |
| What comes next, and what moved? | [Creation roadmap and deferred editing work](creation-roadmap.md). The older [tracks](roadmap-tracks.yaml) and [deferred infrastructure](deferred-items.yaml) retain their original scope. |
| Which task is pending and what may run? | Current external Owner assignment, frozen branch receipt and review verdict. A clean checkout can locate branch tips using `git ls-remote --heads origin`. A branch name alone conveys no permission. |

**Refresh responsibility.** At issue the Owner sets scope, base and allowed actions in the external task record. At freeze the writer records candidate, parent, tree and evidence. At review the reviewer attaches a verdict to that exact candidate. Correction creates a new freeze and preserves earlier receipts. At authorized integration the integrator records the ordinary push and independent refetch. On the next authorized documentation update, refresh only affected capability rows, roadmap and integrated checkpoint. Deployment requires its own environment receipt from the operator. A pending candidate and an integrated product revision can coexist.

**Short context export.** Resolve fetched main and the named candidate with `git show -s --format='%H %T %P' <ref>`. Compare each to its own receipt. Include the UTC generation time, source revision of these documents, last integrated product, candidate disposition, open limits, next authorized action and evidence names. If refs change or review receives a correction, regenerate the dated project attachment. A future integration replaces the pending status only after containment and an independent fetch. Keep durable project instructions until rules change. The release operator alone updates deployment evidence.

The historical architecture registry and milestone publications remain available through the indexes above. Record a new effective Owner decision in the [decision register](../../../governance/OWNER_DECISIONS.md) before updating a derived index.

## 5. Authority precedence

For architecture records the historical classification is defined in
`docs/architecture/governance/source-of-truth/authority-precedence.md`
(L0 user approval ... L7 historical record). In short, for this directory:

1. Frozen canonical contracts / frozen architecture decisions (L1-L2)
2. Accepted milestone publication / final review records (L1)
3. project-state architecture registry / roadmap indexes (this directory, L5)
4. current-state projection (this directory, L5)
5. conversation working context (no authority)

If a mutable index contradicts a frozen contract, the frozen contract wins
until the index is corrected by a new governance update.

## 6. Update rules

- Update current-state.yaml on every adopted milestone/epoch/phase/closure
  change, with concrete repository evidence (SHA/tree or doc path) in the same
  update.
- Add architecture-registry cross-references after the effective decision is recorded; never reuse
  an existing ID for a different principle (stable IDs).
- One primary status per foundation entry; statuses are
  ADOPTED / PLANNED / POC_CANDIDATE / REFERENCE_ONLY / DEFERRED.
- Deferred items: never delete silently — mark DEFERRED or RESOLVED with
  evidence.
- Full 40-character SHAs, deterministic ordering, 2-space YAML indentation,
  no anchors, no placeholders, no implicit magic dates.
- Do NOT mark things implemented/integrated without repository evidence
  (no false claims — see section 19 of the bootstrap prompt).

## 7. Status vocabulary

ADOPTED — architecture decision accepted (may be unimplemented)
PERSISTED — adopted decision now recorded in repository governance
PLANNED — scheduled future work
DEFERRED — consciously postponed; revisit trigger recorded
POC_CANDIDATE — evaluation/proof-of-concept candidate
REFERENCE_ONLY — study/reference; no architecture dependency
IMPLEMENTED / PARTIALLY_IMPLEMENTED — repository evidence exists
FROZEN — immutable contract
CLOSED — milestone/epoch accepted and closed
REJECTED — considered and rejected

## 8. Recording a new adopted discussion

1. Record the decision in the effective Owner register, then index its stable reference in `architecture-registry.yaml`
   (status: ADOPTED, persistence: REPOSITORY_PERSISTED).
2. If a technology is involved, set its foundation-inventory status.
3. If work is consciously postponed, add a deferred-items entry.
4. If it is a validation project, add a validation-inventory entry.
5. Update `current-state.yaml` (and roadmap-tracks if a track changes).
6. Commit docs-only on the active governed branch; for major adoptions also
   publish an immutable adoption record under `docs/architecture/governance/`.
7. Chat/GPT governance review before milestone closure, per established chain.
