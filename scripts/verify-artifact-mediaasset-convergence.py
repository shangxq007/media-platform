#!/usr/bin/env python3
"""Fail-closed static guard for the Artifact-only convergence boundary."""
from pathlib import Path
import argparse
import json
import re

DEFAULT_ROOT = Path(__file__).resolve().parents[1]

LEGACY_PROFILE = '@Profile("legacy-media-disabled")'
SPRING_ROLES = ("@RestController", "@Controller", "@Service", "@Component", "@Repository", "@Bean")
DELETED_LEGACY_TYPES = (
    "ProductRuntimeService", "ProductRepository", "ProductDependencyRepository",
    "CaptionTemplateResultLookupService", "CaptionTemplateDeliveryStatus", "CaptionTemplateRenderResultLookupResponse",
    "ProducerRuntimeService", "CapabilityCatalogService", "WhisperProducer", "RemotionProducer",
    "RawMediaUploadController", "RawMediaUploadService", "RawMediaProductRegistrationFacade",
    "PreviewArtifactQueryService", "PreviewArtifactResponse",
    "RenderJobStatusService", "RenderJobStatusResponse", "RenderJobResultResponse",
    "MediaStreamQueries", "MediaStreamRepository", "JooqMediaStreamRepository",
    "MediaAuthorization", "MediaAssetService", "MediaProbeService",
    "MediaProbes", "MediaProbePort", "MediaProbePortAdapter",
)

# A raw probe observation carries data. A repository or lifecycle authority does not.
LEGACY_AUTHORITY_CONTRACTS = DELETED_LEGACY_TYPES + (
    "MediaAssets", "MediaAssetRepository", "MediaAssetResolver",
    "MediaProbeObservationRepository", "MediaAssetArtifactLinkRepository",
    "MediaAsset", "MediaAssetId", "MediaAssetRef", "MediaAssetArtifactLink",
    "FfprobeMediaProbeNormalizer",
)


def executable(text: str) -> str:
    """Keep quoted properties and URLs intact when stripping Java comments."""
    token = r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|\'(?:\\.|[^\'\\])*\'|//[^\n]*|/\*[\s\S]*?\*/'
    return re.sub(token, lambda match: " " if match[0].startswith("/") else match[0], text)


def is_java_production_source(path: Path) -> bool:
    return "src/main/java/" in str(path) and "/build/" not in str(path)

def has_spring_role(text: str) -> bool:
    return any(role in text for role in SPRING_ROLES)

def dual_identity(fields: set[str]) -> bool:
    return bool(fields & {"assetId", "assetVersionId"} and "artifactId" in fields
                and fields & {"contentDigest", "mediaStreamId"})


