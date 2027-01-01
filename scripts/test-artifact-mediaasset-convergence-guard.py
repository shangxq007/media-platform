#!/usr/bin/env python3
"""Regression checks for deletion of legacy MediaAsset/MediaProbe authority."""
from pathlib import Path
import re
import subprocess
import importlib.util

ROOT = Path(__file__).resolve().parents[1]
guard = ROOT / "scripts/verify-artifact-mediaasset-convergence.py"
source = guard.read_text()
spec = importlib.util.spec_from_file_location("artifact_convergence_guard", guard)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)

for reader in ("InternalTimelineCandidateAdapter.java", "TimelineDocumentJsonSerializer.java"):
    path = ROOT / "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app" / reader
    body = path.read_text()
    if module.source_failures(path, body):
        raise SystemExit(f"explicit retired-field rejection flagged in {reader}")
    for location, mutant in ((path, body + ' class Write { String mediaAssetId; }'),
                             (path, body.replace('throw new', 'return new')),
                             (Path("Unrelated.java"), body)):
        if not module.source_failures(location, mutant):
            raise SystemExit(f"secondary identity or removed rejection missed in {reader}")

for retired_writer in ('@PostMapping("/upload/raw-media") void upload() {}',
               '@Bean RawMediaProductRegistrationFacade register() {}'):
    if not module.source_failures(Path("Renamed.java"), retired_writer):
        raise SystemExit("retired raw upload writer was not rejected")

# Negative fixture: a deleted authority reintroduced as a default-profile Spring
# bean/adapter must fail the role-aware guard before packaging.
negative = """
import org.springframework.stereotype.Component;
@Component
final class MediaProbePortAdapter implements MediaProbePort { }
"""
if not module.source_failures(Path("negative-fixture.java"), negative):
    raise SystemExit("negative reachability fixture was not rejected")

for statement in (
        'db.insertInto(Tables.MEDIA_STREAM)',
        'var table = Tables.MEDIA_STREAM.as("track"); db.insertInto(table)',
        'var table = MEDIA_STREAM; var other = table; db.update(other)',
        'var alias = Tables.MEDIA_STREAM; db.deleteFrom(alias)',
        'db.deleteFrom(MEDIA_STREAM)',
        'jdbc.update("update media.media_stream set codec = ?")',
        'jdbc.update("delete from \\"media\\".\\"media_stream\\"")',
        'MediaStreamQueries stale'):
    if not module.source_failures(Path("Renamed.java"), "class Renamed { " + statement + "; }"):
        raise SystemExit("stream persistence or registration survived retirement: " + statement)
if module.source_failures(Path("Pin.java"), "class Pin { String kind = SourceKind.MEDIA_STREAM.name(); }"):
    raise SystemExit("valid stream pin definition rejected")

for mutation in (
    "dsl.insertInto(PRODUCT).values(id);",
    "var dep = Tables.PRODUCT_DEPENDENCY.as(alias); dsl.deleteFrom(dep);",
    'dsl.execute("update render.product set status = ?");',
):
    if "retired render Product writer" not in module.authority_violations(mutation):
        raise SystemExit("retired Product writer survived")
if module.authority_violations("dsl.selectFrom(PRODUCT);"):
    raise SystemExit("historical Product reads must remain possible")
bridge = {Path("Lookup.java"): "class Lookup implements Finder { ProductRepository repo; }",
          Path("Middle.java"): "class Middle { Finder finder; }"}
for endpoint in (
        'class Renamed { Middle lookup; String mediaId; }',
        '@RequestMapping("/api/preview") class Renamed { Middle middle; }',
        'class Renamed { Middle middle; String renderJobId; void read(){ row.metadataJson(); } }'):
    if not module.indirect_product_reads({**bridge, Path("Renamed.java"): endpoint}):
        raise SystemExit("indirect Product preview or status lookup survived")
if module.indirect_product_reads({**bridge, Path("Real.java"): "class Real { ArtifactScope scope; String preview; }"}):
    raise SystemExit("unrelated Artifact preview rejected")
