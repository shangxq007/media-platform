"""Resolve the approved service inputs before creating the run directory."""
import fcntl
import hashlib
import json
import os
import platform
import re
from pathlib import Path


PAIRS = (
    ('a1be1c8380f5c8ca80b4ad72f6be191f8a283e0ecb2e9496b1ee67dc0022d0f1',
     'e1534f2d0aa0ce2d79375ce20ac15a3405fc51c3e7bd374f4ac204bc94e1252c'),
    ('71351f08f4be0e8675d0c8c35c7613b37a8e247e1a346e87ae06592cfa6e2b63',
     '4771093922cbbbea0e5b43afcc4fc080c0eeb652c4e79654198845e80109827e'),
)
ROLES = ('docker.io/library/postgres:18', 'docker.io/temporalio/temporal:latest')


def supply_args(store, digest, env):
    """Never splice an explicit half-pair onto an inherited half-pair."""
    if store is None and digest is None:
        store, digest = env.get('IMAGE_STORE'), env.get('IMAGE_INDEX_SHA256')
    if not store or not Path(store).is_absolute() or not re.fullmatch('[0-9a-f]{64}', digest or ''):
        raise ValueError('need absolute --image-store and approved --image-index-sha256 together')
    return ['--image-store', str(store), '--image-index-sha256', digest]


def file_hash(path):
    if not path.is_absolute() or path.resolve(strict=True) != path or not path.is_file():
        raise ValueError('noncanonical or missing service input')
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def source_ids(root, temporal):
    images = json.loads((root/'vfs-images/images.json').read_bytes())
    layers = json.loads((root/'vfs-layers/layers.json').read_bytes())
    graph = {item['id']: item for item in layers}
    if not graph or len(graph) != len(layers):
        raise ValueError('ambiguous VFS layer index')
    selected = []
    for role in ROLES[:2 if temporal else 1]:
        matches = [item for item in images if role in item.get('names', [])]
        if len(matches) != 1 or not re.fullmatch('[0-9a-f]{64}', matches[0]['id']):
            raise ValueError('missing or ambiguous image for ' + role)
        img = matches[0]
        manifest = root/'vfs-images'/img['id']/'manifest'
        if 'sha256:' + file_hash(manifest) != img['digest']:
            raise ValueError('image manifest digest mismatch')
        data = json.loads(manifest.read_bytes())
        if data['config']['digest'] != 'sha256:' + img['id']:
            raise ValueError('image config digest mismatch')
        current = img['layer']
        seen = set()
        while current:
            if current in seen or not re.fullmatch('[0-9a-f]{64}', current):
                raise ValueError('invalid layer chain')
            seen.add(current)
            directory = root/'vfs/dir'/current
            if (directory.resolve(strict=True) != directory or not directory.is_dir()
                    or not os.statvfs(directory).f_flag & os.ST_RDONLY):
                raise ValueError('missing or writable VFS layer')
            current = graph[current].get('parent')
        if not seen or len(seen) != len(data['layers']):
            raise ValueError('incomplete layer chain')
        selected.append(img['id'])
    if tuple(selected) not in {pair[:len(selected)] for pair in PAIRS}:
        raise ValueError('unapproved service image identity')
    return selected


