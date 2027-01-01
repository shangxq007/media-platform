"""Own just the disposable Gradle API duplicate in a fresh render build.

Never traverse a prior run for cleanup. Keep the independent cache and all
runtime classpaths, PG data, outputs, command records and diagnostics.
"""
import contextlib
import fcntl
import hashlib
import json
import os
from pathlib import Path
import signal
import stat
import zipfile


CACHE = Path("caches/9.1.0/generated-gradle-jars")
JAR = "gradle-api-9.1.0.jar"
LOCK = "generated-gradle-jars.lock"


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def identity(s):
    return [s.st_dev, s.st_ino, s.st_uid, s.st_gid, s.st_mode, s.st_nlink,
            s.st_size, s.st_mtime_ns, s.st_ctime_ns, s.st_blocks * 512]


def directory(p):
    s = p.lstat()
    require(p == p.resolve() and stat.S_ISDIR(s.st_mode) and s.st_uid == os.getuid()
            and not s.st_mode & 0o022, "untrusted cache directory")
    return identity(s)


def file_id(p):
    s = p.lstat()
    require(p == p.resolve() and stat.S_ISREG(s.st_mode) and s.st_nlink == 1
            and s.st_uid == os.getuid() and not s.st_mode & 0o022, "untrusted cache object")
    return identity(s)


def digest(fd):
    with os.fdopen(os.dup(fd), "rb") as stream:
        stream.seek(0)
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_source(path):
    before = file_id(path)
    with path.open("rb") as source:
        require(identity(os.fstat(source.fileno())) == before, "source changed")
        with zipfile.ZipFile(source) as archive:
            require("org/gradle/api/Project.class" in archive.namelist()
                    and archive.testzip() is None, "invalid Gradle API recovery archive")
        sha = digest(source.fileno())
    require(file_id(path) == before, "recovery input changed")
    return [before, sha]


def check_mounts(folder):
    # Bind roots may be subvolume-relative and the consumer may only see
    # an ancestor of the target. Compare mount tables even when fd/ is private.
    def entries(data):
        require(data.strip(), "missing mount evidence")
        for line in data.splitlines():
            pieces = line.split()
            require(len(pieces) >= 10 and "-" in pieces, "invalid mount evidence")
            def decoded(part):
                return Path(part.replace(r"\040", " ").replace(r"\011", "\t")
                            .replace(r"\012", "\n").replace(r"\134", "\\"))
            yield pieces[2], decoded(pieces[3]), decoded(pieces[4])

    dev = folder.stat().st_dev
    number = f"{os.major(dev)}:{os.minor(dev)}"
    local = Path("/proc/self/mountinfo").read_text()
    tables = {local}
    own_namespace = os.readlink("/proc/self/ns/mnt")
    for proc in Path("/proc").glob("[0-9]*"):
        try:
            if proc.stat().st_uid != os.getuid():
                continue
            if (proc / "stat").read_bytes().rsplit(b")", 1)[1].split()[0] in (b"Z", b"X"):
                continue
            table = (proc / "mountinfo").read_text()
            if not table.strip():
                # Chrooted peers can see an empty projection of our namespace.
                # Its complete table is already covered by /proc/self/mountinfo.
                require(os.readlink(proc / "ns/mnt") == own_namespace,
                        "unreadable peer mount namespace")
            else:
                tables.add(table)
        except (ProcessLookupError, FileNotFoundError):
            require(not proc.exists(), "incomplete mount information")
    volume = [(base, mount) for device, base, mount in entries(local)
              if device == number and folder.is_relative_to(mount)]
    require(len(volume) == 1, "ambiguous cache filesystem")
    base, mount = volume[0]
    target = base / folder.relative_to(mount)
    for table in tables:
        for device, source, dest in entries(table):
            require(not dest.is_relative_to(folder), "active cache mount")
            if device == number and (source, dest) != (base, mount):
                require(not source.is_relative_to(target) and not target.is_relative_to(source),
                        "active bind mount")


