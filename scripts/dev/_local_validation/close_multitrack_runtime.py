"""Close only the run-owned PostgreSQL/Temporal containers and volume."""
import json
from pathlib import Path
import time


def process_identity(pid):
    try:
        stat = Path(f'/proc/{pid}/stat').read_text().rsplit(')', 1)[1].split()
        return stat[19] if stat[0] != 'Z' else None
    except FileNotFoundError:
        return None


def close(base, env, root, run, volume, clients, command, *, before_suite=False):
    report = {'result': 'BLOCKED', 'containers': [], 'volume': volume}
    label = 'media-platform.f8-run'
    def podman(name, *args):
        return command(name, base + list(args), environment=env)
    try:
        from postgres_suite import require_suite_closed
        if before_suite:
            if clients is not None or (root/'04-tests/pg18').exists():
                raise RuntimeError('uncertain client ownership')
        else:
            require_suite_closed(root)
        if clients is not None:
            app = Path((root / '07-runtime/current-apps.txt').read_text().strip())
            proof = json.loads((app / 'complete.json').read_text())
            if not (clients.poll() is not None and proof['all_children_reaped']):
                raise RuntimeError('unverified service ownership or closure')
        existing = podman('multitrack-owned-containers', 'ps', '-a', '--no-trunc',
                          '--filter', f'label={label}={run}', '--format', '{{.ID}}').split()
        containers = []
        for ident in existing:
            info = json.loads(podman('multitrack-inspect-' + ident[:12], 'container', 'inspect', ident))[0]
            if not (info['Id'] == ident and info['Config']['Labels'][label] == run):
                raise RuntimeError('unverified service ownership or closure')
            if not (info['Name'] in {f'f8-temporal-{run}', f'f8-pg18-{run}'}):
                raise RuntimeError('unverified service ownership or closure')
            containers.append(info)
        for info in sorted(containers, key=lambda item: 'temporal' not in item['Name']):
            ident = info['Id']
            pid_file = info.get('ConmonPidFile')
            conmon = info['State'].get('ConmonPid') or (int(Path(pid_file).read_text()) if pid_file and Path(pid_file).exists() else 0)
            original = process_identity(conmon)
            record = {'id': ident, 'name': info['Name'], 'original_conmon': conmon}
            report['containers'].append(record)
            name = ident[:12]
            if info['State']['Status'] not in {'configured', 'created', 'exited', 'stopped'}:
                podman('multitrack-stop-' + name, 'stop', '--time', '30', ident)
            state = json.loads(podman('multitrack-stopped-' + name, 'container', 'inspect', ident))[0]['State']
            if not (not state['Running'] and not state['Pid'] and state['Status'] in {'configured', 'created', 'exited', 'stopped'}):
                raise RuntimeError('unverified service ownership or closure')
            deadline = time.monotonic() + 5
            while original and process_identity(conmon) == original and time.monotonic() < deadline:
                time.sleep(.05)
            record['conmon_exited'] = not original or process_identity(conmon) != original
            if not (record['conmon_exited']):
                raise RuntimeError('unverified service ownership or closure')
            podman('multitrack-remove-' + name, 'rm', ident)
            record['removed'] = True
        volumes = podman('multitrack-owned-volumes', 'volume', 'ls', '--filter',
                          f'label={label}={run}', '--format', '{{.Name}}').split()
        if not (set(volumes) <= {volume}):
            raise RuntimeError('unverified service ownership or closure')
        if volume in volumes:
            proof = json.loads(podman('multitrack-volume-owner', 'volume', 'inspect', volume))[0]
            if (proof['Name'] != volume or proof['Labels'].get(label) != run
                    or proof.get('Driver') != 'local' or proof.get('Options')):
                raise RuntimeError('volume ownership or backing uncertain')
            podman('multitrack-remove-volume', 'volume', 'rm', volume)
        report['remaining_containers'] = podman('multitrack-container-inventory', 'ps', '-aq', '--no-trunc').split()
        if not (report['remaining_containers'] == []):
            raise RuntimeError('unverified service ownership or closure')
        report['remaining_volumes'] = podman('multitrack-volume-inventory', 'volume', 'ls', '-q').split()
        if not (report['remaining_volumes'] == []):
            raise RuntimeError('unverified service ownership or closure')
        report['result'] = 'PASS'
    except Exception as failure:
        report['error'] = type(failure).__name__
        raise
    finally:
        (root / 'cleanup.json').write_text(json.dumps(report, indent=2))
