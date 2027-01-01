# Canonical development baseline

Open this repository root in VS Code. Select a JDK25 installation through Java: Configure Java
Runtime. The Gradle wrapper pins 9.1.0. Spring Boot 4.2.0, JDBC42.7.14, Flyway 12.11.0 and jOOQ3.21.9
are declared by the build. No machine-specific SDK path or credential belongs in VS Code settings.

## Repository root

The owner in [CODEOWNERS](../../.github/CODEOWNERS) reviews the path, its consumer and the
[executable policy](../../scripts/guards/root_admission.py) together. Reuse an existing location
first. For each new name, rename, type change or retirement, explain who uses it now, why a
nested location cannot work, and how to verify it. Change the policy and its
[fixtures](../../scripts/guards/test_root_admission.py) together. Retire a name with its last
consumer. Keep documentation in docs/, scripts in scripts/ and generated output in ignored
build or supervised temporary locations. Keep private inputs, caches, task reports, evidence,
handoffs and one-off ledgers out of version control.

| Responsible area | Root consumer and placement | Verification |
|---|---|---|
| Project maintainers | Git, repository overview and instruction discovery | Instruction guard and README links |
| Build and module owners | Gradle Wrapper, gradle/ and project paths relative to settings, including foundation/platform-algorithms/graph | Run ./gradlew projects and the affected module tests. Check optional builds separately. |
| Runtime | Docker build context, distinct Compose files, example inputs and infra/ paths resolved from the checkout | [Deployment checks](../deployment/DEPLOY.md) |
| Web | frontend/ is the working directory of the UI build and tests | Run frontend tests and build |
| Verification | .github/ workflow discovery, .semgrep/ CI rules, governance/ test selection tables, policies/ dependency rules, formal/ verification sources | Classifier, test selection, drift and affected verification checks |
| Release maintainers | Existing k8s/ and gitops/ readers still use checkout-relative paths pending their coordinated retirement | Check remaining consumers offline and verify external effects before retirement |
| API and test maintainers | contracts/ snapshot tooling, testing/test-assets/ fixture lookup, testing/test-conformance-support/ shared test sources | Contract checks, fixture lookup and affected test tasks |
| Developer tooling | .vscode/ shared templates, hook configuration and Renovate discovery at checkout level | Review template changes, hook tests and dependency policy |
| Documentation and tooling | docs/ cross-links and scripts/ invoked from the checkout | Document governance, local guards and CI checks |

Use the JDK major selected by [the Gradle build](../../build.gradle.kts). Choose one local
selector if needed. [SDKMAN!](../sdkman.md) reads .sdkmanrc with sdk env and
[asdf](../asdf-vm.md) reads .tool-versions. The optional [Nix shell](../nix.md) uses the
checkout flake for development tools independently of the BMF lab. Use ./gradlew for builds.

Run scripts/guards/check-local-guardrails.sh on the complete staged index. The
scripts/dev/verify guards command checks both the index and HEAD. CI checks the checkout
against the event commit even with no staged changes. Review local-only diagnostics separately.
Keep private .env files untracked. Only use placeholders in the tracked example.

## Build

Import the root settings file in the IDE and refresh the Gradle model after a directory move.
Run `./gradlew projects` from the root and use the stable project path in task names.
The [source guide](../architecture/current/current-module-status.md) links to the five physical groups.
Verify both FFmpeg packaging modes with `./gradlew :platform-distribution:verifyDualDistributionPluginDigest`.
See the [Compose guide](../deployment/DEPLOY.md) for working directories and private inputs.

Use JDK25 with the approved Gradle distribution. Run under the existing supervisor in a
private checkout. Supply absolute paths to the verified dependency source and private job root.

```sh
GRADLE_USER_HOME="$JOB/gradle-home" GRADLE_RO_DEP_CACHE="$CACHE_ROOT" \
  "$GRADLE_HOME/bin/gradle" --offline --no-daemon --max-workers=2 \
  --project-cache-dir "$JOB/project-cache" -PbuildRoot="$JOB/outputs" \
  compileJava testClasses assemble :shared-kernel:testFixturesJar
```

