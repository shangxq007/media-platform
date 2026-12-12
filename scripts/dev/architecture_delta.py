"""Offline advisory comparison. Reads two Git trees, never executes inspected content."""
import argparse
import csv
import datetime
import hashlib
import json
from pathlib import Path
import re
import subprocess


def git(*args):
    return subprocess.check_output(["git", "--no-replace-objects", *args])


def tree(ref):
    sha = git("rev-parse", "--verify", "--end-of-options", ref + "^{commit}").decode().strip()
    files = {}
    for row in git("ls-tree", "-rz", sha).split(b"\0"):
        if row:
            meta, path = row.split(b"\t", 1)
            files[path.decode()] = meta.split()[-1].decode()
    return sha, files


def related(path):
    return ("/src/main/" in path or path.startswith(("frontend/src/", "scripts/", "contracts/"))
            or path.endswith((".gradle.kts", "/package.json", "/plugin.properties"))
            or "META-INF/services/" in path or path.startswith("docs/architecture/current/"))


def inspect(path, source):
    """Return stable signals. A textual match does not establish reachability or authority."""
    if path.endswith((".sql", ".proto")) or path.startswith("contracts/"):
        yield "persistence-or-contract", hashlib.sha256(source.encode()).hexdigest()
    if "META-INF/services/" in path or path.endswith("/plugin.properties"):
        for line in source.splitlines():
            if line.strip() and not line.lstrip().startswith("#"):
                yield "service-or-plugin", line.strip()
    rules = {
        "build-edge": r'(?:api|implementation|compileOnly|runtimeOnly)\s*\(\s*project\s*\(\s*"[^"]+"',
        "activation": r"@(?:Profile|Conditional\w*)\b[^\n]*|(?:[.\w-]+enabled|spring.profiles.active)\s*[:=][^\n]*",
        "public-type": r"public\s+(?:(?:final|sealed|abstract)\s+)*(?:record|class|interface|enum)\s+\w+[^;{]*",
        "transport": r"@(?:Get|Post|Patch|Put|Delete|Request)Mapping\b[^\n]*",
        "mutation-owner": r"\b(?:saveRevision|updateHead|moveHead|persistRevision|applyPatch)\s*\(|(?:insert into|update)\s+timeline\.\w+",
        "workflow-shape": r"(?:nodes(?:\(\))?\.(?:length|size\(\))\s*[!=]=+\s*\d+|nodeId\s*===?\s*['\"][\w-]+|font\s*==\s*null)",
        "capability-claim": r"\b(?:Noop\w+|Stub\w+|Fake\w+|orElseGet|dispatchInference|available\s*[:=]\s*true)\b",
        "selection-or-receipt": r"\b(?:generation|epoch|navigation|reviewDigest|optimisticVersion|boundDigest|receipt)\b",
        "authority": r"@(?:NamedInterface|ApplicationModule|PreAuthorize|RolesAllowed)\b[^\n]*|require(?:Write|Authorized|Read)\(",
        "entry": r"public\s+static\s+void\s+main\(|\b(?:ServiceLoader\.load|import)\(|\bmainClass\.set\(",
    }
    for rule, pattern in rules.items():
        for match in re.finditer(pattern, source):
            yield rule, " ".join(match.group().split())


def signals(files):
    result = {}
    for path, text in files.items():
        for rule, token in inspect(path, text):
            key = (rule, path, token)
            result[key] = result.get(key, 0) + 1
    return result


def compare(left, right):
    return [dict(rule=k[0], path=k[1], signal=k[2], before=left.get(k, 0), after=right.get(k, 0))
            for k in sorted(set(left) | set(right)) if left.get(k) != right.get(k)]


