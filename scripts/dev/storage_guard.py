"""Bound a supervised verification subprocess. Never remove data or recover a stale lease."""
import argparse
import ctypes
import fcntl
import json
import os
from pathlib import Path
import signal
import stat
import subprocess
import sys
import time
import uuid

MIB = 1 << 20
GIB = 1024 * MIB


def require(ok, reason):
    if not ok:
        raise RuntimeError(reason)


def directory(path):
    p = Path(path)
    require(p.is_absolute() and p.resolve(strict=True) == p and p.is_dir(), "noncanonical directory")
    return p


def identity(p):
    s = p.lstat()
    return [s.st_dev, s.st_ino]


def birth(pid):
    fields = Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()
    require(fields[0] not in ("Z", "X"), "dead supervisor")
    return [pid, fields[19], Path("/proc/sys/kernel/random/boot_id").read_text().strip()]


def private_state(path):
    p = directory(path)
    require(p.stat().st_uid == os.geteuid() and not p.stat().st_mode & 0o077,
            "private storage state directory required")
    return p


def load_record(p):
    with os.fdopen(os.open(p, os.O_RDONLY | os.O_NOFOLLOW)) as f:
        s = os.fstat(f.fileno())
        require(stat.S_ISREG(s.st_mode) and s.st_nlink == 1 and s.st_uid == os.geteuid()
                and not s.st_mode & 0o077, "unsafe reservation")
        return json.load(f)


