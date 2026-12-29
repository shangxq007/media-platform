#!/usr/bin/env python3
"""Check the single Codex instruction entry and its policy inventory offline."""
from pathlib import Path
import csv
import os
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
INVENTORY = "docs/architecture/governance/instruction-authority-inventory.tsv"
errors: list[str] = []


def flat(text: str) -> str:
    return re.sub(r"\s+", " ", text)


def paths():
    if (ROOT / ".git").exists():
        # Git tracks paths inside ignored directories too. Avoid crawling dependencies.
        raw = subprocess.check_output(
            ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"], cwd=ROOT)
        yield from (os.fsdecode(p) for p in raw.split(b"\0") if p)
    else:
        # Support clean source exports and the isolated self-test.
        for base, dirs, files in os.walk(ROOT):
            dirs[:] = [d for d in dirs if d not in {".git", "build", "node_modules", ".gradle", "dist"}]
            for name in files:
                yield (Path(base) / name).relative_to(ROOT).as_posix()


def extra_entry(path: str) -> bool:
    p = Path(path.casefold())
    return path != "AGENTS.md" and (
        p.name in {"agents.md", "agents.override.md", "claude.md", "claude.local.md",
                   ".hermes.md", "hermes.md", "codex.md", "gemini.md", ".cursorrules",
                   "copilot-instructions.md"}
        or p.match(".kilo/agents/*.md")
        or p.as_posix().startswith((".claude/rules/", ".cursor/rules/", ".github/instructions/"))
        and p.suffix in {".md", ".mdc"}
    )


root_agents = ROOT / "AGENTS.md"
valid_root = root_agents.is_file() and not root_agents.is_symlink()
if not valid_root:
    errors.append("missing or invalid root AGENTS.md")
for path in paths():
    if extra_entry(path):
        errors.append(f"unexpected repository instruction entry: {path}")

index = ROOT / INVENTORY
if index.is_symlink() or not index.is_file():
    errors.append("missing instruction inventory")
else:
    with index.open(encoding="utf-8", newline="") as f:
        rows = list(csv.reader(f, delimiter="\t"))
    if (len(rows) != 2 or any(len(r) != 8 for r in rows)
            or rows[0][0] != "path" or rows[1][0] != "AGENTS.md"):
        errors.append("invalid instruction inventory")
print("AGENTS.md\tscope=.\taudience=Codex")

root_text = flat(root_agents.read_text(encoding="utf-8")) if valid_root else ""
for link in ("docs/dev/verify.md#storage-admission", "scripts/dev/storage_guard.py",
             "docs/governance/review-evidence-packaging.md#storage-lifecycle"):
    target, _, anchor = link.partition("#")
    path = ROOT / target
    if (root_text.count("](" + link + ")") != 1 or not path.is_file() or path.is_symlink()
            or (anchor and "## " + anchor.replace("-", " ") not in path.read_text().lower().splitlines())):
        errors.append(f"root AGENTS.md: missing or ambiguous storage instruction link {link}")


# 1. Root authority declarations the rest of the instruction system relies on.
for label, needle in {
    "canonical-authority declaration": "canonical repository instruction authority",
    "explicit user precedence": "Explicit user instructions override repository instructions",
    "unresolved-conflict stop rule": "stop implementation, record a governance finding",
    "higher-scope precedence": "higher-scope",
    "single entry": "sole canonical repository instruction authority for Codex",
}.items():
    if needle not in root_text:
        errors.append(f"root AGENTS.md: missing {label}")

# 2. High-risk normative concepts must live in the root authority.
for label, patterns in {
    "public API exposure": [r"provider IDs, manifests, ExecutionBackend",
                            r"provider/backend/environment/storage-provider identity in public APIs"],
    "provider authority": [r"Capability Registry is the authority", r"provider resolution"],
    "delivery": [r"Do not fetch, pull, push, publish, deploy"],
    "testing": [r"Do not weaken, disable, bypass"],
}.items():
    count = sum(len(re.findall(pattern, root_text, flags=re.I)) for pattern in patterns)
    if count < 1:
        errors.append(f"root AGENTS.md: missing normative {label} rule")

if re.search(r"may expose provider (?:ids|identit)", root_text, re.I):
    errors.append("provider/backend identity is authorized by an ambiguous public rule")
if re.search(r"provider.*identit(?:y|ies).*public API", root_text, re.I) and not re.search(r"remain internal unless", root_text, re.I):
    errors.append("provider/public API rule lacks internal-only exception")

# Apply the existing stale and unsafe rule checks to the remaining entry.
FORBIDDEN_TOKENS = {
    "Frozen Boundaries": "independent frozen-boundary declaration",
    "Module Boundaries": "independent module-boundary declaration",
    "Do not push to remote": "push rule that ignores owner authorization",
    "Testcontainers PostgreSQL for all tests": "stale database-test claim (controlled PG18 launcher is required)",
    "Flyway V1-V4": "stale migration inventory",
    "H2 is permitted": "prohibited database engine",
}
for token, meaning in FORBIDDEN_TOKENS.items():
    if token in root_text:
        errors.append(f"AGENTS.md: {meaning} ({token!r})")

contradictions = [
    (r"(?:may|can) expose provider (?:ids|identit)", r"must not expose provider (?:ids|identit)", "public provider identity exposure"),
    (r"provider(?:s)? (?:define|own|are the authority for) platform", r"provider-owned platform contracts", "provider authority"),
    (r"(?:may|can) disable tests|tests may be disabled", r"do not (?:weaken, )?disable", "testing bypass"),
    (r"(?:may|can) push|push is allowed", r"do not .*push", "delivery push"),
    (r"(?:may|can) deploy|deploy is allowed", r"do not .*deploy", "delivery deploy"),
]
for allow_pattern, deny_pattern, label in contradictions:
    if re.search(allow_pattern, root_text, re.I) and re.search(deny_pattern, root_text, re.I):
        errors.append(f"contradictory instruction rules: {label}")

if errors:
    print("FAIL")
    for error in errors:
        print(f"- {error}")
    sys.exit(1)
print("PASS: AGENTS.md is the sole repository instruction entry")
