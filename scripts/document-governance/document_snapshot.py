"""Read document text and its comparison inputs from the same Git tree."""
import json
import subprocess


def _git(repo_root, *args):
    result = subprocess.run(["git", "-C", repo_root, *args], capture_output=True)
    if result.returncode != 0:
        raise RuntimeError("git " + " ".join(args) + " failed: " +
                           result.stderr.decode("utf-8", "ignore").strip()[:200])
    return result.stdout


def resolve_commit(repo_root, ref):
    return _git(repo_root, "rev-parse", "--verify", "--quiet", "--end-of-options", ref + "^{commit}").decode().strip()


def tree_paths(repo_root, commit):
    output = _git(repo_root, "ls-tree", "-r", "--name-only", "-z", commit).decode("utf-8")
    return {path for path in output.split("\0") if path}


def read_blob(repo_root, commit, path):
    return _git(repo_root, "show", commit + ":" + path).decode("utf-8")


def baseline(repo_root, commit, filename):
    path = "docs/architecture/governance/automated-guards/" + filename
    document = json.loads(read_blob(repo_root, commit, path))
    if not isinstance(document, dict):
        raise ValueError("Expected a baseline object")
    return document