if not module.source_failures(Path("Scan.java"), "class Scan { ProductRepository repo; void read(){repo.findLatest(id, kind);} }"):
    raise SystemExit("unscoped Product scan survived")
if not module.retired_surface(Path("helper.ts"), "return { productId: 'id-' + Date.now() }"):
    raise SystemExit("simulated upload returned a client-generated identity")
if module.retired_surface(Path("legitimate.ts"), "return { productId: response.productId }"):
    raise SystemExit("unrelated product response rejected")

for preview_fixture in (
        '@RestController @RequestMapping("/api/preview") class Renamed { @PostMapping("/media") void write() {} }',
        '@PostMapping("/api/preview/" + "media") void accept() {}',
        'class Helper { String id = "prod_" + "preview_" + requestId; }'):
    if not module.source_failures(Path("Renamed.java"), preview_fixture):
        raise SystemExit("renamed preview registration accepted")
if module.source_failures(Path("Read.java"), '@GetMapping("/{artifactId}/content") byte[] preview() {}'):
    raise SystemExit("valid source preview rejected")

# Positive fixture: explicitly classified historical/schema vocabulary remains
# allowed when it has no production Spring role.
positive = """
// historical schema column: media_asset_id; retained for migration history
final class HistoricalMediaSchemaReference { }
"""
if module.source_failures(Path("historical-fixture.java"), positive):
    raise SystemExit("classified historical fixture was rejected")
for marker in (
    "DELETED_LEGACY_TYPES", "MediaAuthorization", "MediaProbePortAdapter",
    "MediaProbePort", "MediaAssetService", "MediaProbeService",
    "deleted legacy production type remains reachable",
):
    if marker not in source:
        raise SystemExit(f"guard missing deletion marker: {marker}")

for rel in (
    "modules/assets/media-module/src/main/java/com/example/platform/media/app/MediaAuthorization.java",
    "modules/assets/media-module/src/main/java/com/example/platform/media/app/MediaAssetService.java",
    "modules/assets/media-module/src/main/java/com/example/platform/media/app/MediaProbeService.java",
    "modules/assets/media-module/src/main/java/com/example/platform/media/api/MediaProbes.java",
    "modules/assets/media-module/src/main/java/com/example/platform/media/domain/probe/MediaProbePort.java",
    "modules/rendering/render-module/src/main/java/com/example/platform/render/infrastructure/media/MediaProbePortAdapter.java",
):
    if (ROOT / rel).exists():
        raise SystemExit(f"deleted legacy path still exists: {rel}")

# Production source may retain historical MediaAsset vocabulary, but no deleted
# authority type may remain reachable in src/main/java.
for path in ROOT.glob("**/src/main/java/**/*.java"):
    text = re.sub(r"/\*.*?\*/", "", path.read_text(), flags=re.S)
    text = re.sub(r"//.*", "", text)
    for name in ("MediaAuthorization", "MediaAssetService", "MediaProbeService", "MediaProbes", "MediaProbePort", "MediaProbePortAdapter"):
        if re.search(rf"\b{name}\b", text):
            raise SystemExit(f"deleted authority reference remains: {path}:{name}")

# R3: the retirement fence must cover the whole consumer chain. Fencing an
# upstream authority while leaving a downstream Spring bean unfenced produces an
# unrefreshable default graph (NoSuchBeanDefinitionException at context load).
if "unfenced_consumer_failures" not in source:
    raise SystemExit("guard missing fence/consumer consistency law")

import tempfile

FENCED_BEAN = """
package fixture.legacy;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
@Service
@Profile("legacy-media-disabled")
public class LegacyAuthority { }
"""
GAP_CONSUMER = """
package fixture.live;
import org.springframework.stereotype.Service;
@Service
public class LiveConsumer { LiveConsumer(fixture.legacy.LegacyAuthority authority) { } }
"""
FENCED_CONSUMER = """
package fixture.live;
import org.springframework.stereotype.Service;
import org.springframework.context.annotation.Profile;
@Service
@Profile("legacy-media-disabled")
public class DisabledConsumer { DisabledConsumer(fixture.legacy.LegacyAuthority authority) { } }
"""