@contextlib.contextmanager
def exclusive(path, expected):
    # A kernel write lease also excludes readers and mappings in other namespaces.
    fd = os.open(path, os.O_RDWR | os.O_NOFOLLOW | os.O_NONBLOCK)
    try:
        require(identity(os.fstat(fd)) == expected, "replaced cache entry")
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        fcntl.fcntl(fd, fcntl.F_SETLEASE, fcntl.F_WRLCK)
        yield fd
    finally:
        os.close(fd)


class RenderCache:
    def __init__(self, guard, output):
        self.guard = guard
        self.output = output.absolute()
        guard["check"]([self.output])
        state = guard["private_state"](os.environ["MP_STORAGE_STATE"])
        record = guard["load_record"](state / "reservation.json")
        root, = [Path(item["path"]) for item in record["roots"]
                 if self.output.is_relative_to(Path(item["path"]))]
        self.log = root / ".render-cache.jsonl"
        self.key = [record["sequence"], str(self.output.relative_to(root))]
        self.jar = self.output / "03-build/gradle-home" / CACHE / JAR
        require(self.output != root and not os.path.lexists(self.output), "fresh output required")
        guard["check"]([self.log.parent, self.jar.parent])
        self.reconcile(root)
        self.log_id = file_id(self.log) if os.path.lexists(self.log) else None

    def reconcile(self, root):
        if not os.path.lexists(self.log):
            return
        file_id(self.log)
        pending = None
        with self.log.open("rb") as stream:
            for line in stream:
                require(line.endswith(b"\n"), "interrupted cache journal")
                row = json.loads(line)
                key, event = row["key"], row["event"]
                relative = Path(key[1])
                require(not relative.is_absolute() and ".." not in relative.parts, "invalid run path")
                if event == "declare":
                    require(pending is None, "overlapping cache owners")
                    pending = key
                else:
                    require(key == pending, "contradictory cleanup journal")
                    if event == "intent":
                        require(previous == "declare", "duplicate cleanup intent")
                    elif event == "removed":
                        require(previous == "intent", "unpaired cleanup outcome")
                        prior = root / relative / "03-build/gradle-home" / CACHE / JAR
                        require(prior.resolve() == prior and not os.path.lexists(prior),
                                "retired cache path reappeared")
                        pending = None
                    else:
                        require(event in ("unused", "retained", "hold") and previous == "declare",
                                "unresolved cleanup intent")
                        pending = None
                previous = event
        if pending is not None:
            # Never acquire authority over an old file by replaying a log.
            relative = Path(pending[1])
            require(not relative.is_absolute() and ".." not in relative.parts, "invalid run path")
            path = root / relative / "03-build/gradle-home" / CACHE / JAR
            require(path.resolve() == path, "changed pending path")
            present = os.path.lexists(path)
            raise RuntimeError(f"reconcile interrupted cache {previous}, present={present}, no replay")

    def record(self, event, **values):
        self.guard["check"]([self.log.parent])
        flags = os.O_APPEND | os.O_WRONLY | os.O_NOFOLLOW
        if self.log_id is None:
            flags |= os.O_CREAT | os.O_EXCL
        else:
            require(file_id(self.log) == self.log_id, "cleanup journal changed")
        fd = os.open(self.log, flags, 0o600)
        try:
            require(identity(os.fstat(fd)) == file_id(self.log), "journal replaced")
            row = json.dumps(dict(key=self.key, event=event, **values), sort_keys=True)
            data = (row + "\n").encode()
            require(os.write(fd, data) == len(data), "short cache journal write")
            os.fsync(fd)
            self.log_id = identity(os.fstat(fd))
        finally:
            os.close(fd)
        parent = os.open(self.log.parent, os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            os.fsync(parent)
        finally:
            os.close(parent)

    def finish(self, status):
        folder = self.jar.parent
        self.guard["check"]([folder])
        require(directory(folder)[:5] == self.parent[:5], "changed scratch directory")
        group = set(os.listdir(folder))
        require(group <= {JAR, LOCK}, "unexpected generated file")
        if JAR not in group:
            self.record("unused", status=status)
            return
        classpath = self.output / "03-build/platform-app-test-classpath.txt"
        if os.path.lexists(classpath):
            file_id(classpath)
            require(JAR not in classpath.read_text(), "runtime requires Gradle API")
        target = file_id(self.jar)
        if self.source is None:
            self.record("retained", status=status, reason="no independent source", identity=target)
            return
        require(verify_source(self.source) == self.proof, "changed recovery source")
        require(target[6] == self.proof[0][6] and target[:2] != self.proof[0][:2],
                "inconsistent duplicate")
        check_mounts(folder)
        parent = directory(folder)
        lock = folder / LOCK
        guard = file_id(lock) if LOCK in group else None
        with contextlib.ExitStack() as stack:
            old = signal.pthread_sigmask(signal.SIG_BLOCK, {signal.SIGIO})
            def restore_mask():
                if signal.SIGIO not in old:
                    while signal.sigtimedwait({signal.SIGIO}, 0) is not None:
                        pass
                signal.pthread_sigmask(signal.SIG_SETMASK, old)
            stack.callback(restore_mask)
            leases = []
            if guard:
                leases.append(stack.enter_context(exclusive(lock, guard)))
            fd = stack.enter_context(exclusive(self.jar, target))
            leases.append(fd)
            require(digest(fd) == self.proof[1], "cache digest mismatch")
            parent_fd = os.open(folder, os.O_DIRECTORY | os.O_NOFOLLOW)
            stack.callback(os.close, parent_fd)
            self.intent = True
            self.record("intent", status=status, parent=parent, identity=target,
                        sha256=self.proof[1], action="unlink single Gradle API duplicate")
            check_mounts(folder)
            require(identity(os.fstat(parent_fd)) == directory(folder) == parent
                    and set(os.listdir(parent_fd)) == group and file_id(self.jar) == target
                    and file_id(self.source) == self.proof[0]
                    and (not guard or file_id(lock) == guard)
                    and all(fcntl.fcntl(x, fcntl.F_GETLEASE) == fcntl.F_WRLCK for x in leases)
                    and signal.SIGIO not in signal.sigpending(), "lost cleanup ownership")
            os.unlink(JAR, dir_fd=parent_fd)
            os.fsync(parent_fd)
            require(os.fstat(fd).st_nlink == 0 and not os.path.lexists(self.jar), "unlink unconfirmed")
        self.record("removed", status=status, allocated=target[-1])

    @contextlib.contextmanager
    def build(self):
        folder = self.jar.parent
        self.guard["check"]([folder])
        folder.mkdir(mode=0o700, parents=True, exist_ok=False)
        self.parent = directory(folder)
        source = os.environ.get("GRADLE_USER_HOME")
        self.source = Path(source).absolute() / CACHE / JAR if source else None
        if self.source:
            require(not self.source.is_relative_to(self.output), "recovery source inside scratch")
        if self.source and not os.path.lexists(self.source):
            self.source = None
        self.proof = verify_source(self.source) if self.source else None
        self.intent = False
        self.record("declare", parent=self.parent, path=str(CACHE / JAR), source=self.proof,
                    consumer="private Gradle build", release="after build exit and verified recovery",
                    retain="inputs, classpaths, PG, commands, outputs, diagnostics and native locks")
        original = None
        try:
            yield
        except BaseException as exc:
            original = exc
            raise
        finally:
            try:
                self.finish(type(original).__name__ if original else "returned")
            except (Exception, SystemExit) as error:
                if not self.intent:
                    try:
                        self.record("hold", reason=type(error).__name__)
                    except (Exception, SystemExit) as journal_error:
                        error.add_note(str(journal_error))
                if original is None:
                    raise
                original.add_note("render cache cleanup held: " + type(error).__name__)