def source_contracts(code: str):
    """Read field names per declaration, excluding nested types and method bodies."""
    if not ("assetId" in code or "assetVersionId" in code):
        return
    tokens = re.findall(r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|[a-zA-Z_$]\w*|[{}();,=]', code)
    property_names = set()
    for start, name in enumerate(tokens):
        if name != "JsonProperty" or tokens[start + 1:start + 2] != ["("]:
            continue
        for pos in range(start + 2, len(tokens)):
            if tokens[pos] == ")":
                break
            if tokens[pos].startswith('"') and (pos == start + 2 or tokens[pos - 2:pos] == ["value", "="]):
                property_names.add(pos)
    depth, declarations = 0, []
    for i, token in enumerate(tokens):
        if token in ("class", "record", "interface") and i + 1 < len(tokens) and tokens[i + 1].isidentifier():
            declarations.append((depth, set()))
        if token == "{":
            depth += 1
        elif token == "}":
            depth -= 1
            if declarations and depth == declarations[-1][0]:
                yield declarations.pop()[1]
        elif declarations:
            base, fields = declarations[-1]
            if depth <= base + 1:
                if i in property_names:
                    fields.add(token[1:-1])
                elif i + 1 < len(tokens) and tokens[i + 1] in {",", ";", ")", "="}:
                    fields.add(token)


def schema_failures(runtime: dict) -> list[str]:
    schemas = runtime.get("components", {}).get("schemas", {})
    if not schemas:
        return ["no public schemas discovered"]
    failures = []

    def fields(node, seen):
        names = set(node.get("properties", {}))
        ref = node.get("$ref", "").removeprefix("#/components/schemas/")
        if ref in schemas and ref not in seen:
            names.update(fields(schemas[ref], seen | {ref}))
        for part in node.get("allOf", []):
            names.update(fields(part, seen))
        return names

    def visit(node, path):
        if isinstance(node, dict):
            names = fields(node, set())
            if "mediaAssetId" in names or dual_identity(names) or node.get("name") == "mediaAssetId":
                failures.append(f"dual identity in public schema: {path}")
            for key, child in node.items():
                visit(child, f"{path}/{key}")
        elif isinstance(node, list):
            for index, child in enumerate(node):
                visit(child, f"{path}/{index}")

    visit(runtime, "#")
    return failures


def table_mutation(code: str, table: str) -> bool:
    """Track direct table use, jOOQ aliases and local reassignments, not stream values."""
    operation = r"\b(?:insertInto|update|deleteFrom|mergeInto|truncate)\s*\(\s*"
    aliases = set(re.findall(r"\b(\w+)\s*=\s*" + table + r"(?=\s*(?:;|\.as\s*\())", code))
    while aliases:
        names = r"(?:" + "|".join(map(re.escape, aliases)) + r")\b"
        if re.search(operation + names, code):
            return True
        more = set(re.findall(r"\b(\w+)\s*=\s*" + names + r"\s*(?:;|\.as\s*\()", code))
        if more <= aliases:
            break
        aliases.update(more)
    return bool(re.search(operation + table, code))


def indirect_product_reads(units: dict[Path, str]) -> list[str]:
    """Walk named Java dependencies, including interface-to-implementation links."""
    consumers = {}
    for path, code in units.items():
        for token in set(re.findall(r"\b[A-Z]\w*\b", code)):
            consumers.setdefault(token, set()).add(path)
    pending = ["ProductRuntimeService", "ProductRepository"]
    seen = set()
    problems = []
    while pending:
        for path in consumers.get(pending.pop(), ()):
            if path in seen:
                continue
            seen.add(path)
            code = units[path]
            pending.extend(re.findall(r"\b(?:class|interface|record|implements)\s+([A-Z]\w*)", code))
            if (re.search(r'(?i)/preview\b|\b\w*preview\w*\b|\bmediaId\b', code)
                    or re.search(r'\b(?:renderJobId|timelineRevisionId)\b', code)
                    and re.search(r'\b(?:metadataJson|readTree|readValue)\s*\(', code)):
                problems.append(f"preview or render state depends on media Product: {path}")
    return problems


def authority_violations(code: str) -> set[str]:
    findings = set()
    for contract in LEGACY_AUTHORITY_CONTRACTS:
        if re.search(rf"\b{contract}\b", code):
            findings.add(contract)
    if re.search(r"\b(?:getMediaAssetId|setMediaAssetId|mediaAssetId|media_asset_id)\b", code):
        findings.add("dual media identity")
    if re.search(r"\b(?:[Mm]ediaAsset\w*|media_asset\w*|media-asset\w*)\b", code) and not findings:
        findings.add("legacy media asset dependency")
    routes = re.sub(r'"\s*\+\s*"', '', code)
    if (re.search(r"/upload/raw-media\b|/api/preview/media\b|\bprod_preview_|\b(?:registerPreview|uploadPreview)\s*\(", routes)
            or (re.search(r'@RequestMapping\b[^)]*"/api/preview/?"', routes)
                and re.search(r'@(?:Post|Request)Mapping\b[^)]*"/?media/?"', routes))):
        findings.add("retired independent preview registration")
    if (re.search(r'\b(?:ProductRuntimeService|ProductRepository)\b', code)
            and re.search(r'\b(?:findByAsset|findLatest|findByProject|findBySourceTimelineRevisionId)\s*\(', code)):
        findings.add("retired unscoped Product scan")
    if "legacy-media-disabled" in code:
        findings.add("retired profile")
    if re.search(r"\b(?:media_asset|media_assets|media_asset_versions|media_asset_artifact)\b", code, re.I):
        findings.add("legacy persistence")
    # The historical relation remains in applied migrations. Stream value objects and
    # Timeline's MEDIA_STREAM source kind do not confer persistence ownership.
    if table_mutation(routes, r"(?:\w+\.)*PRODUCT(?:_DEPENDENCY)?\b") or re.search(
            r'\b(?:insert\s+into|update|delete\s+from|merge\s+into|truncate(?:\s+table)?)\s+(?:render\.)?product(?:_dependency)?\b',
            code.replace('\\"', '').replace('"', ''), re.I):
        findings.add("retired render Product writer")
    if table_mutation(routes, r"(?:\w+\.)*MEDIA_STREAM\b") or re.search(
            r'\b(?:insert\s+into|update|delete\s+from|merge\s+into|truncate(?:\s+table)?)\s+(?:media\.)?media_stream\b',
            code.replace('\\"', '').replace('"', ''), re.I):
        findings.add("retired stream writer")
    if any(dual_identity(fields) for fields in source_contracts(code)):
        findings.add("alternate materialized source identity")
    return findings


def source_failures(path: Path, text: str) -> list[str]:
    """Return role-aware failures for one production source unit."""
    failures = []
    code = executable(text)
    # A literal used only to reject a retired property is not a writable field.
    # Bind the two witnessed checks to their precise owner and denial statement.
    readers = Path("modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app")
    inspected = code
    if path.parts[-len(readers.parts)-1:] == (*readers.parts, "InternalTimelineCandidateAdapter.java"):
        inspected = re.sub(r'if \(clipNode\.has\("mediaAssetId"\)\) \{\s*throw new TimelineCanonicalRejectionException\(',
                           'throw new TimelineCanonicalRejectionException(', code, count=1)
    elif path.parts[-len(readers.parts)-1:] == (*readers.parts, "TimelineDocumentJsonSerializer.java"):
        inspected = re.sub(r'JsonNode former = clip\.remove\("mediaAssetId"\);\s*'
                           r'if \(!historical && former != null\) throw new IllegalArgumentException\("Unexpected retired source field"\);',
                           '', code, count=1)
    for violation in sorted(authority_violations(inspected)):
        kind = "deleted legacy production type remains reachable" if violation in DELETED_LEGACY_TYPES else "retired media dependency"
        failures.append(f"{kind}: {path}:{violation}")
    # Fail closed on manual registrations, @Bean methods, component scans, and
    # interface/adaptor wiring that names a deleted authority.
    if re.search(r"@Bean[\s\S]{0,240}(?:" + "|".join(map(re.escape, DELETED_LEGACY_TYPES)) + r")", code):
        failures.append(f"manual bean registration names deleted authority: {path}")
    if re.search(r"@(?:ComponentScan|Import)[\s\S]{0,300}(?:MediaAuthorization|MediaAssetService|MediaProbeService|MediaProbes|MediaProbePort|MediaProbePortAdapter)", code):
        failures.append(f"component wiring reaches legacy media authority: {path}")
    if re.search(r"(?:implements|extends|<|\()\s*(?:" + "|".join(map(re.escape, DELETED_LEGACY_TYPES)) + r")\b", code):
        failures.append(f"legacy authority contract/adaptor wiring remains: {path}")
    return failures

# Fail closed on every production reference to deleted legacy authorities. Comments
# and historical/test-only material are intentionally excluded from this graph.

DECLARATION_RE = re.compile(r"public (?:final |abstract )?(?:class|interface|record|enum) (\w+)")


def fenced_authority_types(root: Path) -> dict[str, str]:
    """Map each fenced production type name to its declaring file."""
    fenced: dict[str, str] = {}
    for path in root.glob("**/src/main/java/**/*.java"):
        if not is_java_production_source(path) or LEGACY_PROFILE not in path.read_text():
            continue
        code = re.sub(r"/\*.*?\*/", "", path.read_text(), flags=re.S)
        code = re.sub(r"//.*", "", code)
        for name in DECLARATION_RE.findall(code):
            fenced.setdefault(name, str(path))
    return fenced


def unfenced_consumer_failures(root: Path) -> list[str]:
    """Fail closed when a default-profile Spring bean depends on a fenced authority.

    The V21 retirement fence is only complete when the *whole* consumer chain is
    fenced. Fencing an upstream authority while leaving a downstream Spring bean
    unfenced produces a graph that cannot refresh (NoSuchBeanDefinitionException
    at context load) instead of a disabled flow.
    """
    failures: list[str] = []
    fenced = fenced_authority_types(root)
    for path in root.glob("**/src/main/java/**/*.java"):
        if not is_java_production_source(path):
            continue
        text = path.read_text()
        if LEGACY_PROFILE in text or not has_spring_role(text):
            continue
        code = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        code = re.sub(r"//.*", "", code)
        for name, owner in sorted(fenced.items()):
            if str(path) == owner:
                continue
            if re.search(rf"\b{re.escape(name)}\b", code):
                failures.append(
                    f"default-profile Spring bean depends on fenced authority {name}: {path}")
    return failures


TIMELINE_SOURCE_VALIDATION_PORT = "TimelineSourceValidation"


def timeline_source_validation_failures(root: Path) -> list[str]:
    """Fail closed on the V27 Artifact-native source-validation boundary.

    The published Timeline source-validation port must keep a default-profile implementation
    (a fenced-only port is exactly the sealed-port defect this guard exists to prevent), and that
    default-profile implementation must be Artifact-owned rather than backed by a retired media
    authority contract.
    """
    failures: list[str] = []
    default_profile_implementations: list[str] = []
    for path in root.glob("**/src/main/java/**/*.java"):
        if not is_java_production_source(path):
            continue
        text = path.read_text()
        code = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
        code = re.sub(r"//.*", "", code)
        if not re.search(rf"\bimplements\b[^{{;]*\b{TIMELINE_SOURCE_VALIDATION_PORT}\b", code):
            continue
        if LEGACY_PROFILE in text:
            continue
        if not has_spring_role(code):
            failures.append(f"unregistered Timeline source validator: {path}")
            continue
        default_profile_implementations.append(str(path))
        # String literals cannot attest an invocation. The behavioral validator
        # tests exercise the outcome, stream and range branches with real facts.
        code = re.sub(r'"(?:\\.|[^"\\])*"', '""', executable(text))
        compact = re.sub(r"\s+", "", code)
        # Reject both direct shortcuts and a success assigned to a local
        # before the entry point delegates to the scoped validation path.
        for entry in re.finditer(r"ValidationResultvalidate(?:RoutedVideo)?\([^)]*\)\{([^{}]*)", compact):
            if re.search(r"(?:return|=)(?:valid\(\)|newValidationResult\(true,)", entry[1]):
                failures.append(f"unconditional Timeline source success: {path}")
        for required in ("ArtifactSourcePinAuthority", "ArtifactSourceFactsQuery",
                         "=pins.resolvePin(tenant,project,binding.artifactId(),binding.contentDigest())",
                         "switch(resolution.outcome())", "caseRESOLVED->null",
                         "failure==null?validateFacts(", ":invalid(failure)",
                         "=sourceFacts.find(tenant,project,binding.artifactId(),binding.contentDigest())",
                         "if(facts.isEmpty())returninvalid(",
                         "binding.mediaStreamId()", "binding.sourceRange()"):
            if required not in compact:
                failures.append(f"incomplete Timeline source validation: {path}:{required}")
        for contract in LEGACY_AUTHORITY_CONTRACTS:
            if re.search(rf"\b{re.escape(contract)}\b", code):
                failures.append(
                    "default-profile Timeline source validation is backed by a retired media "
                    f"authority contract: {path}:{contract}")
    if len(default_profile_implementations) > 1:
        failures.append("competing Timeline source validators")
    if not default_profile_implementations:
        failures.append(
            f"{TIMELINE_SOURCE_VALIDATION_PORT} has no default-profile implementation")
    return failures


# Historical audit values and migration bytes remain readable. A production
# route, provider, profile or shipped client may not restore an alternate owner.
RETIRED_SURFACE = re.compile(
    r"graphql|graphiql|federation-query-module|/api/federation/query|/render/client-exports"
    r"|composite-resource-module|compositeresource\.|CompositeResourceVersion|CompositeReferenceGraph"
    r"|cloud-resource-module|app\.cloud-resource|CloudResourceConfiguration|/api/cloud-resources"
    r"|ScheduleRegistryService|/internal/scheduler/run|/scheduler/overview|FederatedQueryGateway"
    r"|ClientExport(?:Service|Controller|SessionRepository)|deleteStorageUri"
    r"|TimelineAsset(?:GcService|GcScheduler|LifecycleService)"
    r"|RenderPlanExecutionService|DagExecutionEngine|RemotionTool|MLTTool", re.I)


def default_context_factories(path: Path, text: str) -> list[str]:
    declarations = re.finditer(
        r"@(?:[\w.]+\.)?Bean\b(?P<header>[^{};]*?)\b(?:[\w.]+\.)?DSLContext\s+(?P<name>\w+)\s*\(",
        executable(text))
    return [path.as_posix() + "#" + match["name"] for match in declarations
            if not re.search(r"@(?:[\w.]+\.)?Qualifier\b", match["header"])]


def context_failures(factories: list[str]) -> list[str]:
    expected = "applications/platform-app/src/main/java/com/example/platform/datasource/DataSourceConfiguration.java#dslContext"
    return [] if factories == [expected] else [f"ambiguous default jOOQ assembly: {sorted(factories)}"]



def assembly_selection_failures(root: Path) -> list[str]:
    """The isolated executor consumes the exact local suite names, once each."""
    targets = root / "foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt"
    if not targets.is_file():
        return ["missing PostgreSQL suite selection"]
    entries = [line.split() for line in targets.read_text().splitlines()]
    failures = []
    for suite in ("datasource.DataSourceConfigurationTest", "datasource.DslContextRegistryTest",
                  "component.ComponentBatchAssemblyTest", "health.HealthControllerTest",
                  "preview.PreviewUploadHttpTest", "preview.OutboxOpenApiTest", "component.timeline.TimelineSourceValidationArtifactPinWiringTest"):
        name = "com.example.platform." + suite
        selected = [row for row in entries if len(row) >= 2 and row[1] == name]
        test = root / "applications/platform-app/src/test/java" / (name.replace(".", "/") + ".java")
        if selected != [["local", name]] or not test.is_file():
            failures.append(f"missing or ambiguous application regression: {name}")
    return failures


def cloud_catalog_property(text: str) -> bool:
    # Spring accepts both nested and flattened keys and relaxed spelling.
    # Restrict nested keys to the application namespace, including profile documents.
    app_indent = None
    for line in text.splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        indent = len(line) - len(line.lstrip())
        if app_indent is not None and indent <= app_indent:
            app_indent = None
        key = line.strip().split(":", 1)[0].split("=", 1)[0].strip(" '\"")
        key = re.sub("[-_]", "", key.lower())
        if key == "app":
            app_indent = indent
            if re.search(r"""[{,]\s*['"]?cloud[-_]?resource['"]?\s*:""", line, re.I):
                return True
        if key.split(".")[:2] == ["app", "cloudresource"] or (
                app_indent is not None and key.split(".")[0] == "cloudresource"):
            return True
    return False


def retired_surface(path: Path, text: str) -> list[str]:
    if path.suffix in {".graphql", ".graphqls", ".gql"}:
        return [f"retired platform query schema: {path}"]
    if path.suffix in {".java", ".kt", ".kts", ".gradle", ".ts", ".tsx", ".js", ".jsx", ".mjs"}:
        text = executable(text)
        # Match a route or type split into adjacent string literals.
        text = re.sub(r"""["']\s*\+\s*["']""", "", text)
    if path.as_posix().endswith("/audit/app/AuditCategory.java"):
        text = re.sub(r"(?m)^[ \t]*GRAPHQL_OPERATION,[ \t]*$", "", text)
    if path.suffix in {".gradle", ".kts"} and re.search(
            r"""['"]:?(?:scheduler|config|datasource)-module['"]""", text):
        return [f"retired standalone project: {path}"]
    if path.suffix in {".yml", ".yaml", ".properties"} and cloud_catalog_property(text):
        return [f"retired cloud catalog property: {path}"]
    if path.parent.name == "media-module" and path.name in {"build.gradle", "build.gradle.kts"}:
        if re.search(r"""["']:?(?:identity-access|storage)-module["']|\bprojects\.(?:identityAccess|storage)Module\b""", text):
            return [f"retired media dependency: {path}"]
    if path.suffix in {".tsx", ".ts", ".js", ".jsx"} and (
            re.search(r"\b(?:createProductsClient|useUploadRawMediaMutation|UploadRawMediaResponse)\b", text)
            or re.search(r"\bproductId\s*:\s*[^\n,]*(?:Date\.now|randomUUID|Math\.random)\s*\(", text)):
        return [f"retired media Product client or fabricated identity: {path}"]
    match = RETIRED_SURFACE.search(text)
    return [f"retired platform surface: {path}:{match.group()}"] if match else []


def find_failures(root: Path) -> list[str]:
    factories = []
    failures = []
    units = {}
    for path in root.glob("**/src/main/java/**/*.java"):
        if not is_java_production_source(path):
            continue
        text = path.read_text()
        units[path] = executable(text)
        failures.extend(source_failures(path, text))
        failures.extend(retired_surface(path, text))
        factories.extend(default_context_factories(path.relative_to(root), text))
    failures.extend(indirect_product_reads(units))
    failures.extend(context_failures(factories))
    failures.extend(assembly_selection_failures(root))
    for path in [*root.glob("settings.gradle*"), *root.glob("gradle/*.toml"),
                 *root.glob("frontend/package*.json"), *root.glob("frontend/vite.config.*"),
                 *root.glob("frontend/.env.example")]:
        failures.extend(retired_surface(path, path.read_text()))
    for folder in ("frontend/src", "frontend/public"):
        for path in (root / folder).rglob("*"):
            if path.is_file() and path.suffix in {".ts", ".tsx", ".js", ".jsx", ".mjs", ".json",
                                                  ".html", ".graphql", ".graphqls", ".gql"}:
                failures.extend(retired_surface(path, path.read_text()))
    failures.extend(unfenced_consumer_failures(root))
    failures.extend(timeline_source_validation_failures(root))
    # Dependency and external component wiring are part of the production
    # reachability surface even when no Java source names the deleted type.
    for path in root.glob("**/build.gradle*"):
        text = path.read_text()
        failures.extend(retired_surface(path, text))
        for deleted_type in LEGACY_AUTHORITY_CONTRACTS:
            if re.search(rf"\b{re.escape(deleted_type)}\b", text):
                failures.append(f"Gradle wiring names deleted legacy authority: {path}:{deleted_type}")
    for path in root.glob("**/src/main/resources/**/*"):
        if not path.is_file() or (path.suffix not in {".xml", ".yml", ".yaml", ".properties", ".imports", ".factories", ".graphql", ".graphqls", ".gql"}
                                  and "META-INF/services" not in path.as_posix()):
            continue
        text = path.read_text()
        failures.extend(retired_surface(path, text))
        for deleted_type in LEGACY_AUTHORITY_CONTRACTS:
            if re.search(rf"\b{re.escape(deleted_type)}\b", text):
                failures.append(f"resource component wiring names deleted legacy authority: {path}:{deleted_type}")
    for path in [
        root / "modules/editing/composition-module/src/main/java/com/example/platform/composition/app/CompositionMaterializationAdapter.java",
        root / "modules/editing/composition-module/src/main/java/com/example/platform/composition/app/CompositionMaterializationPort.java",
        root / "modules/editing/composition-module/src/main/java/com/example/platform/composition/app/CompositionResultRepository.java",
        root / "modules/editing/composition-module/src/main/java/com/example/platform/composition/app/OwnerPortCompositionMaterialization.java",
    ]:
        text = path.read_text()
        if "MediaAsset" in text or "mediaAsset" in text:
            failures.append(f"composition result boundary retains MediaAsset: {path}")
    for retired in [
        root / "modules/rendering/render-module/src/main/java/com/example/platform/render/api/MediaProbeController.java",
        root / "modules/rendering/render-module/src/main/java/com/example/platform/render/app/mediaprobe/MediaAssetProbeService.java",
        root / "applications/platform-app/src/main/java/com/example/platform/web/media/AssetIntegrityScanController.java",
        root / "modules/editing/timeline-module/src/main/java/com/example/platform/timeline/app/TimelineSourceReferenceValidator.java",
    ]:
        if retired.exists(): failures.append(f"retired production MediaAsset authority remains: {retired}")
    if (root / "applications/platform-app/src/main/java/com/example/platform/web/media/MediaAssetLifecycleController.java").exists():
        failures.append("MediaAsset lifecycle controller remains present")
    runtime = json.loads((root / "docs/api/openapi-preview-current.json").read_text())
    failures.extend(schema_failures(runtime))
    for route in ("/api/media/assets/{assetId}/delete-check", "/api/media/assets/{assetId}/tombstone", "/api/media/assets/gc/run"):
        if route in runtime.get("paths", {}): failures.append(f"retired runtime route remains: {route}")
    for name in ("openapi.base.yaml", "openapi.candidate.yaml", "openapi.breaking.yaml"):
        text = (root / "contracts/http/media-api" / name).read_text()
        if "/artifacts/{artifactId}/lineage:" not in text: failures.append(f"missing Artifact lineage route: {name}")
    # Consolidated canonical schema (V1..Vn): the retired relations must not exist at all, and the
    # Artifact identity fail-closed invariants must be expressed directly instead of by V20 archaeology.
    migration_dir = root / "applications/platform-app/src/main/resources/db/migration"
    consolidated = "\n".join(
        path.read_text() for path in sorted(migration_dir.glob("V*__*.sql")))
    for retired_relation in ("media_asset_retired", "artifact_legacy_media_link", "media_asset_artifact"):
        if retired_relation in consolidated:
            failures.append(f"retired relation remains in canonical schema: {retired_relation}")
    for marker in ("V19_ARTIFACT_IDENTITY_IMMUTABLE", "reject_artifact_identity_mutation"):
        if marker not in consolidated:
            failures.append(f"canonical schema missing Artifact identity fail-closed marker: {marker}")
    return sorted(set(failures))


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    args = parser.parse_args()
    failures = find_failures(args.root)
    if failures:
        raise SystemExit("\n".join("FAIL: " + failure for failure in failures))
    print("Artifact-only composition, retirement and OpenAPI guards: PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
