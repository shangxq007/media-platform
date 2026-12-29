#!/usr/bin/env python3
"""Exercise the Codex-only repository policy in isolated trees."""
from __future__ import annotations
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GUARD_REL = "scripts/governance/check-instruction-governance.py"
INVENTORY = "docs/architecture/governance/instruction-authority-inventory.tsv"
INSTRUCTION_FILES = ["AGENTS.md", "scripts/dev/storage_guard.py", "docs/dev/verify.md",
                     "docs/governance/review-evidence-packaging.md", INVENTORY]


def build(tree: Path) -> None:
    for relative in INSTRUCTION_FILES:
        source = ROOT / relative
        if not source.is_file():
            raise SystemExit(f"missing instruction file: {relative}")
        target = tree / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
    guard_target = tree / GUARD_REL
    guard_target.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(ROOT / GUARD_REL, guard_target)


def run(tree: Path) -> tuple[int, str]:
    completed = subprocess.run(
        [sys.executable, str(tree / GUARD_REL)], cwd=tree, capture_output=True, text=True)
    return completed.returncode, completed.stdout + completed.stderr


def mutate(tree: Path, relative: str, old: str, new: str) -> None:
    path = tree / relative
    text = path.read_text(encoding="utf-8")
    if old not in text:
        raise SystemExit(f"mutation anchor missing in {relative}: {old!r}")
    path.write_text(text.replace(old, new, 1), encoding="utf-8")


def expect(name: str, mutation, needle: str, results: list[tuple[str, bool, str]]) -> None:
    with tempfile.TemporaryDirectory() as directory:
        tree = Path(directory)
        build(tree)
        mutation(tree)
        code, output = run(tree)
        ok = code != 0 and needle in output
        results.append((name, ok, output.strip().splitlines()[-1] if output.strip() else ""))


def expect_pass(name: str, results: list[tuple[str, bool, str]]) -> None:
    with tempfile.TemporaryDirectory() as directory:
        tree = Path(directory)
        build(tree)
        code, output = run(tree)
        ok = code == 0 and "PASS:" in output
        results.append((name, ok, output.strip().splitlines()[-1] if output.strip() else ""))


def main() -> int:
    results: list[tuple[str, bool, str]] = []
    expect_pass("current instruction set passes", results)
    expect("missing explicit user precedence fails", lambda tree: mutate(
        tree, "AGENTS.md", "Explicit user instructions override repository instructions", "User guidance"),
        "missing explicit user precedence", results)
    expect("missing storage entry", lambda tree: (tree / "scripts/dev/storage_guard.py").unlink(),
           "missing or ambiguous storage instruction link", results)
    expect("missing recovery policy", lambda tree: mutate(
        tree, "docs/governance/review-evidence-packaging.md", "## Storage lifecycle", "## Archived"),
        "missing or ambiguous storage instruction link", results)
    expect("missing root", lambda tree: (tree / "AGENTS.md").unlink(),
           "missing or invalid root AGENTS.md", results)

    def insert(tree: Path, name: str) -> None:
        p = tree / name
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text("# Alternate entry\n", encoding="utf-8")

    for path in ["CLAUDE.md", ".hermes.md", ".kilo/agents/main.md", "docs/AGENTS.md",
                 "AGENTS.override.md", "CODEX.md", ".claude/rules/extra.md"]:
        expect(path, lambda tree, name=path: insert(tree, name),
               "unexpected repository instruction entry", results)

    def append(tree: Path, line: str) -> None:
        with (tree / "AGENTS.md").open("a", encoding="utf-8") as f:
            f.write("\n" + line + "\n")

    for line, diagnostic in [
        ("H2 is permitted", "prohibited database engine"),
        ("Do not push to remote.", "push rule that ignores owner authorization"),
        ("Tests may be disabled.", "testing bypass"),
        ("An agent can deploy.", "delivery deploy"),
        ("An agent can push.", "delivery push"),
        ("Clients may expose provider IDs.", "ambiguous public rule"),
    ]:
        expect(line, lambda tree, entry=line: append(tree, entry), diagnostic, results)

    expect("inventory mismatch", lambda tree: mutate(
        tree, INVENTORY, "AGENTS.md", "other.md"), "invalid instruction inventory", results)

    failed = [name for name, ok, _ in results if not ok]
    for name, ok, last in results:
        print(f"{'PASS' if ok else 'FAIL'}\t{name}\t{last}")
    if failed:
        print(f"FAIL: {len(failed)} guard self-test case(s) failed")
        return 1
    print(f"PASS: {len(results)} instruction-governance guard self-test cases")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
