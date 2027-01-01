# Canonical development baseline

Open this repository root in VS Code. Select a JDK25 installation through Java: Configure Java
Runtime. The Gradle wrapper pins 9.1.0. Spring Boot 4.2.0, JDBC42.7.14, Flyway11.20.3 and jOOQ3.21.9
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
| Build and module owners | Gradle Wrapper, gradle/ and project paths relative to settings, including platform-algorithms/graph | Run ./gradlew projects and the affected module tests. Check optional builds separately. |
| Runtime | Docker build context, distinct Compose files, example inputs and infra/ paths resolved from the checkout | [Deployment checks](../deployment/DEPLOY.md) |
| Web | frontend/ is the working directory of the UI build and tests | Run frontend tests and build |
| Verification | .github/ workflow discovery, .semgrep/ CI rules, governance/ test selection tables, policies/ dependency rules, formal/ verification sources | Classifier, test selection, drift and affected verification checks |
| Release maintainers | Existing k8s/ and gitops/ readers still use checkout-relative paths pending their coordinated retirement | Check remaining consumers offline and verify external effects before retirement |
| API and test maintainers | contracts/ snapshot tooling, test-assets/ fixture lookup, test-conformance-support/ shared test sources | Contract checks, fixture lookup and affected test tasks |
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
python3 -I -B scripts/dev/first-render --output /tmp/media-platform-first-render-new
```

The output path must not exist and must be outside the repository. The entry builds API/Worker,
pulls official PostgreSQL18/Temporal images into its own container store, creates a network-isolated
new PG18 database/role/volume and a dedicated Temporal namespace, migrates the empty database,
executes91 PG scenarios, starts separate API and WORKER through the existing Bootstrap profiles,
submits authenticated formal HTTP requests, verifies terminal state/final output/download/hash/media,
and tests authorization and cancellation. Synthetic OIDC/accounts/media/credentials are fixtures,
never cloud credentials. It does not publish a host database port or inspect other container stores.

Optional `--gradle /path/to/gradle9.1/bin/gradle` uses an existing distribution. Optional `--cache
/path/to/modules-2` seeds only an explicitly chosen dependency cache; `--offline` forbids build
network resolution, and requires the needed distribution/artifacts already available. Image pulls
still use only public official registries. No personal container authentication configuration is read.

On success the entry stops all application descendants, confirms no running workflows or database
sessions, then removes only its exact labelled containers and volume. Source, video and external
reports remain. On failure or uncertain ownership/liveness it preserves resources and evidence;
inspect `commands.json`, `07-runtime/run.json`, process proofs and `07-runtime/local-context.json`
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

The single application Flyway chain consists of the immutable V1 baseline and the V2 domain
relocation. Fresh installation and canonical V1 upgrade use the same migration entry point.
The known historical V1 requires an isolated data transfer. See the [migration lifecycle](../database/flyway-migration-baseline.md)
for supported lineages, role provisioning and recovery.

The typed-schema module runs jOOQ against the fully migrated PostgreSQL 18 catalog. Regenerate
in external staging with `typed-schema-module/regenerate-jooq-schema.sh`. Review the two passes
and compare the committed generation tree. The current output exposes 214 schema-qualified tables
and their records. The earlier greenfield consolidation produced 447 files at that historical revision.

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

## Packaging and scope

Use settings.gradle.kts and ./gradlew projects to identify active builds. Count the graph subproject once and exclude its implicit platform-algorithms parent from source totals. The optional spring-ai-adapter remains on hold. PostgreSQL 18 runs the reviewed Flyway baseline and forward migrations through V14. Authentik has its own PostgreSQL lifecycle. Keep old local PostgreSQL 16 volumes separate.

Use repository-root contexts for the API, remote render and sandbox images. Each stages its own bootJar via stageContainerJar. The API also supports the Compose migration entry. The obsolete once-mode runner was removed by the clean-forward guard. Do not use the API JAR as a one-shot worker. The isolated thumbnail runtime uses infra/docker/Dockerfile.ffmpeg-worker with platform-ffmpeg-worker.jar and the pinned [runtime contract](../dev/ffmpeg-worker-runtime-contract.md). The former Natron example required a missing renderer and passed an unsupported fallback flag. Natron, JavaCV and OFX are retired under [ADR 007](../render/adr/ADR-007-deprecate-ofx-javacv-natron.md).

### Private startup and recovery

For an offline CPU run, start from a clean checkout. Use the verified Linux Gradle distribution, a read-only Gradle dependency cache containing the pinned worker codec, and the two approved container archives. Set the variables below to absolute paths. The launcher checks the PostgreSQL and Temporal image IDs as a pair. It expects a new output directory and a host that supports unprivileged user namespaces. The default test profile provisions its own temporary issuer, accounts and synthetic project.

```sh
python3 -I -B scripts/dev/first-render --offline --output "$NEW_OUTPUT" \
  --gradle "$GRADLE_HOME/bin/gradle" --cache "$CACHE_ROOT/modules-2" \
  --postgres-archive "$PG_ARCHIVE" --temporal-archive "$TEMPORAL_ARCHIVE"