class ImageLease:
    """Hold the generation lock through the last service, including teardown."""

    def __init__(self, args, storage, temporal):
        if not args.offline:
            raise ValueError('routine service runs require --offline')
        self.options = supply_args(args.image_store, args.image_index_sha256, os.environ)
        self.root = Path(self.options[1])
        self.digest = self.options[3]
        self.check = storage['immutable_images']
        self.check(self.root, self.digest)
        self.lock = (self.root/'vfs-images/images.json').open('rb')
        try:
            fcntl.flock(self.lock, fcntl.LOCK_SH | fcntl.LOCK_NB)
            self.verify()
            self.ids = source_ids(self.root, temporal)
            self.identity = self._seal(args)
        except BaseException:
            self.lock.close()
            raise

    def verify(self):
        self.check(self.root, self.digest)
        if not os.path.samestat(os.fstat(self.lock.fileno()), (self.root/'vfs-images/images.json').stat()):
            raise ValueError('sealed image generation replaced')

    def _seal(self, args):
        seal = self.root/'media-platform-vfs.json'
        if seal.resolve(strict=True) != seal or not os.statvfs(seal).f_flag & os.ST_RDONLY:
            raise ValueError('invalid image seal')
        expected = os.environ.get('IMAGE_SEAL_SHA256')
        if not expected or file_hash(seal) != expected:
            raise ValueError('missing or mismatched supervisor-approved VFS seal')
        data = json.loads(seal.read_bytes())
        if (data['index'] != self.digest or data['driver'] != 'vfs'
                or data['platform'] != 'linux/amd64' or platform.machine() not in ('amd64', 'x86_64')
                or not re.fullmatch('[0-9a-f]{64}', data['verified_tree_sha256'])
                or not data['mappings'].get('uidmap') or not data['mappings'].get('gidmap')):
            raise ValueError('image seal, platform or mapping mismatch')
        archives = [args.postgres_archive]
        if len(self.ids) == 2:
            archives.append(args.temporal_archive)
        for ident, archive in zip(self.ids, archives, strict=True):
            if archive is None or file_hash(archive) != data['archives'][ident]:
                raise ValueError('missing or changed offline archive for ' + ident)
        self.mapping = data['mappings']
        return dict(images=self.ids, index=self.digest, seal=file_hash(seal))

    def verify_store(self, info, private):
        self.verify()
        host, store = info['host'], info['store']
        if (not host['security']['rootless'] or host['idMappings'] != self.mapping
                or store['graphRoot'] != str(private/'storage') or store['runRoot'] != str(private/'runroot')
                or store['configFile'] != str(private/'storage.conf')
                or store['graphDriverName'] != 'vfs' or store['containerStore']['number'] != 0):
            raise ValueError('wrong private service store or rootless mapping')

    def selected(self, ids):
        self.verify()
        if ids != self.ids:
            raise ValueError('running service identity differs from pinned source')
        self.observed = {}

    def running(self, output, index, container):
        self.verify()
        ident = container['Id']
        if (not re.fullmatch('[0-9a-f]{64}', ident) or container['Image'] != self.ids[index]
                or not container['State']['Running'] or container['State']['Pid'] <= 0
                or ident in self.observed.values() or index in self.observed):
            raise ValueError('unexpected running service identity')
        self.observed[index] = ident
        if len(self.observed) == len(self.ids):
            record = dict(self.identity, containers=[self.observed[i] for i in range(len(self.ids))])
            with (output/'07-runtime/image-source.json').open('x') as stream:
                json.dump(record, stream, sort_keys=True)

    def verify_receipt(self, output):
        self.verify()
        record = json.loads((output/'07-runtime/image-source.json').read_bytes())
        containers = record.pop('containers')
        if (record != self.identity or len(containers) != len(self.ids)
                or len(set(containers)) != len(self.ids)):
            raise ValueError('child image source mismatch')
        commands = json.loads((output/'commands.json').read_bytes())
        if any(c['name'].startswith(('pull-', 'load-')) for c in commands):
            raise ValueError('unexpected service image import')
        for label, ident in zip(('pg', 'temporal'), containers):
            if (not re.fullmatch('[0-9a-f]{64}', ident)
                    or (output/('create-' + label + '.stdout')).read_text().strip() != ident
                    or not any(c['name'] == 'create-' + label and c['exit_code'] == 0 for c in commands)
                    or not any(c['name'] == 'inspect-' + ident[:12] and c['exit_code'] == 0 for c in commands)):
                raise ValueError('missing or inconsistent service creation receipt')
            if not any(c['name'] == 'verify-image-id-' + label and c['exit_code'] == 0 for c in commands):
                raise ValueError('missing service identity check')

    def close(self):
        self.lock.close()

def resolve(args, storage, temporal):
    if args.build_only:
        return None
    lease = ImageLease(args, storage, temporal)
    import atexit
    atexit.register(lease.close)
    return lease


