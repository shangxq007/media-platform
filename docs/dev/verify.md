# Verification workflow (L1 / L2 / L3)

> **Status:** CURRENT (2026-11-15). Entry point: [`scripts/dev/verify`](../../scripts/dev/verify).
Use the [build baseline](../development/canonical-baseline.md) for JDK 25, Gradle 9.1.0 and Spring Boot 4.2.0. Install frontend dependencies with `npm ci`. Record the default host result separately from a disposable PostgreSQL 18 run. Use [supported startup, verification and recovery](../deployment/DEPLOY.md).

This defines how much verification a change needs and how to run it without rediscovering commands.
Agents must run the narrowest level that proves the change, and never start a heavy level while its
preflight is blocked.
## Storage admission

Run diagnostics before allocation. An estimate does not reserve space. Ask the existing supervisor
to use the same private state directory across worktrees and the machine's applicable floor and
margin. Never initialize an alternate state to clear a refusal. The supervisor must account for
other commitments and check that all writable paths are private, bounded and covered. Use separate,
non-overlapping roots for each writable filesystem, including caches and build output. Count retained
inputs once. Keep credentials and state outside the checkout.

Use the [storage guard](../../scripts/dev/storage_guard.py) under the supervisor for the commands
below, including direct [first-render](../../scripts/dev/first-render) invocations. For example,

    python3 -IB scripts/dev/storage_guard.py --state "$STATE" --root "$JOB" "$PEAK_MIB" "$CAP_MIB" -- python3 -IB scripts/dev/verify preflight --level l1 --json

Supply the real workload in the same reservation after a successful preflight. A separate
invocation requires new admission. Use one --root per writable root, with the estimated growth
and total limit in MiB. Route HOME, TMPDIR, VERIFY_EVIDENCE and GRADLE_USER_HOME into those
roots. For Gradle builds include a private source copy or disposable linked worktree under a
reserved root. Use --rootless for private container storage and set VERIFY_PODMAN_ROOT to
a dedicated private directory under a reserved root for the supervised L3 namespace probe.
[BMF preparation](../../scripts/dev/prepare-bmf-runtime) also requires supervised
rootless storage. Reserve the new output and a separate empty, private directory for
VERIFY_PODMAN_ROOT, including image expansion, build and export space. Retain and
account for both after failure. Storage admission grants no download permission.
Check tmpfs budgets and mounts independently. Stop for readmission before exceeding a bound.
Do not start a nested guard. Child commands inherit the supervisor session.

Read the final reservation and check processes, layers, mounts, exports, database state and
retained outputs against the [lifecycle policy](../governance/review-evidence-packaging.md).
On interruption preserve the record and reconcile actual use before restarting. No launcher
authorizes deletion.

### Shared filesystem pressure

Review the pool in the verification preflight or the first-render storage-pool.json.
It uses allocated blocks divided by allocated plus user-available blocks. Count
each filesystem once across mounts. Root slots are ranked by starting allocation
in the active reservation. The peak total includes each matching root once.
Aim for 55% or less. At 60% check for expired registered scratch before costly
work and report the largest remaining consumers. Thresholds grant no deletion
rights, increase no budget and do not block unrelated admitted work.

First-render checks its private cache journal before resolving service images
at every utilization level. Only an independently verified duplicate Gradle API
archive in the current build can be removed, under exclusive leases. If a crash
prevents the final receipt after unlink, a later supervised reservation can
record verified absence once with zero reclaimed bytes. The original interrupted
result remains on record. A present or replaced file, missing owner binding,
changed parent, active mount or uncertain journal requires reconciliation.
Keep shared supplies, diagnostics, originals and other jobs intact.

### Hosted Artifact isolation

The Foundation authorization job has one fixed PG18 command on its designated
single-use GitHub-hosted Ubuntu runner. The supervisor checks the live public
job, runner process, push and checkout before creating two private directories
under runner temp. There is no caller-selected budget, root or target.

Measure after the test classpath and JDK have been staged, before PG18 starts.
Keep 4 GiB free for the remaining Gradle test builds, cache saves and reports
(two 2 GiB envelopes for build and cache, each larger than the complete
1.81 GB offline build observed locally). Keep a further 1 GiB for the runner,
journals and cleanup outside the private root. Charge the private pull, volume,
test and teardown against the same 6 GiB growth reservation. The 8 GiB total
root cap is separate. Admission therefore requires 11 GiB user-available.
Require 327,680 free inodes at entry, allowing 262,144 for expansion (over
four times the observed 61,602 files for both services) and retaining 65,536
through cleanup. Shortfall, changed identity, interruption, test or cleanup
failure prevents a successful settlement. General launches retain the 122 GiB
minimum and the workstation campaign keeps its additional 6 GiB margin.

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

`preflight` inspects commit/tree/branch, tool availability, rootless namespaces during supervised L3, the worker FFmpeg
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
python3 scripts/dev/verify e2e --output /external/new-first-render
```

`l2` reuses the existing controlled launcher (`scripts/test-infra pg18-local`) and fails closed with`L2 BLOCKED` when the binding/credential/classpath inputs are absent. It does not invent a second
PostgreSQL runtime, publish ports or accept ad-hoc JDBC URLs. The launcher contract is in
[scripts/testinfra/README.md](../../scripts/testinfra/README.md).

`e2e` wraps [`scripts/dev/first-render`](../../scripts/dev/first-render); First Render is an E2E
scenario over the formal `POST /api/render-jobs` path, not a product entry.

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
