# Task Delivery Template

**Task:** `<task id>`
**Owner authorization:** `<bounded authorization statement>`
**Applicable Owner decisions:** `<OD-xxx, ...>`
**Shared-model comparison** ([OD-032](OWNER_DECISIONS.md#od-032-applicability-and-evidence)): New comparison / Reuse / Outside scope — link and scope or one-sentence reason.

[Version dependencies and selective updates](OWNER_DECISIONS.md#od-033-dependencies-and-updates) · Identify the changed edge, current and historical uses, owning receipt, uncertainty, authorization and chosen update scope when applicable.

**Frozen baseline:** `<commit>` / tree `<tree>`
**Branch/worktree/evidence:** `<branch>` / `<path>` / `<evidence path>`
**Writing Agent / independent reviewer:** `<agent>` / `<reviewer>`

## Product goal

<one short paragraph; no implementation history>

## Authorized scope

- <allowed change>
- <required validation>

## Not authorized

- Merge / push / other worktree cleanup unless explicitly stated.
- <scope boundary>

## Required real acceptance gates

- <canonical operation/revision test>
- <browser E2E>
- <formal provider render and artifact analysis>
- <independent review A-D>

## Stop conditions

- Baseline/identity mismatch.
- Real defect requiring out-of-scope domain/database/identity change.
- Missing real credentials/runtime; report exact blocker without self-approval.

## Evidence to return

Follow the [packaging and retention policy](review-evidence-packaging.md). Identify the default review ZIP, required companions, complete retained set and custodian, frozen identities, regression scope, fresh and reused runs, restoration checks and external receipts. List what the Owner must upload, watch and retain.


## Storage closeout

- At kickoff record permanent evidence, pinned restore inputs, disposable scratch, peak bytes, reserve and cleanup scope.
- At sealing and after approved integration record available bytes, measured net change, estimated savings and transfer bytes separately. List the largest retained consumers, holds and worktree retirement eligibility.
- Identify the complete pinned restoration closure, proof of fresh restore, custodians, exact removal paths and restoration commands. Follow the [retention checklist](review-evidence-packaging.md#end-of-task-storage-checklist).