```

Check the product and cleanup results under the chosen output directory. On failure inspect the last recorded command, then check the exact run labels and live processes before any cleanup. Keep results and stop only services owned by that run.

For an interactive session use an OIDC-configured API and the project account on that installation. Open the API origin, sign in and select a project where the account can edit, submit renders, read artifacts and manage deliveries. Check the workspace and project in the navigation bar. Follow the [two creator tasks](../../README.md#two-creator-tasks). A second login must use the same actor to recover private output reservations. The automatic launcher exits after validation and its test accounts expire.

Choose the [supported local entry](../deployment/DEPLOY.md) and check [service boundaries](../architecture/08-deployment-architecture.md). The optional development Compose file exercises services separately. It does not issue interactive OIDC accounts or start a Temporal cluster. Supply independent private values for POSTGRES_PASSWORD, SPRING_FLYWAY_PASSWORD, SPRING_DATASOURCE_PASSWORD, WORKER_DATASOURCE_PASSWORD, APP_JWT_SECRET, APP_REMOTE_WORKER_API_KEY, RUSTFS_ACCESS_KEY and RUSTFS_SECRET_KEY in the shell. Use a unique project name, a fresh APP_REMOTE_WORKER_INCARNATION_ID for each start and a private Linux host. Compose expands the RustFS inputs even without the s3 profile. Do not print resolved configuration containing those values. Reserve loopback 5432, 8080, 8090 and 8091. Check the 9000 conflict with Authentik before adding object storage. On new PG18 data verify role initialization, database health, then migration before the API.

```sh
docker compose --env-file /dev/null -p "$PRIVATE_PROJECT" -f docker-compose.dev.yml config --quiet
```

This checks configuration only. For runtime work use an authorized isolated rootless Podman environment with a verified Compose provider, namespace support and resource limits. Check the selected project and volume ownership before any start or stop. Do not connect it to a host Docker socket. See the [startup and recovery guide](../deployment/DEPLOY.md).

Local worker endpoints use loopback ports 8090 and 8091. The development target packages the FFmpeg plugin and the exact Linux GPL runtime. It accepts authenticated, bound execution requests against inputs already materialized under its workspace. The release image expects the deployment to supply runtime identities, plugins and executables. An HTTP health check alone cannot verify execution. Both CPU sandbox probes require a non-setuid bubblewrap installation with working nested unprivileged user, mount and PID namespaces and private proc mounts. If that probe is denied, keep the restriction and use a supported isolated host. Never add privileged mode.

The optional Vite development server uses port 3000 and proxies API requests to localhost:8088 in its own network namespace. For a private test, use a reachable backend on that port in the same namespace. The development Compose API maps host loopback 8080, so this proxy needs a matching upstream. Serve the packaged UI from the API for the authenticated walkthrough. The OpenCue smoke example requires a separately supplied RQD base and is outside this route.

### Production updates and downloads

In 创作集合 choose an edition in 集合历史. Use 检查位置决定 to compare a picture-only article revision or a single edited film placement with its pinned predecessor. Complete the storyboard proposal in the editor first. Decline and defer apply to that proposal at one location. Only the latest collection can adopt a change into a new draft. Check and approve the draft separately. Review changes spanning multiple clips in the editor.

Refresh HTML and MP4 independently. After a restart use 继续准备 to reconcile the original reservation. Retry only a terminal failure. 下载本次清单 checks both current records and the selected edition again. HTML carries a versioned article reference and MP4 carries a timeline revision with its digest. A complete report requires successful verification of both files on this page. Browser download initiation does not guarantee a file was retained on disk.
