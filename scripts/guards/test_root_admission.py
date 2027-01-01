"""Exercise the real guard against isolated Git objects and the index."""
import os
from pathlib import Path
import runpy
import subprocess
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().with_name("root_admission.py")
POLICY = runpy.run_path(str(SCRIPT))
HOOK = SCRIPT.with_name("check-local-guardrails.sh")


class Admission(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.env = {k: v for k, v in os.environ.items() if not k.startswith(("GIT_", "GITHUB_"))}
        self.env.update(GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL=os.devnull)
        self.git("init", "-q")
        for name, mode in POLICY["REQUIRED"].items():
            self.put(name, b"", int(mode, 8))
        settings = [f'include(":{p}")\n' for p in POLICY["PROJECT_PATHS"]]
        settings.extend(f'project(":{p}").projectDir = file("{v}")\n' for p, v in POLICY["MAPPINGS"].items())
        self.put("settings.gradle.kts", "".join(settings).encode())
        for p in POLICY["PROJECT_PATHS"].values():
            self.put(p + "/build.gradle.kts")
        for directory in POLICY["DIRECTORIES"] - POLICY["GROUPS"] - {".vscode"}:
            self.put(directory + "/file")
        self.put("testing/test-assets/fixture")
        self.put(POLICY["BASELINE"], (SCRIPT.parents[2] / POLICY["BASELINE"]).read_bytes())
        self.put(".vscode/extensions.json")
        self.put(".gitignore", b"*.class\n.env\n")
        self.put(".env.example", b"POSTGRES_PASSWORD=change-me-in-local-env\n")
        self.put("scripts/guards/root_admission.py", SCRIPT.read_bytes())
        self.git("add", ".")
        self.freeze()

    def put(self, path, data=b"x", mode=0o644):
        file = self.root / path
        file.parent.mkdir(exist_ok=True, parents=True)
        file.write_bytes(data)
        file.chmod(mode)

    def git(self, *args, data=None):
        return subprocess.check_output(["git", *args], cwd=self.root, env=self.env, input=data).strip()

    def freeze(self):
        self.git("-c", "user.email=test@example.invalid", "-c", "user.name=Fixture",
                 "commit", "-qm", "fixture")
        return self.git("rev-parse", "HEAD").decode()

    def check(self, ok, *args):
        run = subprocess.run([str(HOOK), *args], cwd=self.root, env=self.env, capture_output=True)
        self.assertEqual(run.returncode == 0, ok, run.stderr)
        self.assertNotIn(b"private-value", run.stderr + run.stdout)

    def test_valid_local_private_and_nested(self):
        self.put(".env", b"private-value")
        self.put("untracked")
        self.put("docs/a\nwith spaces")
        self.git("add", "docs")
        self.check(True)
        self.check(True, "--commit", self.git("rev-parse", "HEAD").decode())
        self.assertEqual((self.root / ".env").read_bytes(), b"private-value")
        self.assertTrue((self.root / "untracked").exists())

    def test_force_and_unusual_names(self):
        for path in ["test.class", ".env", ".env.local", "x y", "a\tb\nc", "readme.md",
                     "unknown-module/src", ".hidden/x", ".vscode/settings.json", "docs/.env.foo"]:
            with self.subTest(path=path):
                self.put(path)
                self.git("add", "-f", "--", path)
                self.check(False)
                self.git("rm", "--cached", "-q", "--", path)

    def test_index_and_commit_bytes(self):
        for data in [b"API_TOKEN=private-value", b"export SECRET='private-value'",
                     b"# PASSWORD=private-value", b"-----BEGIN PRIVATE KEY-----", b"x\0"]:
            self.put(".env.example", data)
            self.git("add", ".env.example")
            self.put(".env.example", b"")
            self.check(False)
            bad = self.freeze()
            self.check(False, "--commit", bad)
        self.assertFalse(self.git("diff", "--cached", "--name-only"))
        self.check(False, "--commit", bad)
        self.git("add", ".env.example")
        self.check(True)
        self.check(False, "--commit", bad)

    def test_rename_and_missing(self):
        self.git("mv", "README.md", "old readme")
        self.check(False)
        self.git("mv", "old readme", "docs/moved")
        self.check(False)

    def test_type_switch(self):
        self.git("rm", "-q", "README.md")
        self.put("README.md/x")
        self.git("add", "README.md")
        self.check(False)

    def test_directory_replaced(self):
        self.git("rm", "-q", "docs/file")
        self.check(False)
        self.put("docs")
        self.git("add", "docs")
        self.check(False)

    def test_real_directory_rename_frozen(self):
        self.git("mv", "docs", "Docs")
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_link_and_modes(self):
        for flag, path in [("-x", "gradlew"), ("+x", "README.md")]:
            self.git("update-index", "--chmod=" + flag, path)
            self.check(False)
            self.git("restore", "--staged", path)
        self.git("rm", "-q", "README.md")
        (self.root / "README.md").symlink_to("AGENTS.md")
        self.git("add", "README.md")
        self.check(False)

    def test_unmerged(self):
        oid = self.git("rev-parse", "HEAD:README.md")
        self.git("update-index", "--force-remove", "README.md")
        self.git("update-index", "--index-info", data=b"100644 " + oid + b" 2\tREADME.md\n")
        self.check(False)

    def test_git_failure_and_bad_pin(self):
        self.check(False, "--commit", "HEAD")
        self.check(False, "--commit", "a" * 40)
        self.env["GIT_INDEX_FILE"] = str(self.root / "README.md")
        self.check(False)

    def test_empty_tree_in_pinned_commit(self):
        empty = self.git("mktree", data=b"")
        entries = self.git("ls-tree", "HEAD") + b"\n040000 tree " + empty + b"\t.unknown\n"
        tree = self.git("mktree", data=entries).decode()
        commit = self.git("-c", "user.email=test@example.invalid", "-c", "user.name=Fixture",
                          "commit-tree", tree, "-p", "HEAD", "-m", "empty subtree").decode()
        self.git("checkout", "-q", "--detach", commit)
        self.check(False, "--commit", commit)

    def test_nested_credential(self):
        self.put("scripts/example", b"-----BEGIN PRIVATE KEY-----")
        self.git("add", "scripts/example")
        self.put("scripts/example", b"working copy is safe")
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_baseline_removal(self):
        self.git("rm", "-q", POLICY["BASELINE"])
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_unreviewed_build(self):
        self.put("foundation/platform-algorithms/other/build.gradle.kts")
        self.git("add", "foundation")
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_relocated_project(self):
        with (self.root / "settings.gradle.kts").open("ab") as settings:
            settings.write(b'project(":platform-app").projectDir = file("other")\n')
        self.git("add", "settings.gradle.kts")
        self.check(False)

    def test_unknown_child_without_build(self):
        self.put("modules/access/extra/src/X.java")
        self.git("add", "modules")
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_duplicate_migration(self):
        self.put(POLICY["BASELINE"].removeprefix("applications/"))
        self.git("add", "platform-app")
        self.check(False)

    def test_modified_baseline(self):
        self.put(POLICY["BASELINE"], b"select 1;")
        self.git("add", POLICY["BASELINE"])
        self.check(False)
        self.check(False, "--commit", self.freeze())

    def test_policy(self):
        check = POLICY["validate_policy"]
        check()
        for bad in ["readme.md", ".env", "gradlew", "x.class", "a/b"]:
            with self.subTest(name=bad):
                POLICY["DIRECTORIES"].add(bad)
                try:
                    with self.assertRaises(ValueError):
                        check()
                finally:
                    POLICY["DIRECTORIES"].remove(bad)


if __name__ == "__main__":
    unittest.main()