def lifecycle(root, run, event, **details):
    """Retain only ownership and outcome metadata, never credentials."""
    journal = root/'07-runtime/service-lifecycle.jsonl'
    flags = os.O_WRONLY | os.O_NOFOLLOW | os.O_APPEND
    if event == 'declare':
        flags |= os.O_CREAT | os.O_EXCL
    fd = os.open(journal, flags, 0o600)
    try:
        if os.fstat(fd).st_nlink != 1:
            raise ValueError('linked service ledger')
        record = json.dumps(dict(run=run, event=event, **details)).encode() + b'\n'
        if os.write(fd, record) != len(record):
            raise OSError('short service ledger write')
        os.fsync(fd)
    finally:
        os.close(fd)


def services(output, command, env, private, settings, lease):
    # Only the supplied read-only graph may satisfy service identities.
    if (private.resolve() != private or private == lease.root
            or lease.root in private.parents or private in lease.root.parents):
        raise ValueError('service storage overlaps an immutable input')
    if any(os.path.lexists(private/name) for name in ('storage', 'runroot')):
        raise ValueError('refuse preexisting private service graph')
    conf = private/'storage.conf'
    with conf.open('x', encoding='utf-8') as stream:
        stream.write(settings)
    env['CONTAINERS_STORAGE_CONF'] = str(conf)
    podman = ['/usr/bin/podman', '--remote=false', '--cgroup-manager', 'cgroupfs']
    info = json.loads(command('private-store', podman + ['info', '--format', 'json'], environment=env))
    lease.verify_store(info, private)
    ids = []
    for label, image in list(zip(('pg', 'temporal'), ROLES))[:len(lease.ids)]:
        command('verify-image-' + label, podman + ['image', 'exists', image], environment=env)
        ids.append(command('verify-image-id-' + label,
                           podman + ['image', 'inspect', '--format', '{{.Id}}', image], environment=env))
    lease.selected(ids)
    return podman


def source_view(root, destination):
    """Expose an exact worktree without linking Git metadata or writable outputs."""
    import subprocess
    tracked = subprocess.check_output(['/usr/bin/git', 'ls-files', '-z'], cwd=root)
    paths = {Path(os.fsdecode(item)) for item in tracked.split(b'\0') if item}
    if not paths or any('.git' in item.parts for item in paths):
        raise ValueError('invalid source inventory')
    # Only coalesce a subtree when every entry is included. Ignored files
    # (including Python bytecode) must never become visible through a parent.
    children, actual = {}, {}
    for path in paths:
        for node in (path, *path.parents[:-1]):
            children.setdefault(node.parent, set()).add(node.name)

    def project(path):
        item = root/path
        if item.is_symlink() or os.path.ismount(item):
            raise ValueError('redirected source')
        bind = ['--ro-bind', str(item), str(destination/path)]
        if path in paths:
            actual[path.as_posix()] = [file_hash(item), item.stat().st_mode]
            return True, bind
        requested = children[path]
        clean = path != Path('.') and set(os.listdir(item)) == requested
        split = ['--dir', str(destination/path)]
        for name in sorted(requested):
            complete, mounts = project(path/name)
            clean = clean and complete
            split.extend(mounts)
        return clean, bind if clean else split

    _, args = project(Path('.'))
    # Split directories are empty mount points, never a writable source overlay.
    args[0] = '--tmpfs'
    args += ['--remount-ro', str(destination)]
    if set(map(Path, actual)) != paths:
        raise ValueError('incomplete source view')
    identity = hashlib.sha256(json.dumps(actual, sort_keys=True).encode()).hexdigest()
    return args, identity


def verify_build(directories, scratch, identity, ca):
    """The run CA is stable even when apps and PG jobs replace their scratch."""
    if (ca.parts[-3:] != ('07-runtime', 'private-correction', 'ca.crt')
            or ca.resolve(strict=True) != ca or not ca.is_file()):
        raise ValueError('unexpected run CA')
    run = ca.parents[2]
    if (scratch.resolve(strict=True) != scratch or not scratch.is_dir()
            or not any(scratch.is_relative_to(run/role) for role in ('04-tests', '07-runtime'))):
        raise ValueError('scratch belongs to another run')
    receipt = run/'03-build/source-identity.json'
    if receipt.resolve(strict=True) != receipt:
        raise ValueError('redirected producer receipt')
    evidence = json.loads(receipt.read_bytes())
    if evidence['sha256'] != identity:
        raise ValueError('validation source changed after compilation')
    roots = [Path(v) for v in directories if Path(v).parts[-2:] == ('03-build', 'outputs')]
    if evidence.get('owner') == 'artifact-isolation':
        if (len(directories) < 2 or evidence['inputs'] !=
                hashlib.sha256(json.dumps(directories).encode()).hexdigest()):
            raise ValueError('unmatched isolation inputs')
    elif roots != [run/'03-build/outputs'] or not roots[0].is_dir() or roots[0].resolve() != roots[0]:
        raise ValueError('expected exactly one canonical validation output root')


