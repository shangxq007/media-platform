#!/usr/bin/env python3
"""ARCHITECTURE_MAP_DRIFT_GUARD_V1 checks repository declarations without executing a build."""
from collections import Counter
import os
from pathlib import Path
import re
import sys

import yaml

REPO = Path(os.environ.get("MEDIA_PLATFORM_REPO", Path(__file__).resolve().parents[4]))
architecture = REPO / "docs/architecture"
failures = []


def kotlin(path):
    source = (REPO / path).read_text(encoding="utf-8")
    return re.sub(r"//[^\n]*|/\*.*?\*/", "", source, flags=re.S)


settings = kotlin("settings.gradle.kts")
held = "spring-ai-adapter"
settings, exclusions = re.subn(
    r'if\s*\(\s*includeHoldModules\s*\)\s*\{\s*include\s*\(\s*"spring-ai-adapter"\s*\)\s*}',
    "", settings)
if exclusions != 1 or held in settings:
    failures.append("Spring AI must appear once inside the opt-in block")

# Only literal, unconditional includes are supported by this mechanical comparison.
active = []
calls = re.findall(r"(?m)^include\s*\(([^()]*)\)", settings)
if not calls or len(calls) != len(re.findall(r"\binclude\b", settings)):
    failures.append("unrecognized Gradle include")
for call in calls:
    if not re.fullmatch(r'\s*(?:"[\w:-]+"\s*,\s*)*"[\w:-]+"\s*,?\s*', call):
        failures.append("non-literal Gradle project list")
    active.extend(name.lstrip(":").replace(":", "/") for name in re.findall(r'"([\w:-]+)"', call))
if len(active) != len(set(active)):
    failures.append("duplicate Gradle project")

navigation = (architecture / "current/current-module-status.md").read_text(encoding="utf-8")
homes = []
sections = re.split(r"^## (\d\d) ", navigation, flags=re.M)
if sections[1::2] != [f"{number:02d}" for number in range(1, 13)]:
    failures.append("missing or reordered business groups")
for number, section in zip(sections[1::2], sections[2::2]):
    lines = re.findall(r"^主归属工程[^\S\n]+(.+)$", section, re.M)
    if len(lines) != 1:
        failures.append(f"group {number} needs one primary project list")
        continue
    links = re.findall(r"\[`([\w/-]+)`\]\(\.\./\.\./\.\./([\w/-]+)/build\.gradle\.kts\)", lines[0])
    if not links or any(name != path for name, path in links):
        failures.append(f"group {number} has a missing or mismatched project link")
    homes.extend(path for _, path in links)
if Counter(homes) != Counter(active):
    failures.append(f"project homes missing {Counter(active) - Counter(homes)}, extra {Counter(homes) - Counter(active)}")
if not re.search(r"^\*\*DEFERRED\*\*.*spring-ai-adapter/build\.gradle\.kts\).*HOLD", navigation, re.M):
    failures.append("missing HOLD navigation")
for project in [*active, held]:
    if not (REPO / project / "build.gradle.kts").is_file():
        failures.append(f"missing build for {project}")

source = (architecture / "maps/likec4/media-platform.likec4").read_text(encoding="utf-8")
likec4 = re.sub(r"//[^\n]*|/\*.*?\*/", "", source, flags=re.S)
likec4_containers = re.findall(r"^\s*(\w+)\s*=\s*container\s+'([^']+)'", likec4, re.M)
deployments = {"platformApp": "platform-app", "sandboxWorker": "sandbox-worker",
               "remoteRenderWorker": "remote-render-worker"}
view = re.search(r"view\s+deploymentBoundaries\s+of\s+mediaPlatform\s*\{[^}]*?\binclude\s+([^}]+)}", likec4)
members = [item.strip() for item in view[1].split(",")] if view else []
for key, project in deployments.items():
    if project not in active or likec4_containers.count((key, project)) != 1 or members.count(key) != 1:
        failures.append(f"missing or duplicate deployment unit: {project}")

retired = {"config-module", "datasource-module", "scheduler-module", "cloud-resource-module",
           "federation-query-module", "composite-resource-module", "marketplace-module",
           "quota-billing-module", "product-layer-module", "artifact-catalog-module",
           "sandbox-runtime-module", "ingest-module"}