def debts(previous, current, today):
    def index(rows):
        result = {}
        for row in rows:
            key = row["id"].strip()
            if not key or key in result:
                raise ValueError("Empty or repeated diagnostic identity")
            result[key] = row
        return result

    a, b = index(previous), index(current)
    for key in sorted(set(a) | set(b)):
        problems = []
        if key not in b:
            problems.append("unaccounted-removal")
        else:
            item = b[key]
            if key not in a:
                problems.append("new")
            elif a[key]["fingerprint"] != item["fingerprint"]:
                problems.append("identity-changed")
            elif a[key]["status"] != item["status"]:
                problems.append("disposition-changed")
            for field in ("fingerprint", "owner", "reason", "evidence", "acceptance"):
                if item.get(field, "").strip().lower() in ("", "-", "unknown", "todo", "tbd"):
                    problems.append("missing-" + field)
            if item["status"] in ("OPEN", "CONTAINED"):
                if not item.get("exit", "").strip():
                    problems.append("missing-exit")
                try:
                    if datetime.date.fromisoformat(item["review_by"]) <= today:
                        problems.append("expired")
                except (KeyError, ValueError):
                    problems.append("unknown-expiry")
            elif item["status"] not in ("FIXED", "RETAINED", "RETIRED"):
                problems.append("unknown-status")
        if problems:
            yield dict(id=key, events=problems)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("before")
    p.add_argument("after")
    p.add_argument("--ledgers", nargs=2, type=Path, metavar=("BEFORE_TSV", "AFTER_TSV"))
    p.add_argument("--date", type=datetime.date.fromisoformat, default=datetime.date.today())
    args = p.parse_args()
    start, a = tree(args.before)
    end, b = tree(args.after)
    changed = sorted(k for k in set(a) | set(b) if a.get(k) != b.get(k))
    relevant = [k for k in changed if related(k) and "/resources/static/" not in k]
    skipped = set()

    def collect(files):
        sources = {}
        for path in relevant:
            if path not in files:
                continue
            try:
                raw = git("cat-file", "blob", files[path])
                if b"\0" in raw:
                    skipped.add(path)
                else:
                    sources[path] = raw.decode()
            except UnicodeError:
                skipped.add(path)
        return signals(sources)

    delta = compare(collect(a), collect(b))
    removed = sorted(set(a) - set(b))
    stale = {}
    for path in removed:
        if "/resources/static/" in path:
            continue
        result = subprocess.run(
            ["git", "--no-replace-objects", "grep", "-IlF", "-e", path, end, "--", "scripts", "docs", "*gradle.kts"],
            capture_output=True, text=True)
        if result.returncode not in (0, 1):
            raise RuntimeError("Unable to inspect path references")
        if result.stdout:
            stale[path] = result.stdout.splitlines()
    report = dict(before=start, after=end, date=args.date.isoformat(), changed=changed, removed=removed,
                  changedSources=relevant, unreadable=sorted(skipped), possibleStalePaths=stale,
                  advisorySignals=delta, ledgerEvents=None,
                  limitations=["Lexical hints on changed sources only", "Inspect unreferenced entry points and module authority manually",
                               "Verify activation, clients, stored values, execution and reachability independently"])
    # Discover new entry classes with no other tracked source or launch reference.
    # Framework scanning and an external launcher are common explanations.
    candidates = []
    for path in relevant:
        if not path.endswith(".java") or path in a or path not in b:
            continue
        name = Path(path).stem
        scope = [end, "--", "*.java", "*.kts", "*.yml", "*.yaml", "*.properties", "*.sh", "*/META-INF/services/*"]
        probe = subprocess.run(["git", "--no-replace-objects", "grep", "-IlFw", "-e", name, *scope],
                               capture_output=True, text=True)
        if probe.returncode not in (0, 1):
            raise RuntimeError("Unable to inspect new type consumers")
        if not any(line != end + ":" + path for line in probe.stdout.splitlines()):
            candidates.append(path)
    report["noObservedCaller"] = candidates
    if args.ledgers:
        rows = []
        for path in args.ledgers:
            with path.open(encoding="utf8", newline="") as f:
                rows.append(list(csv.DictReader(f, delimiter="\t")))
        report["ledgerEvents"] = list(debts(*rows, args.date))
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
