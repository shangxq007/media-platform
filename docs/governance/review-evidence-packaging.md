# Review evidence packaging and retention

The workstation evidence custodian keeps the full verified evidence and its receipts. Preserve an original ZIP whenever its exact identity matters. A future large run may use one pinned full base plus a restorable delta with retained dependencies. Record who keeps the base and how an authorized reviewer can obtain a portable copy. Preserve the last recoverable set and the original history.

**Default transfer.** Send REVIEW.zip, normally at most 10 MiB with no minimum. Explain larger transfers. Include the decision requested, base/parent/commit/tree, changed paths, reviewable diff, acceptance matrix, representative original measurements, before/after and negative controls, request and database deltas, commands, tolerances, failures, skips, scope, remote receipt and evidence index. Include all inputs needed to recalculate decisive measurements or deliver a mandatory companion with the first transfer. A review lacking essential inputs is incomplete. Use OWNER.zip for an actionable handoff. Include MEDIA.zip or direct original downloads for essential playback/full-resolution review and label comparison proxies. Preserve original measurement inputs and usage permissions.

**Trace each result.** Record tested SHA, run ID, command/exit, inputs/environment, outcome and evidence reference. Distinguish fresh execution, inherited results with applicability, recomputation, skipped, failed and untested cases. Identical outputs may share bytes across runs. Keep both run records. Correction packages carry new proof, original applicability and a regression summary covering every required check.

**Content and restoration.** Index logical path, byte count, SHA-256, owning run, archive identity/member and retrieval procedure. Use a single pinned base for a delta. Before distribution redact sensitive values and document omissions. Seal each ZIP with a complete SHA-256 file manifest excluding itself. Store the ZIP hash and independent fresh-extraction receipt outside it. Keep post-seal cleanup and later integration receipts alongside the archive. Verify the full restored member set, byte sizes and hashes in a new empty private location. Test absent/wrong dependencies, digest mismatch, damaged or missing payloads and occupied destinations, with no partial publication. File-byte restoration does not recreate ZIP headers, permissions or original archive identity.

**Account for size.** Give complete and transferred bytes, largest contributors, duplicate bytes by content, required base and mandatory companion sizes. State transfer savings with and without the base. Report measured disk-space changes separately. Retire only task-owned scratch after independent restoration and verification. Changing transfer format preserves the full regression suite, acceptance thresholds and independent review.


## Storage lifecycle

At task creation, declare the custodian and use distinct locations for permanent evidence, retained recovery inputs and disposable working data. Estimate peak simultaneous storage from build caches, images, raw decoded frames and PCM, copies used for comparison and the largest staging or extraction operation. Record measured available bytes and a reserve for concurrent work. Warn before starting a batch if projected remaining space would fall below the reserve plus the expected next verification and packaging peak. Base the warning on the task and filesystem measurements. Process bounded batches, stream hashes and frame or PCM measurements, and retain the inputs and decoder identity needed to recompute them.

Prefer one verified authoritative copy of each immutable object, referenced by logical path, original identity, byte length and digest from every consuming run. Use pinned bases, small deltas and the full transitive dependency index. Preserve exact historical seals, correction and failure evidence, original media, rights, approvals, definitive observations and recovery recipes. Record whether a future optional portable export is retained or generated on demand and verify standalone restoration before promising portability. Unique data has no age-based expiry.

A disposable path must be task-private, inactive, reproducible or immaterial to acceptance, and unused by the retained evidence closure. For a redundant materialization, verify every path, size, digest and required metadata against a surviving independent source, reject unindexed extras and exercise recovery in an empty private location. Record which surviving object supplies every historical logical name and retain the exact recovery command. Preserve definitive measurements, fixture inputs, active and published paths, records of failures, unique databases, mounted data, shared caches and credentials. Never use a rerender or a digest alone to substitute for irreproducible accepted bytes.

