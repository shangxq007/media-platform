# Verification workflow (L1 / L2 / L3)

> **Status:** CURRENT (2026-11-15). Entry point: [`scripts/dev/verify`](../../scripts/dev/verify).
Use the [build baseline](../development/canonical-baseline.md) for JDK 25, Gradle 9.1.0 and Spring Boot 4.2.0. Install frontend dependencies with `npm ci`. Record the default host result separately from a disposable PostgreSQL 18 run.

This defines how much verification a change needs and how to run it without rediscovering commands.
Agents must run the narrowest level that proves the change, and never start a heavy level while its
preflight is blocked.

## Selection and evidence

Select affected consumers as well as the changed test. Expand uncertain impact. A successful
compile, an empty suite, a cached test or a missing execution receipt cannot satisfy a required
test. Merge matching selectors only within one task, environment and repetition. Preserve distinct
provider and isolation requirements. Check the actual case identities, failures and skips.

For the controlled PG18 inventory, omission preserves the full suite. Use an explicit
`--pg18-mode targeted` with one or more exact `--pg18-target` entries. A service readiness
exercise may record `--services-only --pg18-mode not_applicable --pg18-impact services-readiness`.
Use `ui-rehearsal` only for a browser rehearsal with that impact decision. Neither decision
counts as database regression. Application migration, real health and cleanup remain required.

Reserve space for all reports, cluster logs and WAL, the active database, teardown and
failed attempts. A successful shard releases only its newly created test database after
the protected executor has exited, the database and role are fenced, and sessions reach
zero. The launcher rechecks the cluster, server start and both catalog identities before
release. The size in the shard receipt measures the database before removal. Measure
actual space returned separately. Failed shards retain their database until ordinary
stack teardown. On uncertain identity or cleanup, preserve the run for reconciliation.

## Reuse and isolation

Resolve the required services before allocation. Use an approved local source for each immutable
input. In the examples, the supervisor provides absolute paths, the approved index digest and
an unused output location. Use the same checks in direct and delegated launches. A wrapper that
cannot propagate the selected supply must stop that launch. A read-only archive alone still
requires unpacking. On a reuse hit inspect the approved image IDs in the sealed store without
pulling or loading archives. Build-only and ordinary unit checks need no service images.
Keep the existing protected database binding for L2. Do not start an extra database there.

Use a read-only Gradle distribution and dependency source with a private writable Gradle home
and lock state. Limit task-output reuse to trusted, compatible, cacheable tasks. Match effective
source, tools, options, target and dependency inputs. Execute required tests and guards afresh.
Keep databases, identities, writable layers, scratch and unsealed outputs private. Count the
shared source once. Measure private allocations even on a cache hit.

A missing mandatory input blocks the affected operation. Report its identity, reason and
minimum space needed. Under the applicable authority, prepare a missing sealed generation once
from approved local inputs, verify it fully, then admit consumers. Never repair it in place.
An explicit cold build, supply qualification or independent installation test may bypass only
the reuse it actually tests. Record the reason, affected inputs, approval, peak, exit and cleanup.
Reserve for the full exception before starting. Never switch modes on a cache or supply error.

Measure two identical warm runs in distinct private roots. Require zero repeated full imports
or copies of unchanged inputs, fresh required tests and zero unexplained growth. On a mismatch,
report the owner and retained objects and reconcile before repeating that operation.

## Storage admission

Run diagnostics before allocation. An estimate does not reserve space. Ask the existing supervisor
to use the same private state directory across worktrees and the machine's applicable floor and
margin. Never initialize an alternate state to clear a refusal. The supervisor must account for
other commitments and check that all writable paths are private, bounded and covered. Use separate,
non-overlapping roots for each writable filesystem, including caches and build output. Count retained
inputs once. Keep credentials and state outside the checkout.

Use the [storage guard](../../scripts/dev/storage_guard.py) under the supervisor for the commands
below, including the isolated Render stack, builds and controlled PG18 runs. For example,

    python3 -IB scripts/dev/storage_guard.py --state "$STATE" --margin-gib "$MARGIN_GIB" --retain-mib "$RETAIN_MIB" --root "$JOB" "$PEAK_MIB" "$CAP_MIB" -- python3 -IB scripts/dev/verify preflight --level l1 --json

