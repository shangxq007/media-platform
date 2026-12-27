# Deployment Architecture

Start with the [local entry points](../../DEPLOY.md), the [development baseline](../development/canonical-baseline.md) and the [migration contract](../database/flyway-migration-baseline.md). This page describes the checked-in topology. A runnable deployment also needs approved images, credentials, network routes and an operator-owned environment.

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

## Production Deployment Topology

The supported input is [k8s/base](../../k8s/base) with one environment.yaml under [k8s/overlays](../../k8s/overlays). The shell entry points call the same restricted Python renderer. The old top-level copies and disconnected overlay Kustomizations have been retired. The base resource list indexes the input set. Preserve separate historical samples and release evidence.

| Environment | Namespace | Example ingress and TLS hosts | Example TLS Secret |
| --- | --- | --- | --- |
| staging | media-platform-staging | staging.api.example.com | staging-api-tls |
| production | media-platform | api.example.com | api-tls |

The generated sets retain the prod application profile. Inspect effective overrides alongside app-config and app-secrets. Service DNS uses the selected namespace. PostgreSQL, ingress certificates, secret values, persistent storage, external issuer, roles and grants must be provisioned and verified separately. The example datasource user alone does not prove role separation. A callback configuration key alone does not establish a registered reader.

## Render Execution Modes

The API Service routes port 80 to the API process on 8080. The render Service routes 80 to the remote process on 8090. Its Deployment overrides the shared server port and runs the image's authenticated health check. Keep the correct namespace, label selector and pod port in NetworkPolicy. Sandbox uses 8091. Check both ends of a network route, including API egress. Non-loopback render execution needs authenticated HTTPS, the exact runtime identity and incarnation, plugins, executables and an authorized workspace with materialized inputs. Health and Service selection alone leave this route unproven.

The [Temporal FFmpeg worker](../dev/ffmpeg-worker-runtime-contract.md) is a separate non-web process. Its infra/docker/Dockerfile.ffmpeg-worker takes a staging context with platform-ffmpeg-worker.jar. Temporal scheduling and task queues require explicit provisioning. The Compose variants do not supply a complete Temporal product stack.

## Health Check Endpoints

The loopback smoke script verifies application responses, including degraded readiness returned with HTTP 200. Remote-render health uses the authenticated image script. Sandbox health uses /v1/sandbox/healthz. Keep egress smoke validation separate from application readiness. Only application, remote render and sandbox images are built by the three-image workflow. The egress proxy needs independent reviewed provenance.

## Environment Configuration

With approved REGISTRY and IMAGE_TAG inputs, scripts/render-k8s-manifests.sh takes staging or production and stages the complete environment under build/k8s. scripts/update-gitops-manifests.sh also updates the corresponding GitOps directory. A tracked change can be consumed by external automation. Withhold any refresh of tracked outputs until inputs are reproducible, effects authorized and non-deployment established. Existing tracked examples may differ from new output. The Argo CD examples do not establish live state.

On Linux each invocation takes a nonblocking exclusive checkout-directory lock. It prepares a complete sibling on the same filesystem, verifies bytes and references and uses renameat2. Unsupported exchanges fail closed. Multi-file readers should hold a shared lock on that directory. Each directory switches independently. After interruption verify both complete sets against their approved inputs and retry with identical parameters. Preserve interrupted siblings for investigation. To restore a prior version use the last reviewed inputs with the same procedure. Never clear the only working set.

During a refresh the build directory can already contain the new set while GitOps still serves its previous set. An exchange makes one directory visible. Its parent directory must sync before that switch is durable. If the caller reports unknown durability, preserve both directory pairs and the checkout's environment-specific pending or confirmed record. Retry the same entry point in the same checkout with identical inputs. Recovery checks directory identities, previous bytes and intended output before completing the pending switches in order. It can finish interrupted cleanup after confirmation. Stop for manual reconciliation if a record or sibling is missing, unclaimed, altered or incompatible. Do not delete the working copy or use another writer to undo a visible switch.

The offline validator requires the shared filesystem claim, its read-write sharing mode and a positive storage request expressible in whole bytes. It checks the approved launcher settings and rejects ambiguous JVM and environment overrides. The Service forwards port 80 to 8090. A live listener, authenticated caller and worker identity still need independent runtime evidence.

## Verification

Run the two offline suites from the root with Python 3 and PyYAML available.

```sh
python3 -B scripts/test_gitops_refresh.py -v
python3 -B scripts/test_infra_launchers.py -v
```

The tests use private temporary fixtures and stubs. Check that faulty copies preserve prior bytes, readiness failures propagate and repeated success preserves unrelated data. Actual image provenance, deployment access, storage, authentication and runtime operation require separate evidence.