The current task may retire its verified private scratch within the task authorization. Historical runs, worktree retirement and protected-data handling require the applicable Owner mandate. Record a dry-run ledger and append-only action journal for historical cleanup, recheck live use and restore dependencies before each exact removal, and document holds. Honor the repository's branch, dirty-state, stash, worktree and recovery safeguards. No unattended destructive scheduler.

### Retention allowlist and supervised cleanup

Declare the evidence, recovery inputs and outputs that must survive each run. Record the owner,
purpose, consumer, identity, size and release condition for each retained set. Preserve required
failure evidence and unique diagnostic state. Recheck holds when their dependency changes.
Never treat an unclassified object as disposable.

Use the recovery standard that matches the retained purpose.

- Preserve exact evidence, unique data, live dependencies, rollback assets and their
  required metadata. Apply the exact-copy rule above when any consumer needs those bytes.
- For identified, retired synthetic test environments, preserve the capability to run the
  required test again. Record the test contract, available independent inputs, recipe and
  a matching successful run. Reuse that proof across equivalent instances after checking
  each one's effective inputs and relevant isolation settings. If proof is missing, run
  one minimal representative check for the uncovered variant. Discardable runtime state
  needs no byte-for-byte restoration. Never use equivalence to fill an acceptance gap.
- For private, generated scratch with no remaining evidentiary function, verify ownership,
  reproducibility or documented lack of persistent value, and the absence of users and
  unique contents. A completed test may release its scratch even when the test failed.
  A historical inventory entry alone does not keep a physical copy live.

Keep the final usable recovery source outside all removal sets. Treat unknown or mixed
contents as holds until classified. Record their specific dependency and release condition.
The above classifications confer no historical deletion rights.

Only the owning task may automatically retire the scratch it declared and created under its
authority. Record exact objects at creation. Close consumers, preserve the outcome and prove
recovery before removal. Under the existing supervisor lock recheck identity, dependencies,
open use and mounts. Retire only proven idle, eligible objects through their supported lifecycle.
Record intent and outcome durably. Protect all surviving sources across batches. Hold affected
objects when checks are incomplete or identities change.

Run this finalization on success, failure and cancellation. After interruption the next supervised
start must reconcile actual state before new allocation. Never blindly retry a pending removal.
Preserve the original result and report cleanup failures separately. Compare repeat runs and
stop unexplained accumulation. No historical grant transfers to a future task.

Link compatible assertions to one execution using the exact effective inputs, tools, policy,
environment, trust and freshness requirement. Record selection, discovery, executed identities,
cache use, skips, failures and justified exclusions separately. Retain package and classpath order
and hashes. Account once for shared inputs and separately for each private writable layer.
Record elapsed times and the reason for each independent clean or cold proof.

At each handback and restart, compare the same filesystem's user-available bytes and the
allocated blocks of the same private root before and after settlement. Account separately
for shared extents, still-open files and concurrent changes. Retain the measured net change
and each attributable recovery. An unexplained retained increment blocks the next repeat.

### Shared inputs and private state

Use one verified immutable source per effective identity. Keep its producer separate from
readers. Pin a generation for the duration of a run and protect recovery dependencies before
retirement. A shared source or another job's graph must never enter private scratch cleanup.
Use bounded cache storage and controlled publication. Keep the last required source intact.
A new build or dependency version invalidates affected outputs. A cached test result cannot
satisfy a fresh check. Account once for shared bytes and separately for copies, writable
layers, per-run peak, new evidence, holds, actual recovery and unexplained retention.

### End-of-task storage checklist

- At sealing and after approved integration, record before/after available bytes and largest remaining consumers. Report observed physical recovery, estimated reclaimable allocation and transfer savings separately. Disclose shared extents, snapshots, open deleted files, access gaps and concurrent activity where known.
- Record preserved inputs, custody, archive hashes, required dependencies, restoration checks, removed scratch, worktree retirement eligibility and owner holds.
- Test missing inputs, bad digests, unindexed extras, protected destinations and interrupted restore on controlled scratch when validating a retention procedure. Complete recovery checks before retiring any historical materialization.