Declare the expected retained growth with `--retain-mib` (default zero). It is part of
the reserved peak. Positive root deltas are summed without credit for decreases elsewhere.
Unexpected growth leaves the state on hold even if the command succeeded.

Supply the real workload in the same reservation after a successful preflight. A separate
invocation requires new admission. Use one --root per writable root, with the estimated growth
and total limit in MiB. Route HOME, TMPDIR, VERIFY_EVIDENCE and GRADLE_USER_HOME into those
roots. For Gradle builds include a private source copy or disposable linked worktree under a
reserved root. Use --rootless for private container storage and set VERIFY_PODMAN_ROOT to
a dedicated private directory under a reserved root for the supervised L3 namespace probe.
Each probe uses its own small VFS store and runtime directory there. It waits for its
own rootless pause child to exit. An unexpected child or unconfirmed teardown blocks the
probe. Keep the reservation and the directory for reconciliation after any hold.
For routine offline container launches use an approved read-only VFS supply with `--image-store`
and `--image-index-sha256` together. The digest is SHA-256 over the concatenated
binary SHA-256 values of the sealed image and layer indexes in that order. The supervisor must export the approved digest of
`media-platform-vfs.json` as `IMAGE_SEAL_SHA256` from the independent generation record.
Do not derive the expected value from the selected store. The seal binds the verified tree,
platform, mappings, index and archive digests. Inspect running container IDs and image IDs
before accepting the child receipt. A writable store or a missing seal stops this path.
Use a clean tracked source view with read-only mounts and private build outputs. Mixed
affected checks need the approved dependency cache on a read-only mount. Verify the whole
supply before sealing. Keep each run's writable graph, runtime and database isolated.
Stop a routine service launch if its verified supply is unavailable. See [reuse and isolation](#reuse-and-isolation).
Check tmpfs budgets and mounts independently. Stop for readmission before exceeding a bound.
Do not start a nested guard. Child commands inherit the supervisor session.

Read the final reservation and check processes, layers, mounts, exports, database state and
retained outputs against the [lifecycle policy](../governance/review-evidence-packaging.md).
On interruption preserve the record and reconcile actual use before restarting. The launcher
does not grant deletion authority. Register each run's disposable resources separately from its
retention allowlist. Have the owning workflow finalize eligible scratch automatically while
the reservation still covers cleanup. Keep the guard focused on admission and measurement.
Report the original command status, confirmed removals, measured remaining bytes and holds
separately. Never count a missing file as a verified removal without matching journal evidence.

Prefer approved read-only inputs with separate private writable state per invocation.
Register temporary VM disks, container state, synthetic databases, build exports and
render scratch with the launcher that created them. Use the applicable recovery class
in the lifecycle policy. Check native dependencies before finalization. Protect shared
inputs, opaque state, accepted outputs and all active consumers.

Exercise cleanup on success, failure, timeout, cancellation and supervised recovery
after interruption. Compare two equivalent warm runs per changed owner. Record peak,
returned bytes, named holds, new evidence and unexplained growth separately. An open
removal intent requires reconciliation against actual state before another attempt.

Declare the owner, last consumer and retirement condition for each retained object before
starting. Capture the reservation and component measurements after each operation.
A settled record does not mean bytes were returned. If retained growth is unexplained,
block a repeat, reconcile actual objects and verify the recovery set before requesting space.
After failure or interruption, reconcile the existing record with the original supervisor.
An estimate or exported variable alone cannot start a heavy command.

## Levels

| Level | Proves | Runs | Typical use |
|---|---|---|---|
| **L1** | the change compiles and affected behaviour is intact | affected module compile + targeted unit/contract tests + affected guards | any source, test, guard or documentation change |
| **L2** | real database/provider/application integration | controlled PostgreSQL18 selection (JUnit targets through the protected launcher) | persistence, jOOQ, Artifact, provider, application wiring changes |
| **L3** | the real product path works end to end | API + Temporal + Worker + FFmpeg + Chrome + real media result | execution-path, runtime-binding or media-behaviour changes; release candidates |

L1 is the default for documentation, governance and local refactor work. L2 is required when the
change touches SQL, jOOQ, persistence, Artifact, provider or application composition. L3 is required
when the change can alter execution, provider selection, media output or deployment behaviour.

## Preflight first

```sh
python3 scripts/dev/verify preflight --level l1   # cheap, no build
```

`preflight` inspects commit/tree/branch, tool availability, rootless namespaces, the worker FFmpeg
configuration (path, `drawtext`, `overlay`, `libx264`, `qtrle`, font), PG18/Temporal/OIDC
reachability and evidence-directory writability. It prints `PASS` or `BLOCKED` with explicit blockers.

- Do not start L3 when preflight is `BLOCKED`.
- When the same environment blocker repeats without an environment change, stop retrying and report it.
- `preflight --level l3` also requires `FFMPEG_WORKER_FONT`; a worker without a font fails subtitle
  rasterization closed.

## Commands

```sh
# L1: one module's affected tests (gradle wrapper, no daemon)
python3 scripts/dev/verify l1 --module artifact-module --tests '*ProvenanceErrorContextTest*'

# Guards: architecture drift, instruction governance (+self-test), document-governance
# self-test, jOOQ parity, OIDC bundle
python3 scripts/dev/verify guards

# Document governance (16 guards incl. DG-006 protected bodies and DG-011 broken links),
# checked for HEAD against an integration base
python3 scripts/dev/verify docs --base main

# L2: the controlled PostgreSQL18 selection (protected launcher inputs required)
python3 scripts/dev/verify l2 \
  --binding /private/owned-container-binding.json \
  --password-file /private/synthetic-test-password \
  --classpath-file /private/platform-app-test-classpath.txt

# L3: real API/Worker/PG18/Temporal/FFmpeg/browser E2E into a new external directory
python3 -I -B scripts/dev/verify e2e --offline --output "$NEW_OUTPUT" \
  --gradle "$GRADLE_HOME/bin/gradle" --cache "$CACHE_ROOT/modules-2" \
  --image-store "$IMAGE_STORE" --image-index-sha256 "$IMAGE_INDEX_SHA256" \
  --postgres-archive "$PG_ARCHIVE" --temporal-archive "$TEMPORAL_ARCHIVE"
```

`l2` reuses the existing controlled launcher (`scripts/test-infra pg18-local`) and fails closed with `L2 BLOCKED` when the binding/credential/classpath inputs are absent. It does not invent a second
PostgreSQL runtime, publish ports or accept ad-hoc JDBC URLs. The launcher contract is in
[scripts/testinfra/README.md](../../scripts/testinfra/README.md).

Use `python3 scripts/dev/verify e2e --help` to select one isolated scenario. The default
uses Operation editing and the browser. Use `--scenario default` for the plain submission,
`--build-only` for compilation or `--pg18-only --offline --postgres-archive "$PG_ARCHIVE"`
for a controlled database suite. Use both image-store options above with the offline cache and Gradle distribution.
Full coverage and targeted selections containing the FFmpeg role context or either external
workflow test also require the approved `--temporal-archive "$TEMPORAL_ARCHIVE"`. The launcher
starts that service in the private PostgreSQL network and checks the test namespace before
and after the run. A database-only selection rejects the extra archive in `--pg18-only` mode.
The application scenario stays off. The [inventory](../../foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt)
keeps all required targets, including those that use the staged Worker runtime.
A service the stack creates is checked after startup. The standalone external L3 preflight
still requires live bindings. Use `verify affected --base <sha> --head <sha>` for local
Java selection, including uncommitted inputs. Supply `--gradle`, `--cache` and `--postgres-archive`
when controlled targets apply. Resolve and pass the same sealed image-store path and index digest as E2E. Supply `--temporal-archive` only when the selected tests need it. Separate frontend or unclassified changes block a complete claim.

Document governance is commit-bound: DG-006 reads protected bodies from the `--head` commit and
DG-011 compares the broken-link sets of `--base` and `--head`. Both fail closed on invalid refs, so
`--head == --base` yields zero introduced links and dirty working-tree files cannot contaminate the
result. `verify guards` runs the document-governance self-test (10 controlled cases) but not the full
16-guard document governance; use `verify docs` for that (it also re-runs the architecture drift guard
through DG-016).

## Evidence

Every run writes a manifest under `VERIFY_EVIDENCE` (default: sibling
`<repository>-evidence/verify/<timestamp>/`) containing the exact commit, tree, dirty paths, commands,
exit codes, log paths and tool versions. Record in the task:

- commit and tree;
- command and exit code;
- tool versions from the manifest;
- log locations;
- explicit `BLOCKED` reasons when a level cannot run.

Reused or overlapping evidence must be labelled. Governance-only changes must not claim product or
runtime validation.

## Selecting the minimum level

| Change | Minimum |
|---|---|
| documentation / governance / instruction files | L1 (guards + instruction governance) |
| test-only fix | L1 (affected module tests) |
| persistence / jOOQ / Artifact / provider configuration | L2 |
| execution path, worker binding, media output, deployment behaviour | L3 |

## Real media fixtures

Real inputs are optional. Keep deterministic tests reproducible without a private collection.
Identify each input as synthetic data, an encoded control, published footage or a verified
unedited source. A published file may already contain cuts. Record how you verified any claim
that an interview is unedited.

### Before use

Record the source, edition, digest, licence, credit, retention terms and withdrawal procedure.
Check permissions for identifiable people and voices, captions and music separately. Leave
unresolved inputs out of the test. Downloading bytes grants no application permissions.
Use normal authenticated project access. Check each intended use independently, including
playback, annotation, editing, speech recognition (ASR), external transfer and distribution.
Permission to play a recording does not authorize ASR.

Keep restricted media, transcripts, consent records, contacts and private paths out of Git,
CI artifacts and shared reports. Refer to redacted evidence. On withdrawal, stop reuse,
identify dependent copies and results, and apply the applicable removal and retention terms.

### What the evidence shows

Follow the [source and delivery rules](../architecture/current/source-normalization-and-delivery.md).
Bind each observation to the source version, stream and time base. Record signed audio offsets
from the common origin, map source ranges to destination ranges and check picture, sound and
subtitle timing on both sides of each join. Separate human observations from probe measurements.

Report the tested commit, scope, expected and observed results, refusals and gaps. Mark each
step separately. Search can find a saved subtitle without decoding or transcribing the source.
Local decode does not test authorized import. Preview and saved local selections do not prove
synchronized adoption. Verify adoption against the resulting timeline revision, then reopen
and check revision recovery. For formal render, identify the submitted revision and accepted
output. Verify the downloaded file separately against that output.

### Optional coverage tags

Use these tags within L1–L3 to describe coverage. They add no level or required CI gate.

| Tag | Coverage |
|---|---|
| T1 | Timing controls, including offsets and join boundaries |
| T2 | Deterministic regression cases with known expected results |
| T3 | Interviews with documented source history and speech permissions |
| T4 | Multi-source edits with per-source mappings |
| T5 | Format and load variation |
| T6 | Complete works checked through delivery |

### Offline compilation outputs

The render launcher consumes an optional approved read-only Java compilation generation
through `MP_GRADLE_OUTPUT_STORE` and its independently recorded `MP_GRADLE_OUTPUT_SHA256`.
Omit both for an ordinary miss. Pin the Gradle distribution, JDK release, platform, producer
commit, task paths, native keys, sizes and hashes in the generation index. The consumer
mounts only indexed files. Gradle owns task-key comparison. It cannot push results.
Limit each generation to 128 files and 256 MiB, subject to the existing reservation.
Only reviewed cacheable Java compilation tasks with complete declared inputs and no
annotation processors qualify. Never use this generation in a cold compilation proof.
Run tests and guards afresh. Retire an obsolete generation only through its owner after
exclusive lease acquisition, verified replacement and final reader exit.