The approved dependency root contains `modules-2`. Task-output reuse has a separate trust and
invalidation policy. Follow the [reuse and isolation rules](../dev/verify.md#reuse-and-isolation).
The API output is `$JOB/outputs/_platform-app/libs/platform-app.jar` and the Worker jar is
`platform-ffmpeg-worker.jar` in that directory. Keep handwritten sources separate from the
committed jOOQ snapshot. Never share a personal Gradle configuration or credentials.

## Real local First Render validation

Requires Linux, rootless Podman already available, bubblewrap, nsenter, OpenSSL, curl, JDK25 and
host FFmpeg. Managed GPL FFmpeg with H.264 support is staged from the declared Bytedeco artifact;
host FFmpeg only prepares synthetic source media. Use the
[offline example](#private-startup-and-recovery) below. Choose a new private output path
outside the repository. The entry resolves compatible API and Worker packages, uses verified
shared PostgreSQL 18 and Temporal images, creates a network-isolated PG18 database, role and
volume plus a dedicated Temporal namespace, migrates the empty database,
runs the PG scenarios selected by the [validation entry](../../scripts/dev/_local_validation/postgres_suite.py), starts separate API and WORKER through the existing Bootstrap profiles,
submits authenticated formal HTTP requests, verifies terminal state/final output/download/hash/media,
and tests authorization and cancellation. Synthetic OIDC/accounts/media/credentials are fixtures,
never cloud credentials. It does not publish a host database port or inspect other container stores.

Routine validation uses the shared verified distribution, dependencies and image store.
Preserve the existing archive and identity checks. Do not pull or import images in response
to missing inputs. Keep personal container credentials outside validation.

On success the entry stops all application descendants, confirms no running workflows or database
sessions, then removes only its exact labelled containers and volume. Keep required media and reports. Follow the [retention allowlist and supervised cleanup policy](../governance/review-evidence-packaging.md#retention-allowlist-and-supervised-cleanup).
On failure, preserve diagnostic evidence and hold any resource whose ownership or use is uncertain.
Automatically retire verified disposable scratch after consumers exit and recovery is confirmed.
Inspect `commands.json`, `07-runtime/run.json`, process proofs and `07-runtime/local-context.json`
before any manual recovery. Never prune or kill by name. Cgroup aggregate limits are not guaranteed
on a desktop host: process/database limits and two-CPU affinity bound this small synthetic fixture;
formal runner admission remains separate.

API and Worker use the same official jars for normal deployment. API uses Bootstrap `--profile api`;
Worker uses `--profile worker` and the ffmpeg-worker configuration. Real datasource/OIDC/Temporal and
Storage endpoints must be provided by an authorized protected launcher; see scripts/startup/README.md
and docs/testing/first-render.md. Do not manually inherit cloud management secrets into either JVM.
The local validation entry demonstrates the exact independent processes using synthetic configuration.

## Worker FFmpeg runtime

The worker does not use the host FFmpeg. It reads `FFMPEG_WORKER_FFMPEG_PATH` and
`FFMPEG_WORKER_FONT` (see `application-ffmpeg-worker.yml`). The configured binary must expose
`drawtext`, `overlay`, `libx264` and `qtrle`; a missing binary, filter, encoder or font fails the
render closed instead of producing a partial artifact. Check it cheaply before heavy validation:

```sh
python3 scripts/dev/verify preflight --level l3
```

The exact contract and packaging/licensing notes are in
[FFmpeg worker runtime contract](../dev/ffmpeg-worker-runtime-contract.md).

## Schema and generated code

The canonical V1 baseline is immutable. V2 moves application objects into domain schemas.
Fresh installation and canonical V1 upgrade continue through V14 in order. The known historical
V1 requires an isolated data transfer. See the [migration lifecycle](../database/flyway-migration-baseline.md)
for supported lineages, role provisioning and recovery.

Follow the [jOOQ workflow](../jooq-workflow.md) for the PostgreSQL 18 generator, isolated
staging and two-pass comparison against the committed snapshot. The current snapshot contains
235 schema-qualified tables and their corresponding records.

## Architecture and adoption

Render owns job transitions/history/final-output acceptance and completion quota/outbox transaction.
Artifact owns commits/replicas; native Execution owns fenced attempts/completions; Temporal owns
scheduling/retry/cancel; Storage owns bytes. First Render is an E2E/automation scenario over the
formal `POST /api/render-jobs` entry, not a second render lifecycle or production entry.
Formal product paths: [current product execution paths](../architecture/current/current-product-execution-paths.md). Local downloads currently validate whole objects up to64MiB before responding.

Original dirty repository changes are not overwritten or assumed obsolete. Divergent later work is
preserved in the external integration audit with per-path dispositions; choosing it over the accepted
implementation requires explicit reconciliation. The formal repository is the sole ongoing development baseline. Original dirty sources and linked
worktrees remain protected historical evidence. Develop on a task branch from main, verify and review
before an authorized fast-forward, then remove only the safely merged task branch/worktree. Opening a
workspace never authorizes remote push or disposal of historical files.

`DEPLOYMENT_ISOLATION_NOT_VERIFIED`: formal protected runner/executor/cgroup containment, sustained
native RECOVERY_HOLD capacity recovery, production Neon/BWS permission scopes and production readiness
remain separate gates. BMF/advanced editing are outside the minimum FFmpeg closure.

Formal product ingress and legacy retirement: [Unified execution](../testing/unified-execution-r1e.md).

## Module placement and repository layout

Start with the existing business owner. Implement a feature in an existing package or a new package
under that owner when its dependencies and runtime fit. A Gradle project may host several Spring
Modulith application modules. Give each logical module a distinct package boundary, explicit public
interfaces, reviewed dependencies and tests for forbidden access. Sharing a JAR grants no authority
over another module's state. Preserve access checks, worker roles, queues and process isolation.

Create a separate source project only for a demonstrated distribution, dependency, security or
isolation requirement, or verified reuse that needs a separate artifact. Record the consumer, why
a package is insufficient and the test that proves the boundary. Project count is a planning metric.

Keep stable Gradle paths independent of physical folders. Resolve source locations from the build
model. Update existing admission, CI selection, build inputs, maps and tests when paths change.
For each new root entry record its active purpose, owner and consumer in the current admission
mechanism. Group folders do not admit arbitrary children. Keep historical handoffs, run evidence,
scratch files and generated build output outside the tracked root. Retain active fixtures and
required records under their existing custody rules.

## Packaging and scope

The [business group map](../architecture/current/current-module-status.md) covers the 48 default source projects, including the graph subproject. Gradle adds the implicit platform-algorithms parent. With the optional spring-ai-adapter on hold, the maintained source total is 49. PostgreSQL 18 runs the reviewed Flyway baseline and forward migrations through V14. Authentik has its own PostgreSQL lifecycle. Keep old local PostgreSQL 16 volumes separate.

Use repository-root contexts for the API, remote render and sandbox images. Each stages its own bootJar via stageContainerJar. The API also supports the Compose migration entry. The obsolete once-mode runner was removed by the clean-forward guard. Do not use the API JAR as a one-shot worker. The isolated thumbnail runtime uses infra/docker/Dockerfile.ffmpeg-worker with platform-ffmpeg-worker.jar and the pinned [runtime contract](../dev/ffmpeg-worker-runtime-contract.md). The former Natron example required a missing renderer and passed an unsupported fallback flag. Natron, JavaCV and OFX are retired under [ADR 007](../render/adr/ADR-007-deprecate-ofx-javacv-natron.md).

### Private startup and recovery

For an offline CPU run, use the verified Gradle distribution and dependency cache including
the pinned worker codec. Supply the sealed read-only store and approved index digest. Keep the
approved archives available for the current launcher contract. Check both PostgreSQL and Temporal
image IDs. Set the paths below to absolute values. The host must support unprivileged user
namespaces. Use fresh synthetic accounts, issuer and project per test.

```sh
python3 -I -B scripts/dev/verify e2e --offline --output "$NEW_OUTPUT" \
  --gradle "$GRADLE_HOME/bin/gradle" --cache "$CACHE_ROOT/modules-2" \
  --image-store "$IMAGE_STORE" --image-index-sha256 "$IMAGE_INDEX_SHA256" \
  --postgres-archive "$PG_ARCHIVE" --temporal-archive "$TEMPORAL_ARCHIVE"
```

Check the product and cleanup results under the chosen output directory. On failure inspect the last recorded command, then check the exact run labels and live processes before any cleanup. Keep results and stop only services owned by that run.

For an interactive session use an OIDC-configured API and the project account on that installation. Open the API origin, sign in and select a project where the account can edit, submit renders, read artifacts and manage deliveries. Check the workspace and project in the navigation bar. Follow the [two creator tasks](../../README.md#two-creator-tasks). A second login must use the same actor to recover private output reservations. The automatic launcher exits after validation and its test accounts expire.

The optional development Compose file exercises services separately. It does not issue interactive OIDC accounts or start a Temporal cluster. Supply independent private values for POSTGRES_PASSWORD, SPRING_FLYWAY_PASSWORD, SPRING_DATASOURCE_PASSWORD, WORKER_DATASOURCE_PASSWORD, APP_JWT_SECRET and APP_REMOTE_WORKER_API_KEY in the shell. Use a unique project name, a fresh APP_REMOTE_WORKER_INCARNATION_ID for each start and a private Linux host. Do not print resolved configuration containing those values.

```sh
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml config --quiet
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml up --build
# After stopping foreground services
docker compose -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml down
```

Local worker endpoints use loopback ports 8090 and 8091. The development target packages the FFmpeg plugin and the exact Linux GPL runtime. It accepts authenticated, bound execution requests against inputs already materialized under its workspace. The release image expects the deployment to supply runtime identities, plugins and executables. An HTTP health check alone cannot verify execution. Both CPU sandbox probes require a non-setuid bubblewrap installation with working nested unprivileged user, mount and PID namespaces and private proc mounts. If that probe is denied, keep the restriction and use a supported isolated host. Never add privileged mode.

The optional Vite development server uses port 3000 and proxies API requests to localhost:8088 in its own network namespace. For a private test, run it alongside the local backend in that namespace. Serve the packaged UI from the API for the authenticated walkthrough. The OpenCue smoke example requires a separately supplied RQD base and is outside this route.

### Revision downloads

Confirm a storyboard proposal in the editor. Check the timeline revision and digest on the render request. Verify the downloaded file against the delivery record. A browser download event alone does not establish byte integrity.