def save(state, record):
    data = json.dumps(record, sort_keys=True)
    # A pending file after interruption blocks reuse until the supervisor reconciles it.
    with os.fdopen(os.open(state / "pending", os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as f:
        f.write(data)
        f.flush()
        os.fsync(f.fileno())
    os.replace(state / "pending", state / "reservation.json")
    fd = os.open(state, os.O_DIRECTORY)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def validate(item):
    p = directory(item["path"])
    require([identity(p.parent), identity(p)] == item["identity"], "changed storage identity")
    return p


def check(paths, *, growth_mib=0):
    """A child cannot create a reservation by exporting a boolean flag."""
    try:
        state = private_state(os.environ["MP_STORAGE_STATE"])
        r = load_record(state / "reservation.json")
        require(r["state"] == "running" and r["state_id"] == identity(state)
                and r["guard"] == birth(r["guard"][0])
                and r["child"] == birth(os.getsid(0)), "unbound command")
        roots = [validate(i) for i in r["roots"]]
        require(bool(paths), "missing outputs")
        require(type(growth_mib) is int and growth_mib >= 0, "invalid growth estimate")
        if growth_mib:
            # Synchronous checkpoint for the sole serialized writer. This never
            # extends the reservation. A larger job must be admitted separately.
            require(len(paths) == 1, "one growth estimate per operation")
            sample(r)
        for path in paths:
            p = Path(path).absolute()
            require(p == p.resolve(), "noncanonical destination")
            index = next((i for i, root in enumerate(roots) if root == p or root in p.parents), None)
            require(index is not None, "unreserved destination")
            item = r["roots"][index]
            parent = next(q for q in (p, *p.parents) if q.exists())
            require(parent.stat().st_dev == roots[index].stat().st_dev and
                    filesystem(parent)[0] == item["pool"], "unreserved mount")
            if growth_mib:
                require(item["end"] + growth_mib * MIB <= min(item["cap"], item["start"] + item["peak"]),
                        "insufficient remaining growth budget")
    except (KeyError, ValueError, RuntimeError, OSError) as exc:
        raise SystemExit("Storage reservation required for this output. See docs/dev/verify.md.") from exc


def filesystem(p):
    s = os.statvfs(p)
    free = s.f_bavail * s.f_frsize
    if s.f_files:
        require(s.f_favail >= 4096, "low inodes")
        return str(s.f_fsid), free, s.f_favail
    # Btrfs dynamically allocates inodes. Use the FSID shared by subvolumes.
    buf = bytearray(1024)
    fd = os.open(p, os.O_DIRECTORY)
    try:
        fcntl.ioctl(fd, 0x8400941f, buf)  # BTRFS_IOC_FS_INFO, Linux
    finally:
        os.close(fd)
    key = str(uuid.UUID(bytes=bytes(buf[16:32])))
    meta = Path("/sys/fs/btrfs") / key / "allocation/metadata"
    headroom = int((meta / "total_bytes").read_text()) - int((meta / "bytes_used").read_text())
    require(headroom >= 256 * MIB, "low metadata headroom")
    return key, free, headroom


def allocation_scan(command, on_wait=None):
    options = dict(stdout=subprocess.PIPE, stderr=subprocess.PIPE, env={**os.environ, "LC_ALL": "C"})
    if on_wait is None:
        return subprocess.run(command, timeout=20, **options)
    # A large tree may take longer to measure than the sandbox cleanup deadline.
    # Continue reaping during the same scan, preserving both Popen exit statuses.
    with subprocess.Popen(command, **options) as scan:
        deadline = time.monotonic() + 20
        try:
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise subprocess.TimeoutExpired(command, 20)
                try:
                    stdout, stderr = scan.communicate(timeout=min(0.1, remaining))
                    return subprocess.CompletedProcess(command, scan.returncode, stdout, stderr)
                except subprocess.TimeoutExpired:
                    on_wait(scan.pid)
        except BaseException:
            scan.kill()
            raise


def allocation(root, rootless=False, on_wait=None):
    # Fail closed if private mounts, subtrees or ownership prevent a complete measurement.
    command = ["/usr/bin/du", "-sx", "-B1", "--", str(root)]
    if rootless:
        # The existing subordinate ID map can read task-owned rootless layers.
        # Do not change ownership, skip unreadable files or enter a live container.
        private_state(root)
        command = ["/usr/bin/unshare", "--map-auto", "--map-root-user", "--", *command]
    # VFS can unlink an attempt's transient files while du walks the tree.
    # Never count a partial scan. Retry once only for vanished descendants.
    original = identity(root)
    for attempt in range(2):
        result = allocation_scan(command, on_wait)
        require(identity(root) == original, "allocation root changed")
        if result.returncode == 0:
            break
        errors = (result.stderr or b"").splitlines()
        prefix = b"du: cannot access '" + os.fsencode(root) + b"/"
        require(attempt == 0 and result.returncode == 1 and errors and
                all(e.startswith(prefix) and e.endswith(b"': No such file or directory")
                    for e in errors), "incomplete allocation visibility")
    return int(result.stdout.split()[0])


def immutable_images(path, index_digest):
    """Use only an independently sealed, read-only image source, never another writable graphroot."""
    import hashlib
    root = directory(path)
    require(os.statvfs(root).f_flag & os.ST_RDONLY, "writable image supply")
    require(not (root/"db.sql").exists() and not (root/"libpod").exists(),
            "a live container database is not an image supply")
    paths = [root / "vfs-images/images.json", root / "vfs-layers/layers.json"]
    digest = hashlib.sha256()
    for f in paths:
        require(f.resolve(strict=True) == f and f.is_file() and
                os.statvfs(f).f_flag & os.ST_RDONLY, "invalid image index")
        digest.update(hashlib.sha256(f.read_bytes()).digest())
    require(digest.hexdigest() == index_digest, "changed image supply")
    return root


def budget(free, floor, margin, remaining):
    require(free >= floor + margin + remaining, "insufficient disk headroom")


def sample(r, deep=True, on_wait=None):
    pools = {}
    for item in r["roots"]:
        p = validate(item)
        key, free, available = filesystem(p)
        require(key == item["pool"], "filesystem changed")
        if deep:
            used = allocation(p, r["rootless"], on_wait)
            validate(item)
            item.setdefault("start", used)
            require(item["start"] + item["peak"] <= item["cap"], "insufficient retained budget")
            item["end"] = used
            item["high"] = max(item.get("high", 0), used)
            require(used <= item["cap"] and used - item["start"] <= item["peak"],
                    "allocation limit reached")
        pools[key] = pools.get(key, 0) + max(0, item["peak"] - max(0, item["end"] - item["start"]))
        row = r["pools"].setdefault(key, dict(start=free, low=free))
        row.update(low=min(free, row["low"]), end=free, available_inodes_or_metadata=available)
    for key, remaining in pools.items():
        row = r["pools"][key]
        require(row["start"] - row["end"] <= r["peak_by_pool"][key], "filesystem peak exceeded")
        budget(row["end"], r["floor"], r["margin"], remaining)


def reap_adopted(primary_pid, scan_pid=None):
    """Reap exited orphans while the workload is still running its own cleanup checks."""
    # Peek first. Popen alone owns the primary status, even when the command exits
    # between this check and the wait for an adopted descendant. Limit work per
    # interval so continuous exits cannot starve metering or interruption checks.
    count = 0
    for _ in range(64):
        ready = os.waitid(os.P_ALL, 0, os.WEXITED | os.WNOHANG | os.WNOWAIT)
        if ready is None or ready.si_pid in (primary_pid, scan_pid):
            break
        pid, _ = os.waitpid(ready.si_pid, os.WNOHANG)
        require(pid == ready.si_pid, "adopted child exit not confirmed")
        count += 1
    return count


def run(a):
    state = private_state(a.state)
    # One exclusive holder for ALL participating filesystems. This intentionally
    # serializes reservations, so no unallocated competing commitment is hidden.
    fd = os.open(state, os.O_DIRECTORY | os.O_NOFOLLOW)
    fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    require(not os.path.lexists(state / "pending"), "interrupted settlement")
    if a.initialize:
        require(not any(state.iterdir()) and not a.command and not a.root, "initialization requires empty state")
        save(state, dict(sequence=0, state="settled", state_id=identity(state)))
        os.close(fd)
        return 0
    require(a.root and os.path.lexists(state / "reservation.json"), "reservation missing")
    if not a.initialize:
        prior = load_record(state / "reservation.json")
        require(prior["state"] == "settled" and prior["state_id"] == identity(state),
                "unreconciled reservation")
        seq = prior["sequence"] + 1
    r = dict(rootless=a.rootless, guard=birth(os.getpid()), sequence=seq, state_id=identity(state),
             state="admitted", roots=[], pools={}, peak_by_pool={},
             floor=max(max(122, a.floor_gib) * GIB, prior.get("floor", 0)),
             margin=max(max(1, a.margin_gib) * GIB, prior.get("margin", 0)))
    roots = []
    for raw, peak, cap in a.root:
        p = directory(raw)
        require(p != p.parent and p != state and p not in state.parents and state not in p.parents,
                "state overlaps workload")
        require(all(p != q and p not in q.parents and q not in p.parents for q in roots), "nested roots")
        roots.append(p)
        peak, cap = int(peak) * MIB, int(cap) * MIB
        require(0 < peak <= cap, "invalid budget")
        key = filesystem(p)[0]
        r["peak_by_pool"][key] = r["peak_by_pool"].get(key, 0) + peak
        r["roots"].append(dict(path=str(p), pool=key, identity=[identity(p.parent), identity(p)],
                               peak=peak, cap=cap))
    require(0 <= a.retain_mib * MIB <= sum(i["peak"] for i in r["roots"]), "invalid retention budget")
    r["retention_limit"] = a.retain_mib * MIB
    sample(r)
    require(a.command[:1] == ["--"] and len(a.command) >= 2, "pass -- and a command")
    # Adopt orphaned descendants, including children that detach into new sessions.
    require(ctypes.CDLL(None).prctl(36, 1, 0, 0, 0) == 0, "subreaper unavailable")
    save(state, r)
    child = None
    interrupted = []
    for sig in (signal.SIGHUP, signal.SIGINT, signal.SIGTERM):
        signal.signal(sig, lambda n, _: interrupted.append(n))
    try:
        # Start only after the child identity is durable. No command text enters the state.
        readfd, gate = os.pipe()
        child = subprocess.Popen([sys.executable, "-IB", "-c",
            "import os,sys; fd=int(sys.argv[1]); ok=os.read(fd,1); os.close(fd); "
            "os.execvp(sys.argv[2],sys.argv[2:]) if ok==b'1' else sys.exit(75)",
            str(readfd), *a.command[1:]], start_new_session=True, pass_fds=(readfd,),
            env={**os.environ, "MP_STORAGE_STATE": str(state)})
        os.close(readfd)
        r.update(child=birth(child.pid), state="running")
        save(state, r)
        os.write(gate, b"1")
        os.close(gate)
        def drain(scan_pid=None):
            require(not interrupted, "interrupted")
            reaped = reap_adopted(child.pid, scan_pid)
            if reaped:
                r["adopted_exits_while_running"] = r.get("adopted_exits_while_running", 0) + reaped
                if scan_pid is not None:
                    r["adopted_exits_during_scan"] = r.get("adopted_exits_during_scan", 0) + reaped

        last = time.monotonic()
        while child.poll() is None:
            require(not interrupted, "interrupted")
            require(identity(state) == r["state_id"], "state changed")
            try:
                child.wait(timeout=0.1)
            except subprocess.TimeoutExpired:
                drain()
                deep = time.monotonic() - last >= 1
                sample(r, deep, drain)
                if deep:
                    last = time.monotonic()
                    save(state, r)
        # A single-use build daemon may exit just after its client. Reap only
        # terminated descendants. A live child in any session blocks settlement.
        deadline = time.monotonic() + 0.3
        while True:
            require(not interrupted, "interrupted")
            try:
                pid, _ = os.waitpid(-1, os.WNOHANG)
            except ChildProcessError:
                break
            require(time.monotonic() < deadline, "remaining descendants")
            if not pid:
                time.sleep(0.01)
        sample(r)
        require(not interrupted, "interrupted")
        try:
            os.killpg(child.pid, 0)
        except ProcessLookupError:
            pass
        else:
            raise RuntimeError("remaining child processes")
        require(not Path(f"/proc/self/task/{os.getpid()}/children").read_text().strip(),
                "remaining sessions or detached processes")
        for item in r["roots"]:
            item["retained_delta"] = item["end"] - item["start"]
        for row in r["pools"].values():
            row["available_delta"] = row["end"] - row["start"]
        # A release on one root must not hide accumulation on another.
        r["retained_growth"] = sum(max(0, item["retained_delta"]) for item in r["roots"])
        r["result"] = child.returncode
        require(r["retained_growth"] <= r["retention_limit"], "unreconciled retained growth")
        r["state"] = "settled"
        return child.returncode if child.returncode >= 0 else 128 - child.returncode
    except BaseException:
        r.update(state="hold")
        if child is not None and child.poll() is None and os.getsid(child.pid) == child.pid:
            os.killpg(child.pid, signal.SIGTERM)
            child.wait(timeout=120)
        raise
    finally:
        require(identity(state) == r["state_id"], "state identity changed")
        save(state, r)
        os.close(fd)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rootless", action="store_true", help="Measure private roots with the existing subordinate ID mapping")
    parser.add_argument("--state", required=True)
    parser.add_argument("--initialize", action="store_true", help="One-time setup in an empty private directory")
    parser.add_argument("--retain-mib", type=int, default=0,
                        help="Expected positive growth retained across roots after exit, within reserved peak")
    parser.add_argument("--root", action="append", nargs=3,
                        metavar=("DIRECTORY", "GROWTH_MIB", "TOTAL_MIB"))
    parser.add_argument("--floor-gib", type=int, default=122)
    parser.add_argument("--margin-gib", type=int, default=2)
    parser.add_argument("command", nargs=argparse.REMAINDER)
    try:
        sys.exit(run(parser.parse_args()))
    except (RuntimeError, ValueError, OSError, subprocess.SubprocessError, KeyError) as error:
        print("Storage hold:", str(error) if isinstance(error, RuntimeError) else type(error).__name__,
              file=sys.stderr)
        sys.exit(75)
