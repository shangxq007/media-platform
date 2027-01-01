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
                or store['graphDriverName'] != 'vfs' or store['containerStore']['number'] != 0):
            raise ValueError('wrong private service store or rootless mapping')

    def receipt(self, output, ids):
        self.verify()
        if ids != self.ids:
            raise ValueError('running service identity differs from pinned source')
        (output/'07-runtime/image-source.json').write_text(json.dumps(self.identity, sort_keys=True))

    def verify_receipt(self, output):
        self.verify()
        if json.loads((output/'07-runtime/image-source.json').read_bytes()) != self.identity:
            raise ValueError('child image source mismatch')
        commands = json.loads((output/'commands.json').read_bytes())
        if any(c['name'].startswith(('pull-', 'load-')) for c in commands):
            raise ValueError('unexpected service image import')
        for label in ('pg', 'temporal')[:len(self.ids)]:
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


def services(output, command, env, private, settings, lease):
    # Only the supplied read-only graph may satisfy service identities.
    if (private.resolve() != private or private == lease.root
            or lease.root in private.parents or private in lease.root.parents):
        raise ValueError('service storage overlaps an immutable input')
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
    lease.receipt(output, ids)
    return podman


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
                if hashlib.file_digest(f, 'sha1').hexdigest() != item.parent.name:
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
