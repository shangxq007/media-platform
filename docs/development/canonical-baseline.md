# Canonical development baseline

Open this repository root in VS Code. Select a JDK25 installation through Java: Configure Java
Runtime. The Gradle wrapper pins 9.1.0. Spring Boot 4.2.0, JDBC42.7.14, Flyway 12.11.0 and jOOQ3.21.9
are declared by the build. No machine-specific SDK path or credential belongs in VS Code settings.

## Build

From the repository root, with JAVA_HOME selecting JDK25:

```sh
GRADLE_USER_HOME=/tmp/media-platform-gradle ./gradlew --no-daemon --max-workers=2 \
  --project-cache-dir /tmp/media-platform-project-cache -PbuildRoot=/tmp/media-platform-build \
  compileJava testClasses assemble :shared-kernel:testFixturesJar
```

Use a new or explicitly owned external directory instead of these example /tmp paths when running
concurrently. API is `/tmp/media-platform-build/_platform-app/libs/platform-app.jar`; Worker is
`platform-ffmpeg-worker.jar` in the same directory. All active modules compile; hand-written sources
remain separate from the committed jOOQ snapshot. Never copy a personal Gradle configuration or token
into a shared validation cache.

## Real local First Render validation

Requires Linux, rootless Podman already available, bubblewrap, nsenter, OpenSSL, curl, JDK25 and
host FFmpeg. Managed GPL FFmpeg with H.264 support is staged from the declared Bytedeco artifact;
host FFmpeg only prepares synthetic source media. This command is the reproducible full entry:

```sh
python3 -I -B scripts/dev/verify e2e --output /tmp/media-platform-first-render-new
```

The output path must not exist and must be outside the repository. The entry builds API/Worker,
pulls official PostgreSQL18/Temporal images into its own container store, creates a network-isolated
new PG18 database/role/volume and a dedicated Temporal namespace, migrates the empty database,
runs the PG scenarios selected by the [validation entry](../../scripts/dev/_local_validation/postgres_suite.py), starts separate API and WORKER through the existing Bootstrap profiles,
submits authenticated formal HTTP requests, verifies terminal state/final output/download/hash/media,
and tests authorization and cancellation. Synthetic OIDC/accounts/media/credentials are fixtures,
never cloud credentials. It does not publish a host database port or inspect other container stores.

Optional `--gradle /path/to/gradle9.1/bin/gradle` uses an existing distribution. Optional `--cache
/path/to/modules-2` seeds only an explicitly chosen dependency cache; `--offline` forbids build
network resolution, and requires the needed distribution/artifacts already available. Image pulls
still use only public official registries. No personal container authentication configuration is read.

On success the entry stops all application descendants, confirms no running workflows or database
sessions, then removes only its exact labelled containers and volume. Source, video and external
reports remain. Follow the [retention allowlist and supervised cleanup policy](../governance/review-evidence-packaging.md#retention-allowlist-and-supervised-cleanup).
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

For an offline CPU run, start from a clean checkout. Use the verified Linux Gradle distribution, a read-only Gradle dependency cache containing the pinned worker codec, and the two approved container archives. Set the variables below to absolute paths. The launcher checks the PostgreSQL and Temporal image IDs as a pair. It expects a new output directory and a host that supports unprivileged user namespaces. The default test profile provisions its own temporary issuer, accounts and synthetic project.

```sh
python3 -I -B scripts/dev/verify e2e --offline --output "$NEW_OUTPUT" \
  --gradle "$GRADLE_HOME/bin/gradle" --cache "$CACHE_ROOT/modules-2" \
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
