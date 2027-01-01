package com.example.platform.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.shared.test.PostgresTestContainerSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** One private attempt per Worker test with the reviewed CPU policy and the staged plugin. */
public abstract class ControlledWorkerContext extends PostgresTestContainerSupport {
    protected static final String TENANT = "tenant-fr-e2e";
    protected static final String PROJECT = "project-fr-e2e";

    // The local PG18 controller binds the Gradle outputs
    // read-only and gives each attempt its own writable scratch outside the checkout.
    protected static final Path WORK = attemptRoot();
    private static final Path PROVIDER_BUILD = providerBuild();
    private static final Path FFMPEG = runtimeTool("ffmpeg");
    protected static final Path FFPROBE = runtimeTool("ffprobe");

    private static Path attemptRoot() {
        if (!PROVIDER.isIsolatedLocalResource() || !"pgsuite".equals(PROVIDER.runId())) {
            throw new IllegalStateException("Controlled local PG18 suite required");
        }
        Path scratch = Path.of(System.getProperty("media.platform.pg18.scratch"));
        if (!scratch.isAbsolute() || !scratch.equals(scratch.normalize()) || scratch.startsWith("/tmp")
                || !Files.isDirectory(scratch) || Files.isSymbolicLink(scratch) || !Files.isWritable(scratch)) {
            throw new IllegalStateException("Missing private worker scratch");
        }
        return scratch.resolve("worker-render-integration");
    }

    private static Path providerBuild() {
        try {
            Path tests = Path.of(ControlledWorkerContext.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI());
            if (!tests.endsWith("_platform-app/classes/java/test") || !tests.equals(tests.toRealPath())
                    || Files.isWritable(tests)) {
                throw new IllegalStateException("Expected the read-only test build");
            }
            return tests.getParent().getParent().getParent().resolveSibling("_ffmpeg-provider-module");
        } catch (java.io.IOException | java.net.URISyntaxException e) {
            throw new IllegalStateException("Cannot verify the test build", e);
        }
    }

    private static Path readOnlyInput(String relative) {
        Path path = PROVIDER_BUILD.resolve(relative);
        try {
            if (path.isAbsolute() && path.equals(path.toRealPath()) && Files.isRegularFile(path)
                    && Files.isReadable(path) && !Files.isWritable(path)) {
                return path;
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Unavailable worker input " + relative, e);
        }
        throw new IllegalStateException("Invalid worker input " + relative);
    }

    private static Path runtimeTool(String name) {
        Path built = readOnlyInput("ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl/" + name);
        Path mounted = Path.of("/usr/local/lib/media-platform/ffmpeg", name);
        try {
            if (Files.isSameFile(built, mounted) && mounted.equals(mounted.toRealPath())
                    && !Files.isWritable(mounted) && Files.isExecutable(mounted)) {
                return mounted;
            }
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Missing read-only runtime for " + name, e);
        }
        throw new IllegalStateException("Wrong worker runtime for " + name);
    }

    @DynamicPropertySource
    protected static void harnessProperties(DynamicPropertyRegistry registry) throws Exception {
        // Apply the canonical migrations to the isolated PG18 database explicitly
        // (the worker context does not auto-run Flyway in this slice).
        org.flywaydb.core.Flyway.configure()
                .dataSource(jdbcUrl(), username(), password())
                .locations("classpath:db/migration")
                .baselineOnMigrate(false)
                .load()
                .migrate();

        installWorkerFixture();
        Files.createDirectory(WORK);
        Path plugins = Files.createDirectory(WORK.resolve("plugins"));
        Path workspace = Files.createDirectories(WORK.resolve("workspace"));
        Files.createDirectories(WORK.resolve("staging"));
        Files.createDirectories(WORK.resolve("work"));
        Files.createDirectories(WORK.resolve("object-store"));
        Files.createDirectories(WORK.resolve("local-storage"));

        // Provide the real provider plugin JAR to the PF4J host.
        Path pluginJar = readOnlyInput("libs/ffmpeg-provider-plugin-1.3.0.jar");
        Path staged = Files.copy(pluginJar, plugins.resolve(pluginJar.getFileName()));
        assertThat(Files.mismatch(pluginJar, staged)).isEqualTo(-1L);

        registry.add("platform.ffmpeg-worker.plugins-directory", () -> plugins.toString());
        registry.add("platform.ffmpeg-worker.workspace-root", () -> workspace.toString());
        registry.add("platform.ffmpeg-worker.staging-root", () -> WORK.resolve("staging").toString());
        registry.add("platform.ffmpeg-worker.work-root", () -> WORK.resolve("work").toString());
        registry.add("platform.ffmpeg-worker.sandbox.ffmpeg", () -> FFMPEG.toString());
        registry.add("platform.ffmpeg-worker.sandbox.ffprobe", () -> FFPROBE.toString());
        registry.add("platform.ffmpeg-worker.sandbox.bwrap", () -> "/usr/bin/bwrap");
        registry.add("platform.ffmpeg-worker.publication.project-id", () -> PROJECT);
        registry.add("platform.ffmpeg-worker.publication.storage-provider", () -> "local-object-store");
        registry.add("app.cover-image.storage.root", () -> WORK.resolve("object-store").toString());
        registry.add("app.storage.local-root", () -> WORK.resolve("local-storage").toString());
        registry.add("app.cover-image.work-root", () -> WORK.resolve("cover-work").toString());
        registry.add("platform.ffmpeg-worker.materialization-root", () -> WORK.resolve("materialized").toString());
    }

    /** The same reviewed CPU policy as the packaged local test, never learned from this Worker. */
    private static void installWorkerFixture() throws Exception {
        String policy = Files.readString(Path.of(System.getProperty("project.root.dir"),
                "scripts/dev/_local_validation/reviewed-test-cpu-5.json"));
        try (var connection = PROVIDER.openConnection()) {
            connection.setAutoCommit(false);
            var db = new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(
                    connection, true));
            db.update("insert into identity.tenant(id,name,created_at) values (?,'FR-E2E',now())", TENANT);
            db.update("""
                    insert into identity.workspace(id,tenant_id,name,created_at,updated_at)
                    values ('workspace-fr-e2e',?,'FR-E2E',now(),now())
                    """, TENANT);
            db.update("""
                    insert into identity.project(id,tenant_id,workspace_id,name,created_at)
                    values (?,?,'workspace-fr-e2e','FR-E2E',now())
                    """, PROJECT, TENANT);
            db.update("insert into worker_fabric.wf_native_host values ('local',1)");
            db.update("""
                    insert into worker_fabric.wf_native_enrollment
                    (node_id,login_name,host_id,tenant_id,workspace_id,label,preset_version,policy_version,desired)
                    values ('local-ffmpeg',session_user,'local',?,'workspace-fr-e2e','FR-E2E',
                            'reviewed-test-cpu-5',1,?::jsonb)
                    """, TENANT, policy);
            connection.commit();
        }
    }
}
