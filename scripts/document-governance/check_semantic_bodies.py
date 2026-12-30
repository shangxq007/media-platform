#!/usr/bin/env python3
"""Semantic Body Guard (DG-006).

Protected canonical documents are compared against a pinned semantic body hash.
The body is read from the exact Git commit named by ``--head`` (never from the
possibly dirty working tree), so a run is bound to the commit it claims to check.

A pinned hash may only change with explicit governance evidence recorded in
protected-document-baseline.json (``governance_change_id``, ``semantic_reason``
and ``governance_decision``), mirroring the existing schema-intent precedent.
"""

import hashlib
from document_snapshot import baseline, read_blob, resolve_commit


def strip_front_matter(content):
    """Remove YAML front matter from markdown content."""
    if content.startswith("---"):
        end = content.find("---", 3)
        if end != -1:
            return content[end + 3:].lstrip("\n")
    return content


def check_semantic_body_guard(head, base, repo_root):
    """DG-006: protected semantic bodies match their pinned governance hash."""
    try:
        commit = resolve_commit(repo_root, head)
    except RuntimeError as error:
        return {"passed": False, "violations": [{
            "code": "INVALID_HEAD_REF", "severity": "ERROR", "ref": head, "message": str(error)}],
            "metrics": {"checked": 0}}

    try:
        document = baseline(repo_root, commit, "protected-document-baseline.json")
        entries = document["protected_documents"]
        if not isinstance(entries, list) or not entries or document.get("total", len(entries)) != len(entries):
            raise ValueError("Invalid protected document inventory")
        if any(not isinstance(item["path"], str) or not item["path"] for item in entries):
            raise ValueError("Invalid protected path")
        if len({item["path"] for item in entries}) != len(entries):
            raise ValueError("Duplicate protected document")
    except (RuntimeError, ValueError, KeyError, TypeError):
        return {"passed": False, "violations": [{
            "code": "INVALID_PROTECTED_BASELINE", "severity": "ERROR", "commit": commit}],
            "metrics": {"checked": 0}}
    violations = []
    checked = 0

    for entry in entries:
        path = entry["path"]
        try:
            body = strip_front_matter(read_blob(repo_root, commit, path))
        except (RuntimeError, UnicodeError):
            # A missing protected document is a real violation, not a skip.
            violations.append({
                "code": "PROTECTED_DOCUMENT_MISSING", "severity": "ERROR",
                "path": path, "document_id": entry.get("document_id", ""), "commit": commit})
            continue
        current_hash = hashlib.sha256(body.encode()).hexdigest()
        checked += 1

        if current_hash != entry.get("semantic_body_sha256", ""):
            violations.append({
                "code": "PROTECTED_BASELINE_CHANGE",
                "severity": "ERROR",
                "path": path,
                "document_id": entry.get("document_id", ""),
                "message": "PROTECTED_BASELINE_CHANGE_REQUIRES_EXPLICIT_GOVERNANCE_APPROVAL",
                "expected": entry.get("semantic_body_sha256", ""),
                "actual": current_hash,
                "commit": commit,
            })

    return {
        "passed": len(violations) == 0,
        "violations": violations,
        "metrics": {"checked": checked, "violations": len(violations), "commit": commit},
    }
