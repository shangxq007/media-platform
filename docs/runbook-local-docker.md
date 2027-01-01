> Current database-test entry: [PostgreSQL 18 test infrastructure](../scripts/testinfra/README.md). Older container/H2 test instructions below are superseded for database tests and do not authorize them. Application startup remains a separate contract.

# Local Docker Runbook

Choose a [Compose combination and private inputs](deployment/DEPLOY.md) first. Use a private Linux host. The API and two remote execution services build from the repository root. Run these scripts from that root.

| Command | Scope |
| --- | --- |
| `bash scripts/infra-validate.sh` | Check the default Compose configuration, template, ignored private files, infrastructure files and script syntax. |
| `bash scripts/local-docker-test.sh` | Start a unique default project, wait for the API, run anonymous probes and stop that project. Record its printed name. Volumes persist. |
| `bash scripts/smoke-local.sh http://127.0.0.1:8080` | Check a running local API without sending credentials or creating records. |

A failed database check needs the original project name, migration exit status and database version. For the two application stacks use `pg_isready -U platform -d platform` in the matching db service. Preserve the volumes and follow the [migration policy](database/flyway-migration-baseline.md). A healthy database alone does not establish migration success.

Check the top-level status of both /healthz and /readyz. Readiness can be degraded even with HTTP 200. Anonymous requests for projects and render jobs should be denied. A denial alone does not prove that a route works. Use the [authenticated walkthrough](development/canonical-baseline.md#private-startup-and-recovery) to check project access, render submission and retrieval. Keep the sandbox restrictions if its namespace probe fails.
