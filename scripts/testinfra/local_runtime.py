"""Owned local-PG18 namespace binding for the existing fixed ProcessJob executor.

No arbitrary target/URL. Private binding is controller-owned, never provided by test env.
Real cloud adapters remain disabled; this operates only on an explicitly owned local run.
"""
from pathlib import Path
import os
import re
from state import protected_json,PolicyError
from controlled_launch import birth,EXECUTOR

def ffmpeg_mount(outputs):
    """Keep the approved binary and its $ORIGIN libraries together across nested sandboxes."""
    runtime = outputs / '_ffmpeg-provider-module/ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl'
    if not runtime.is_absolute() or runtime.resolve() != runtime or not runtime.is_dir():
        raise PolicyError('missing or redirected local FFmpeg runtime')
    for name in ('ffmpeg', 'ffprobe'):
        tool = runtime / name
        if tool.is_symlink() or not tool.is_file() or not os.access(tool, os.X_OK):
            raise PolicyError('invalid local FFmpeg tool')
    return ['--tmpfs', '/usr/local', '--ro-bind', str(runtime), '/usr/local/lib/media-platform/ffmpeg']


def local_test_options(binding):
    if binding['run'] != 'pgsuite':
        return []
    inventory = (Path(binding['source']) /
                 'shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt')
    targets = inventory.read_text().splitlines()
    target = next((entry for slot, entry in enumerate(targets) if binding['attempt'] == f's{slot}'), None)
    # These tests read EP07_TEMPORAL_TARGET. The FFmpeg role already defaults to the private loopback.
    if target in {
        'local com.example.platform.workflow.WorkflowFoundationIntegrationTest',
        'local com.example.platform.runtime.WorkflowProductionAssemblyTest',
    }:
        return ['--setenv', 'EP07_TEMPORAL_TARGET', '127.0.0.1:7233']
    role = 'local com.example.platform.runtime.PlatformFfmpegWorkerApplicationTemporalRoleContextTest'
    worker_tests = {
        role,
        'local com.example.platform.runtime.render.WorkerRenderIntegrationIT',
        'local com.example.platform.runtime.P0_5WorkflowActivityRegistrationTest',
    }
    if target not in worker_tests:
        return []
    # Use the same outputs already exposed read-only by the controller. Never search PATH.
    roots = [Path(p) for p in binding['runtime_dirs'] if (Path(p) / '_platform-app/classes/java/test').is_dir()]
    if len(roots) != 1:
        raise PolicyError('unique local build required')
    options = ffmpeg_mount(roots[0]) + ['--remount-ro', '/usr/local']
    if target == role:
        options += ['--setenv', 'FFMPEG_WORKER_CONTEXT', 'true', '--setenv', 'TEMPORAL_NAMESPACE', 'default']
    return options


def sandbox_prefix(path):
    d=protected_json(path)
    if set(d)!={'container_id','identity','network_namespace','user_namespace','source','runtime_dirs','ca','scratch','run','attempt','launch'}:
        raise PolicyError('local namespace binding schema')
    if not re.fullmatch('[a-f0-9]{64}',d['container_id']):raise PolicyError('local container identity')
    if d['network_namespace']==os.readlink('/proc/self/ns/net'):raise PolicyError('host network refused for local PG18')
    pid=d['identity']['pid']
    if birth(pid)!=d['identity']:raise PolicyError('local PG process birth changed')
    for name,key in (('net','network_namespace'),('user','user_namespace')):
        if os.readlink('/proc/'+str(pid)+'/ns/'+name)!=d[key]:raise PolicyError('local PG namespace changed')
    if Path(d['source']).resolve()!=EXECUTOR.parents[2]:raise PolicyError('fixed owned source required')
    prefix=['/usr/bin/nsenter','--user=/proc/'+str(pid)+'/ns/user','--net=/proc/'+str(pid)+'/ns/net','--',
        '/usr/bin/bwrap','--unshare-user','--unshare-pid','--unshare-ipc','--unshare-uts','--unshare-cgroup',
        '--uid','1000','--gid','1000','--cap-drop','ALL','--die-with-parent','--new-session','--clearenv',
        '--ro-bind','/usr','/usr','--symlink','usr/bin','/bin','--symlink','usr/sbin','/sbin','--symlink','usr/lib64','/lib64','--symlink','usr/lib','/lib',
        '--proc','/proc','--dev','/dev','--tmpfs','/tmp','--dir','/run','--dir','/etc',
        '--ro-bind','/etc/ld.so.cache','/etc/ld.so.cache']
    # Debian packages JDK configuration under /etc; expose it read-only to Java.
    java_config=Path('/etc/java-25-openjdk')
    if java_config.is_dir() and not java_config.is_symlink():prefix+=['--ro-bind',str(java_config),str(java_config)]
    for trust in ('/etc/alternatives','/etc/ssl/certs/java','/var/lib/ca-certificates/java-cacerts'):
        if Path(trust).exists() and not Path(trust).is_symlink():prefix+=['--ro-bind',trust,trust]
    source = Path(d['source'])
    paths = [*d['runtime_dirs'], d['ca']]
    if (source/'.git').exists():
        import runpy
        view = runpy.run_path(str(source/'scripts/dev/_local_validation/service_images.py'))
        import json
        for item in [*paths, d['scratch']]:
            p = Path(item)
            if (p.resolve(strict=True) != p or p.is_relative_to(source)
                    or source.is_relative_to(p)):
                raise PolicyError('refuse redirected or overlapping checkout mount')
        mounts, identity = view['source_view'](source, source)
        receipt = Path(d['scratch']).parent/'03-build/source-identity.json'
        if (receipt.resolve(strict=True) != receipt
                or json.loads(receipt.read_bytes())['sha256'] != identity):
            raise PolicyError('validation source changed after compilation')
        prefix.extend(mounts)
    else:
        paths.insert(0, source)
    for value in paths:
        p=Path(value)
        if not p.is_absolute() or p.is_symlink() or not p.exists():raise PolicyError('local mounted runtime missing')
        prefix+=['--ro-bind',str(p),str(p)]
    prefix+=local_test_options(d)
    prefix+=['--bind',d['scratch'],d['scratch'],'--setenv','PATH','/usr/bin:/bin','--setenv','HOME',d['scratch'],
             '--setenv','TMPDIR',d['scratch'],'--setenv','LANG','C.UTF-8','--setenv','LC_ALL','C.UTF-8','--chdir',d['scratch'],'--']
    return prefix