def write_fixture_tree(root: Path, *sources: tuple[str, str]) -> None:
    for rel, body in sources:
        target = root / "src/main/java" / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(body)


with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    write_fixture_tree(tree, ("fixture/legacy/LegacyAuthority.java", FENCED_BEAN),
                       ("fixture/live/LiveConsumer.java", GAP_CONSUMER))
    if not module.unfenced_consumer_failures(tree):
        raise SystemExit("unfenced consumer of a fenced authority was not rejected")

with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    write_fixture_tree(tree, ("fixture/legacy/LegacyAuthority.java", FENCED_BEAN),
                       ("fixture/live/DisabledConsumer.java", FENCED_CONSUMER))
    if module.unfenced_consumer_failures(tree):
        raise SystemExit("consistently fenced consumer chain was rejected")

# A renamed or previously classified path cannot grant itself an exemption.
for invalid in (
    "record Input(String mediaAssetId, String artifactId) {}",
    "record Renamed(String assetId, String artifactId, String contentDigest) {}",
    "class Renamed { private String assetId; ArtifactId artifactId; String contentDigest; }",
    'record Other(@JsonProperty("assetId") String source, ArtifactId artifactId, String mediaStreamId) {}',
    'record Ordered(@JsonProperty(required=true, value="assetId") String source, ArtifactId artifactId, String contentDigest) {}',
    'record Alias(@JsonProperty(value="assetId") String source, ArtifactId artifactId, String contentDigest) {}',
    "class Adapter { MediaAssets repo; }",
    "class Reader { Object old = new FfprobeMediaProbeNormalizer(); }",
    "@Service class Handler { MediaAuthorization auth; }",
    "@Bean MediaAssetResolver resolver() { return new MediaAssetResolver(); }",
    '@Profile("legacy-media-disabled") class AlternateWriter {}',
    'class Storage { String sql = "select * from media_asset"; }',
    'class Input { String url="https://example.invalid"; MediaAssetId id; }',
):
    if not module.source_failures(Path("TimelineMediaClipOperationService.java"), invalid):
        raise SystemExit(f"unrejected retired source: {invalid}")
for valid in (
    "record Source(ArtifactId artifactId, ContentDigest contentDigest, MediaStreamId mediaStreamId) {}",
    "class Two { record A(String assetId) {} record B(String artifactId, String contentDigest) {} }",
    "@Component class Reader { MediaProbeObservation raw; MediaTime duration; }",
):
    if module.source_failures(Path("Current.java"), valid):
        raise SystemExit(f"live media facts incorrectly rejected: {valid}")

for nested in (
    {"items": {"properties": {"mediaAssetId": {}}}},
    {"allOf": [{"properties": {"assetId": {}}}, {"$ref": "#/components/schemas/Pin"}]},
):
    schemas = {"Pin": {"properties": {"artifactId": {}, "contentDigest": {}}}, "Wrapper": nested}
    if not module.schema_failures({"components": {"schemas": schemas}}):
        raise SystemExit("nested dual identity missed")
    del schemas["Wrapper"]
    if module.schema_failures({"components": {"schemas": schemas}}):
        raise SystemExit("single pin schema rejected")

# V27: the published Timeline source-validation port must keep a default-profile
# implementation, and that implementation must not be backed by a retired media authority.
if "timeline_source_validation_failures" not in source:
    raise SystemExit("guard missing Timeline source validation law")