def jdk_home():
    """The system java command may be a dispatcher rather than a JDK symlink."""
    import shutil
    value = os.environ.get('JAVA_HOME')
    home = Path(value) if value else Path(shutil.which('java')).resolve().parents[1]
    if (not home.is_absolute() or home.resolve(strict=True) != home
            or not home.is_relative_to('/usr') or home.stat().st_uid != 0
            or not re.search(r'^JAVA_VERSION="25[.][^"]+"$', (home/'release').read_text(), re.M)):
        raise ValueError('canonical system JDK 25 required')
    for part in ('release', 'bin/java', 'bin/javac'):
        path = home/part
        if (path.resolve(strict=True) != path or not path.is_file()
                or path.stat().st_uid != 0 or path.stat().st_mode & 0o022):
            raise ValueError('untrusted system JDK member')
    return home


def build_inputs(root, gradle, cache):
    if (not cache or not gradle or cache.name != 'modules-2' or not cache.is_dir()
            or cache.resolve(strict=True) != cache or gradle.resolve(strict=True) != gradle
            or gradle.parts[-2:] != ('bin', 'gradle') or not gradle.is_file()
            or not os.access(gradle, os.X_OK)):
        raise ValueError('canonical offline Gradle distribution and modules-2 required')
    wrapper = (root/'gradle/wrapper/gradle-wrapper.properties').read_text()
    version = next(line for line in wrapper.splitlines() if line.startswith('distributionUrl='))
    version = version.split('/gradle-')[-1].rsplit('-', 1)[0]
    distribution = gradle.parents[1]
    manifest = {}
    for path in distribution.rglob('*'):
        if path.is_symlink():
            raise ValueError('redirected Gradle distribution member')
        if not path.is_dir():
            manifest[path.relative_to(distribution).as_posix()] = file_hash(path)
    digest = hashlib.sha256(json.dumps(manifest, sort_keys=True).encode()).hexdigest()
    if (version != '9.1.0' or digest != '36146d32c4ea7a9ab30f8ecd86ca08f2fd9776522f1b33d2a358548ebc55f357'):
        raise ValueError('unexpected offline Gradle distribution')
    return digest


def runtime_inputs(output, dependency_root):
    """Limit the validation sandbox to the selected JARs, in producer order."""
    build = output/'03-build'
    path = build/'platform-app-test-classpath.txt'
    raw = path.read_text().strip().split(':')
    if not raw or any(not p for p in raw):
        raise ValueError('empty validation classpath')
    entries, selected = [], {}
    prefix = Path('/dependency-supply/modules-2')
    for value in raw:
        item = Path(value)
        if not item.is_absolute() or '..' in item.parts:
            raise ValueError('invalid classpath entry')
        if item.is_relative_to(prefix):
            child = item.relative_to(prefix)
            if len(child.parts) != 6 or child.parts[0] != 'files-2.1' or item.suffix != '.jar':
                raise ValueError('unexpected dependency classpath layout')
            item = dependency_root / child
            digest = file_hash(item)
            with item.open('rb') as f:
                # Gradle addresses use an unsigned hexadecimal integer (no leading zeroes).
                address = format(int.from_bytes(hashlib.file_digest(f, 'sha1').digest(), 'big'), 'x')
                if address != item.parent.name:
                    raise ValueError('dependency content differs from Gradle address')
            selected[str(item)] = digest
        elif not item.is_relative_to(build/'outputs'):
            raise ValueError('unexpected local classpath producer')
        if not item.exists() or item.resolve(strict=True) != item:
            raise ValueError('missing or redirected classpath entry')
        entries.append(str(item))
    if not selected:
        raise ValueError('no verified shared dependencies')
    path.write_text(':'.join(entries))
    (build/'selected-dependencies.json').write_text(json.dumps(selected))
    return list(selected)


