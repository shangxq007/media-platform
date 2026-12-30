# Local development with Docker Compose

Use [the development Compose file](../docker-compose.dev.yml) on a private host.
Check project ownership, volumes and ports before starting. Several ports bind
to all interfaces. Use a separate project for a new database. Keep the existing
project name and volumes when resuming.

## Start or resume

Use Compose v2, Java 25 and the Gradle wrapper. Supply distinct local values for
`POSTGRES_PASSWORD`, `SPRING_FLYWAY_PASSWORD`, `SPRING_DATASOURCE_PASSWORD` and
`WORKER_DATASOURCE_PASSWORD` through the private development environment.
Compose also requires `APP_REMOTE_WORKER_API_KEY` and a fresh
`APP_REMOTE_WORKER_INCARNATION_ID`. Keep secrets out of source control and
command output. See [development authentication](development/dev-auth.md)
before using the local token endpoint.

```bash
docker compose -f docker-compose.dev.yml config --quiet
docker compose -f docker-compose.dev.yml up -d --build
docker compose -f docker-compose.dev.yml ps -a
curl --fail --silent --show-error http://127.0.0.1:8080/healthz
```

The [initial role script](../scripts/database/compose-roles.sql) runs on a fresh
PostgreSQL 18 data directory. The `migrate` service runs [DatabaseMigration](../platform-app/src/main/java/com/example/platform/DatabaseMigration.java)
as `mp_migrator` after the database is healthy. Check that it exits successfully.
The API connects as `mp_api` and [validates the existing history](../platform-app/src/main/java/com/example/platform/runtime/FlywayConfiguration.java).
For missing, pending or unknown history preserve the volume and follow the
[Flyway policy](database/flyway-migration-baseline.md) and [migration inventory](../platform-app/src/main/resources/db/migration/).
Changing bootstrap variables does not rotate roles in an existing database.

For an IDE session, start `db` and `migrate` only. After successful migration,
provide `SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5432/platform`,
`SPRING_DATASOURCE_USERNAME=mp_api` and the matching private runtime password.
Use the intended local authentication profile and run `./gradlew :platform-app:bootRun`.
Stop the Compose API first if it holds port 8080.

## Check local services

| Service | Host port | What to check |
|---|---|---|
| db | 5432 | PostgreSQL 18 is healthy on the expected volume |
| app | 8080 | Migration completed and `/healthz` succeeds |
| render-worker | 8090 | Local worker health and configured incarnation |
| sandbox-worker | 8091 | Local sandbox health and limits |
| object-storage | 9000, 9001 | Optional `s3` profile with persistent RustFS data |

## Check object reads and writes

The client belongs to [S3BlobStorageProvider](../storage-module/src/main/java/com/example/platform/storage/infrastructure/S3BlobStorageProvider.java).
[S3ObjectMaterializer](../storage-module/src/main/java/com/example/platform/storage/infrastructure/S3ObjectMaterializer.java)
streams one object version into a temporary file. The caller removes a successful
file. Keep internal locators, temporary paths and signed links out of public responses.

These tests cover the SDK against an in-process loopback fixture, configuration
and the runtime boundary. They need no persistent service.

```bash
./gradlew :storage-module:test --tests '*S3BlobStorageProviderTest' \
  --tests '*S3BlobStorageProviderIsObjectNotFoundTest' --tests '*S3ClientSettingsResolverTest' \
  --tests '*S3ObjectMaterializerTest' --tests '*StorageRuntimeServiceBoundaryTest'
```

### Real RustFS fixture

Use a dedicated disposable loopback-only RustFS instance. Supply `TEST_RUSTFS_PORT`,
`TEST_RUSTFS_RUN_ID` (UUID), `TEST_RUSTFS_ACCESS_KEY` and `TEST_RUSTFS_SECRET_KEY`
from the fixture owner. Prepare the empty bucket `r10a-<run UUID>` with an identity
limited to listing that bucket and reading, writing and removing its objects.
Keep the ordinary Compose data volume separate.

```bash
./gradlew :storage-module:test --tests '*S3ObjectMaterializerIntegrationTest' --rerun
```

Require all four cases to execute. An unconfigured fixture leaves this check
unverified. If a write or cleanup outcome is unknown, reconcile the run bucket
before retrying. The owner verifies cleanup and retires only its disposable fixture.

## Check rendering separately

Object round trips alone cannot verify FFmpeg, access grants or delivery.
Follow [the editing and rendering path](architecture/current/current-module-status.md)
and run [WorkerRenderIntegrationIT](../platform-app/src/test/java/com/example/platform/runtime/render/WorkerRenderIntegrationIT.java)
through the controlled [PostgreSQL test inventory](../shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt).
Record the actual engine and output checks with the relevant role.

## Stop with data retained

```bash
docker compose -f docker-compose.dev.yml stop
```

For a port conflict, identify the owning project before starting or stopping a
service. For an authentication error, verify the role and credential source for
the selected volume without printing secret values.