FENCED_PORT_IMPLEMENTATION = """
package fixture.timeline;
import org.springframework.stereotype.Component;
import org.springframework.context.annotation.Profile;
@Component
@Profile("legacy-media-disabled")
class LegacySourceValidator implements TimelineSourceValidation { }
"""
ARTIFACT_NATIVE_IMPLEMENTATION = """
package fixture.timeline;
import org.springframework.stereotype.Component;
@Component
class ArtifactPinValidator implements TimelineSourceValidation {
    ArtifactSourcePinAuthority pins;
    ArtifactSourceFactsQuery sourceFacts;
    Object validate(Binding binding, String tenant, String project) {
        var resolution = pins.resolvePin(tenant, project, binding.artifactId(), binding.contentDigest());
        var failure = switch (resolution.outcome()) { case RESOLVED -> null; default -> "invalid"; };
        return failure == null ? validateFacts(binding, tenant, project) : invalid(failure);
    }
    Object validateFacts(Binding binding, String tenant, String project) {
        var facts = sourceFacts.find(tenant, project, binding.artifactId(), binding.contentDigest());
        if (facts.isEmpty()) return invalid("missing");
        return check(binding.mediaStreamId(), binding.sourceRange());
    }
}
"""
MEDIA_BACKED_DEFAULT_IMPLEMENTATION = """
package fixture.timeline;
import org.springframework.stereotype.Component;
@Component
class MediaBackedValidator implements TimelineSourceValidation {
    private final com.example.platform.media.api.MediaAssets media;
}
"""

with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    write_fixture_tree(
        tree, ("fixture/timeline/LegacySourceValidator.java", FENCED_PORT_IMPLEMENTATION))
    if not module.timeline_source_validation_failures(tree):
        raise SystemExit("fenced-only Timeline source validation port was not rejected")

with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    write_fixture_tree(
        tree,
        ("fixture/timeline/LegacySourceValidator.java", FENCED_PORT_IMPLEMENTATION),
        ("fixture/timeline/ArtifactPinValidator.java", ARTIFACT_NATIVE_IMPLEMENTATION))
    if module.timeline_source_validation_failures(tree):
        raise SystemExit("artifact-native Timeline source validation port was rejected")

with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    write_fixture_tree(
        tree,
        ("fixture/timeline/MediaBackedValidator.java", MEDIA_BACKED_DEFAULT_IMPLEMENTATION))
    if not module.timeline_source_validation_failures(tree):
        raise SystemExit("media-backed default-profile source validation was not rejected")

for body in ("return valid();", "var answer = valid(); return answer;"):
    with tempfile.TemporaryDirectory() as tmp:
        tree = Path(tmp)
        shortcut = ARTIFACT_NATIVE_IMPLEMENTATION.replace(
            "Object validate(", "ValidationResult validate(Binding binding) {" + body + "} Object unused(")
        write_fixture_tree(tree, ("fixture/EarlyReturn.java", shortcut))
        if not any("unconditional Timeline source success" in issue
                   for issue in module.timeline_source_validation_failures(tree)):
            raise SystemExit("unconditional Timeline source validation was accepted")

for changed in ("resolution.outcome()", "facts.isEmpty()", "invalid(failure)", "binding.contentDigest()", "binding.artifactId()", "binding.mediaStreamId()", "binding.sourceRange()"):
    with tempfile.TemporaryDirectory() as tmp:
        tree = Path(tmp)
        write_fixture_tree(tree, ("fixture/Renamed.java", ARTIFACT_NATIVE_IMPLEMENTATION.replace(changed, "wrong")))
        if not module.timeline_source_validation_failures(tree):
            raise SystemExit(f"unvalidated Artifact pin: {changed}")
with tempfile.TemporaryDirectory() as tmp:
    if not module.timeline_source_validation_failures(Path(tmp)):
        raise SystemExit("empty validator discovery")