for project in sorted(retired):
    if project in active or project in likec4:
        failures.append(f"stale module: {project}")
if any(key == "ingestModule" for key, _ in likec4_containers):
    failures.append("stale ingest container")

# ── 5. Runtime authority assertions (text guards) ──
authority_checks = [
    ("Capability Registry metadata-only", "METADATA / MATCHING / HEALTH AUTHORITY ONLY"),
    ("PluginRuntime executes", "CANONICAL EFFECT EXECUTION AUTHORITY"),
    ("Temporal orchestrates", "DURABLE ORCHESTRATION AUTHORITY"),
    ("sandbox-worker isolation", "SECURITY / PROCESS ISOLATION BOUNDARY"),
    ("Registry describes; runtime executes", "CAPABILITY_REGISTRY_DESCRIBES"),
    ("Workflow current", "CURRENT (UWEV1-FV1 foundation)"),
]
for name, needle in authority_checks:
    if needle not in likec4:
        failures.append(f"AUTHORITY ASSERTION missing: {name}")

# Match actual relationships. Comments and quoted descriptions cannot satisfy them.
relations = re.sub(r"'[^']*'", "", likec4)
edges = set(re.findall(r"(\w+)\s*->\s*(?:\w+\.)*(\w+)", relations))
for origin, target in sorted(edges):
    if origin.lower().startswith("workflow") and target.lower() in {"providerextensionspi", "sandboxexecutionservice"}:
        failures.append(f"forbidden workflow edge: {origin} -> {target}")
for edge in [("workflowExecution", "temporal"), ("temporal", "pluginRuntime"),
             ("artifactProvenance", "storageModule"), ("delivery", "artifactProvenance")]:
    if edge not in edges:
        failures.append(f"missing relationship: {edge}")
artifact = kotlin("artifact-module/build.gradle.kts")
dependencies = re.findall(r'project\s*\(\s*":([^"]+)"\s*\)', artifact)
if "storage-module" not in dependencies or "render-module" in dependencies:
    failures.append("artifact-module needs storage contracts directly")

# A superseded row may explain a former decision, but must stay out of active selection.
state = architecture / "governance/project-state"
registry = yaml.safe_load((state / "architecture-registry.yaml").read_text())
if not registry or len({r["id"] for r in registry}) != len(registry):
    failures.append("empty or duplicate architecture decisions")
for row in registry:
    if re.search(r"(?:^|_)(?:RECIPE|RECIPES|DSL|GRAPHQL)(?:_|$)", row["id"]):
        if row["status"] != "REJECTED" or "docs/governance/OWNER_DECISIONS.md" not in row["references"]:
            failures.append(f"retired decision reactivated: {row['id']}")
projects = yaml.safe_load((state / "validation-inventory.yaml").read_text())["validation_projects"]
for key in ("FLOW_PRODUCT_VALIDATION", "MULTI_SURFACE_SEMANTIC_EQUIVALENCE_V1"):
    selected = [r for r in projects if r["id"] == key]
    if len(selected) != 1 or not selected[0].get("success_criteria"):
        failures.append(f"missing or ambiguous validation: {key}")
        continue
    text = str(selected[0])
    if re.search(r"\b(?:recipes?|graphql|dsl)\b", text, re.I):
        failures.append(f"retired validation prerequisite: {key}")
    if key.startswith("MULTI_SURFACE") and any(surface not in text for surface in
            ("Web", "HTTP", "MCP", "Agent", "Workflow")):
        failures.append(f"incomplete surface coverage: {key}")

print(f"active modules: {len(active)}")
print(f"maintained projects: {len(active) + exclusions}")
print(f"likec4 containers: {len(likec4_containers)}")
print(f"deployment units: {len(deployments)}")
print(f"failures: {len(failures)}")
for f in failures:
    print(f"  FAIL: {f}")
print("ARCHITECTURE_MAP_DRIFT_GUARD_V1: " + ("PASS" if not failures else "FAIL"))
sys.exit(1 if failures else 0)
