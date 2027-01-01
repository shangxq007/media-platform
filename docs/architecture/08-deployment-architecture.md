# Deployment Architecture

Start with the [local entry points](../deployment/DEPLOY.md), the [development baseline](../development/canonical-baseline.md) and the [migration contract](../database/flyway-migration-baseline.md). This page describes the checked-in topology. A runnable deployment also needs approved images, credentials, network routes and an operator-owned environment.

## Docker Build Pipeline

The root Dockerfile stages the platform API boot JAR and supplies the migration entry. The remote render and sandbox Dockerfiles have their own staged JARs. All three take repository-root context and the root ignore file. Keep private environment files and local build output out of that context. The React/Vite development frontend uses the frontend context and its own ignore file. A separate frontend image, Vite's development server and serving the packaged UI from the API are distinct packaging paths. Check the packaged static resources before relying on them. The API image does not run npm.

## Docker Compose (Local Development)

Choose one root application file for the project. The prod-profile and dev-profile definitions are separate, complete invocations. They share the PG18 initialization and migration contract but have different service graphs and credentials. Start with a fresh project and empty volume. Check ownership and versions before reusing storage.

| Purpose | Owner | Key dependencies |
| --- | --- | --- |
| Application | docker-compose.yml or docker-compose.dev.yml | PG18 db healthy, migration succeeds as mp_migrator, API uses mp_api, worker uses separate credentials |
| Database alone | docker-compose.local-postgres.yml | PG18, scripts/database/compose-roles.sql on first initialization, operator runs the migration before the host app |
| OIDC development | docker-compose.authentik.yml | dedicated PG16 and Redis, separate secrets, reachable issuer, host port 9000 |
| Object storage | dev s3 profile or infra/lab/rustfs/docker-compose.yml | independent project, distinct credentials and volume, default host ports 9000 and 9001 |

The PG18 host default 5432 conflicts across application and standalone database projects. Keep the Authentik PG16 volume separate. Never mount it as the application database. Container localhost belongs to that container. Vite on 3000 proxies to localhost:8088 in its own namespace. The Compose API binding is loopback 8080. Use an explicitly reachable development upstream. Do not infer that a host login or a listening socket proves the browser can edit a project.

## Render Execution Modes

API 8080, standalone HTTP renderer 8090 and sandbox 8091 are distinct roles. Resolve configured private endpoints. Non-loopback rendering requires authenticated HTTPS, exact instance, binding, plugins, executables and authorized materialized inputs. Correlate the streamed response. Reject stale or interrupted results and legacy callbacks.

The [Temporal FFmpeg worker](../dev/ffmpeg-worker-runtime-contract.md) is a separate non-web process. Its infra/docker/Dockerfile.ffmpeg-worker takes a staging context with platform-ffmpeg-worker.jar. Temporal scheduling and task queues require explicit provisioning. The Compose variants do not supply a complete Temporal product stack.

## Health Check Endpoints

The loopback smoke script verifies application responses, including degraded readiness returned with HTTP 200. Remote-render health uses the authenticated image script. Sandbox health uses /v1/sandbox/healthz. Keep egress smoke validation separate from application readiness. Only application, remote render and sandbox images are built by the three-image workflow. The egress proxy needs independent reviewed provenance.

## Verification

Use [supported startup, verification and recovery](../deployment/DEPLOY.md). Run python3 -B scripts/test_infra_launchers.py -v offline. Actual isolation, authentication, image provenance, health and rollback require separate runtime evidence.