with tempfile.TemporaryDirectory() as tmp:
    valid = module.default_context_factories(
        Path("applications/platform-app/src/main/java/com/example/platform/datasource/DataSourceConfiguration.java"),
        "@Bean @Primary public DSLContext dslContext(DataSource source){return create(source);}")
    duplicate = module.default_context_factories(Path("Renamed.java"),
        "@Bean public org.jooq.DSLContext renamed(){return build();}")
    if module.context_failures(valid) or not module.context_failures(valid + duplicate) or not module.context_failures([]):
        raise SystemExit("invalid default context selection")
    for name, content in [
        ("settings.gradle.kts", 'include(":federation-query-module")'),
        ("settings.gradle.kts", 'implementation("org.springframework.boot:spring-boot-starter-graphql")'),
        ("application-temporal.yml", "spring.graphql.path: /query"),
        ("schema.graphqls", "type Query { ok: Boolean }"),
        ("frontend/src/request.ts", "fetch('/graph' + 'ql')"),
        ("frontend/package.json", '{"dependencies":{"graphql-request":"1"}}'),
        ("META-INF/services/test", "old.TimelineAssetGcScheduler"),
        ("build.gradle.kts", 'implementation(project(":scheduler-module"))'),
        ("App.java", '@PostMapping("/internal/scheduler/run/{key}") String run(){return "TRIGGERED";}'),
        ("profiles/app.yaml", "app:\n  cloud-resource:\n    enabled: false"),
        ("profiles/application.yml", "---\napp:\n  'cloudResource': {enabled: true}"),
        ("profiles/application.yml", "app: {cloud-resource: {enabled: true}}"),
        ("modules/assets/media-module/build.gradle.kts", 'api(project(":storage-module"))'),
        ("modules/assets/media-module/build.gradle.kts", 'implementation(project(":identity-" + "access-module"))'),
        ("modules/assets/media-module/build.gradle.kts", 'compileOnly(projects.storageModule)'),
        ("application.yml", "app.cloud-resource.enabled: true"),
        ("settings.gradle.kts", 'include("composite-resource-module")'),
        ("NewPin.java", 'import com.example.platform.compositeresource.domain.CompositeResourceVersion;'),
        ("Alternate.java", "class Alternate { void run(){storage.deleteStorageUri(uri);} }"),
        ("Alternate.java", '@RequestMapping("/api/render/client-exports") class Alternate {}'),
    ]:
        path = Path(tmp) / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content)
        if not module.retired_surface(path, path.read_text()):
            raise SystemExit(f"missed retired surface in {name}")
    for name, content in [
        ("audit/app/AuditCategory.java", "enum AuditCategory {\n GRAPHQL_OPERATION,\n OTHER }"),
        ("application.yml", "app:\n  storage: true\nother:\n  cloud-resource: false"),
        ("modules/assets/media-module/build.gradle.kts", 'api(project(":shared-kernel")) // project(":storage-module")'),
        ("GraphAlgorithms.java", "class GraphAlgorithms { /* former /graphql route */ }"),
        ("Delivery.java", "class Delivery { void fetch(){delivery.read(artifactId);} }"),
    ]:
        if module.retired_surface(Path(tmp) / name, content):
            raise SystemExit(f"legitimate owner rejected in {name}")
with tempfile.TemporaryDirectory() as tmp:
    tree = Path(tmp)
    index = Path("foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt")
    target = tree / index
    target.parent.mkdir(parents=True)
    registered = (ROOT / index).read_text().splitlines()
    moved = ["com.example.platform." + n for n in ("datasource.DataSourceConfigurationTest",
             "datasource.DslContextRegistryTest", "component.ComponentBatchAssemblyTest", "health.HealthControllerTest",
                  "preview.PreviewUploadHttpTest", "preview.OutboxOpenApiTest", "component.timeline.TimelineSourceValidationArtifactPinWiringTest")]
    for suite in moved:
        source = Path("applications/platform-app/src/test/java", suite.replace(".", "/") + ".java")
        (tree / source).parent.mkdir(parents=True, exist_ok=True)
        (tree / source).write_bytes((ROOT / source).read_bytes())
    target.write_text("\n".join(registered))
    if module.assembly_selection_failures(tree):
        raise SystemExit("application suite registration is incomplete")
    for suite in moved:
        rows = [row for row in registered if row != "local " + suite]
        for changes in ([], ["local " + suite] * 2, ["other " + suite]):
            target.write_text("\n".join(rows + changes))
            if module.assembly_selection_failures(tree) != ["missing or ambiguous application regression: " + suite]:
                raise SystemExit("incorrect execution selection accepted: " + suite)
print("Retirement fixtures: profiles, media dependencies, local application suites and default context passed")
result = subprocess.run(["python3", str(guard)], cwd=ROOT, text=True, capture_output=True)
if result.returncode != 0:
    raise SystemExit(result.stdout + result.stderr)
print("Artifact MediaAsset deletion regression: PASS")