class CompileOutputs:
    """Consume only approved Java compilation outputs through Gradle's own task keys."""

    def __init__(self, generation, digest, gradle, java):
        self.flags = ['--no-build-cache']
        self.binds = []
        self.tasks = set()
        self.digest = digest
        self.lock = None
        if generation is None and digest is None:
            return
        if not generation or not re.fullmatch('[0-9a-f]{64}', digest or ''):
            raise ValueError('paired compile generation and digest required')
        root = Path(generation)
        if (not root.is_absolute() or root.resolve(strict=True) != root
                or not os.statvfs(root).f_flag & os.ST_RDONLY):
            raise ValueError('compile inputs require a canonical read-only generation')
        index = root/'index.json'
        if index.stat().st_size > 65536 or file_hash(index) != digest:
            raise ValueError('unapproved compile generation')
        with index.open('rb') as stream:
            fcntl.flock(stream, fcntl.LOCK_SH | fcntl.LOCK_NB)
            self.index = index
            data = json.load(stream)
            if (data['format'] != 'java-compile-v1' or data['gradle'] != gradle
                    or data['java'] != file_hash(java/'release')
                    or data['platform'] != [platform.system(), platform.machine()]
                    or not re.fullmatch('[0-9a-f]{40}', data['producer'])
                    or not 1 <= len(data['entries']) <= 128):
                raise ValueError('incompatible compile generation')
            total = 0
            for key, entry in data['entries'].items():
                task = entry['task']
                if (not re.fullmatch('[a-f0-9]{32}', key)
                        or not re.fullmatch('(:[a-zA-Z0-9_-]+)*:compileJava', task)
                        or task in self.tasks):
                    raise ValueError('invalid compile output key or role')
                item = root/key
                total += item.stat().st_size
                if (total > 256 * 1024**2 or not os.statvfs(item).f_flag & os.ST_RDONLY
                        or item.stat().st_size != entry['bytes'] or file_hash(item) != entry['sha256']):
                    raise ValueError('untrusted or oversized compile output')
                self.tasks.add(task)
                self.binds += ['--ro-bind', str(item), '/build/compile-inputs/' + key]
            self.lock = os.fdopen(os.dup(stream.fileno()), 'rb')
        self.flags = ['--build-cache', '--init-script', '/build/compile-inputs.gradle']
        import atexit
        atexit.register(self.lock.close)
        self.verify()

    def verify(self):
        if self.lock and (not os.path.samestat(os.fstat(self.lock.fileno()), self.index.stat())
                          or file_hash(self.index) != self.digest):
            raise ValueError('compile generation replaced')

    def configure(self, build):
        if not self.tasks:
            return
        self.verify()
        (build/'compile-inputs').mkdir(mode=0o700)
        # Only locks and access metadata are private writes. No push and no remote.
        (build/'compile-inputs.gradle').write_text("""
gradle.settingsEvaluated { settings ->
    def cache = settings.buildCache
    if (cache.remote != null) throw new GradleException('Unexpected remote cache')
    cache.local.directory = new File('/build/compile-inputs')
    cache.local.push = false
}
def approved = """ + json.dumps(sorted(self.tasks)) + """
gradle.beforeProject { project ->
    project.tasks.configureEach { task ->
        task.outputs.doNotCacheIf('Only approved JavaCompile tasks can consume sealed results') {
            !(task instanceof org.gradle.api.tasks.compile.JavaCompile) ||
                !approved.contains(task.path) || !task.options.annotationProcessorPath.isEmpty()
        }
    }
}
""")

    def receipt(self, root):
        self.verify()
        outcomes = {}
        for line in (root/'build.stdout').read_text().splitlines():
            if not line.startswith('> Task :'):
                continue
            task, *flags = line[7:].split()
            status = flags[0] if flags else 'EXECUTED'
            if status == 'FROM-CACHE' and task not in self.tasks:
                raise ValueError('unexpected cached task')
            outcomes[task] = status
        (root/'03-build/compile-decisions.json').write_text(json.dumps(
            dict(generation=self.digest, writable=False, tasks=outcomes), sort_keys=True))
