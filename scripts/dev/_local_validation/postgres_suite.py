"""Run the fixed PostgreSQL test inventory with one restricted database receipt per class."""
import hashlib
import json
from pathlib import Path
import re
import secrets
import time
import runpy

_layout = runpy.run_path(str(Path(__file__).resolve().parents[2] / 'project_paths.py'))


def database_consumers(source):
    """Concrete descendants require isolated PG even when the test lives in a parent."""
    parents = {}
    abstract = set()
    isolated = set()
    for _, base in _layout['test_roots'](source):
        for file in base.rglob('*.java'):
            text = file.read_text()
            declaration = re.search(r'\b(?:(abstract)\s+)?class\s+' + re.escape(file.stem)
                                    + r'\s+extends\s+([\w.]+)', text)
            name = '.'.join((*file.relative_to(base).parts[:-1], file.stem))
            # Direct launch consumers and transaction tests using the shared controlled
            # world have no base class. The provider self-test has its own launcher mode.
            if (name != 'com.example.platform.shared.test.TestDatabaseConnectionProviderTest'
                    and re.search(r'@(?:Test|ParameterizedTest|RepeatedTest)\b', text)
                    and ('fromControlledLaunch(' in text or file.match('*/testinfra/*PostgresTest.java'))):
                isolated.add(name)
            if declaration:
                if name in parents:
                    raise ValueError('ambiguous test identity: ' + name)
                parents[name] = declaration[2].split('.')[-1]
                if declaration[1]:
                    abstract.add(name)
    owners = {'PostgresTestContainerSupport'}
    while True:
        found = {name for name, parent in parents.items() if parent in owners}
        new = {name.split('.')[-1] for name in found} - owners
        if not new:
            return (found | isolated) - abstract
        owners.update(new)


def inventory(source):
    path = source / 'foundation/shared-kernel/src/testFixtures/resources/com/example/platform/shared/test/postgres-targets.txt'
    lines = path.read_text().splitlines()
    if not lines or any(not re.fullmatch(r'(?:core|local) (?:\w+\.)+\w+(?:#\w+)?', row) for row in lines):
        raise ValueError('missing or malformed PG18 inventory')
    targets = [line.split()[1] for line in lines]
    if len(set(targets)) != len(targets):
        raise ValueError('duplicate PG18 inventory')
    # Method shards have to include inherited tests. Keep existing shard numbers stable.
    owner = 'com.example.platform.H7V2CanonicalOwnershipInvariantTest'
    base = source / 'applications/platform-app/src/test/java/com/example/platform'
    methods = set()
    for fixture in ('H7V2CanonicalOwnershipInvariantTest.java', 'migration/CanonicalRevisionTransactions.java'):
        body = (base / fixture).read_text()
        found = re.findall(r'@Test\b(?:(?!@Test\b|\{).)*?void\s+(\w+)\s*\(', body, re.S)
        if not found or len(found) != len(re.findall(r'@Test\b', body)):
            raise ValueError('unresolved inherited PG18 coverage')
        methods.update(owner + '#' + name for name in found)
    if {name for name in targets if name.partition('#')[0] == owner} != methods:
        raise ValueError('incomplete PG18 method coverage')
    missing = database_consumers(source) - set(targets)
    if missing:
        raise ValueError('missing mandatory PG18 class: ' + ', '.join(sorted(missing)))
    return targets


def needs_temporal(targets):
    """These fixtures use an external service in the private database network."""
    external = {
        'com.example.platform.runtime.PlatformFfmpegWorkerApplicationTemporalRoleContextTest',
        'com.example.platform.workflow.WorkflowFoundationIntegrationTest',
        'com.example.platform.runtime.WorkflowProductionAssemblyTest',
    }
    return any(target.partition('#')[0] in external for target in targets)


def covers(cases, target):
    owner, _, method = target.partition('#')
    return any(f'[class:{owner}]' in case and (not method or f':{method}(' in case) for case in cases)


def plan(source, selection=None, mode=None, impact=None):
    targets = inventory(source)
    if mode is None:
        mode = 'full' if selection is None else 'targeted'
    if mode == 'full' and selection is None and impact is None:
        return mode, list(enumerate(targets))
    if mode == 'not_applicable' and selection is None and impact in ('services-readiness', 'ui-rehearsal'):
        return mode, []
    if (mode != 'targeted' or not selection or impact is not None
            or len(set(selection)) != len(selection) or set(selection) - set(targets)):
        raise ValueError('ambiguous PG18 scope or invalid exact target')
    return mode, [(i, target) for i, target in enumerate(targets) if target in selection]


def verified_cases(out, slot=None, target=None):
    evidence = json.loads((out / 'result.json').read_text())
    proof = evidence.get('proof')
    if (evidence.get('state') != 'COMPLETE' or evidence.get('executor_closed') is not True
            or not isinstance(proof, dict) or proof.get('authority') != 'linux-subreaper-waitpid'
            or proof.get('kernel_wait') != 'ECHILD' or type(proof.get('exit_code')) is not int
            or proof.get('complete') is not True or proof.get('admission_closed') is not True
            or not evidence.get('identity') or proof.get('job_identity') != evidence['identity']):
        raise RuntimeError('PostgreSQL suite executor identity or completion uncertain')
    before = (out / 'candidate-input-manifest.tsv').read_bytes()
    if (not before or before != (out / 'candidate-after-manifest.tsv').read_bytes()
            or hashlib.sha256(before).hexdigest() != evidence.get('candidate_sha256')
            or json.loads((out / 'command.json').read_text()).get('candidate_sha256') != evidence.get('candidate_sha256')
            or evidence.get('source_unchanged') is not True or evidence.get('real_database') is not True):
        raise RuntimeError('PostgreSQL input or runtime proof missing')
    stdout = (out / 'stdout.log').read_text()
    rows = re.findall(r'^\[\s*(\d+) tests (found|skipped|started|aborted|successful|failed)\s*\]$', stdout, re.M)
    counts = {key: int(value) for value, key in rows}
    cases = [line[16:] for line in stdout.splitlines() if line.startswith('CONTROLLED_TEST ')]
    if target is not None:
        shards = [line for line in stdout.splitlines() if line.startswith('PG18_SUITE_SHARD ')]
        owner, _, method = target.partition('#')
        if shards != [f'PG18_SUITE_SHARD {slot} {target}'] or any(
                f'[class:{owner}]' not in case or (method and f':{method}(' not in case) for case in cases):
            return []
    if (proof.get('exit_code') != 0 or len(rows) != 6 or len(counts) != 6
            or not cases or len(cases) != len(set(cases))
            or any(not case.endswith(' SUCCESSFUL') for case in cases)
            or any(counts[key] != len(cases) for key in ('found', 'started', 'successful'))
            or any(counts[key] for key in ('skipped', 'aborted', 'failed'))):
        return []
    if target is None and any(line.startswith('PG18_SUITE_SHARD ') for line in stdout.splitlines()):
        return []
    return cases


def confirm_closed(command, admin, podenv, attempt, database, role):
    # Login and new connections are already fenced. Observe backend exit without
    # terminating sessions. Keep every observation and fail closed on ambiguity.
    for i in range(6):
        key = 'suite-zero-' + attempt + (f'-{i}' if i else '')
        active = command(key, admin + ['-A', '-t'], environment=podenv,
                         input=f"SELECT count(*) FROM pg_stat_activity WHERE datname='{database}' OR usename='{role}';")
        count = active.strip()
        if count == '0':
            return
        if not re.fullmatch('[1-9][0-9]*', count):
            raise RuntimeError('unknown PostgreSQL session state')
        if i < 5:
            time.sleep(0.2)
    raise RuntimeError('PostgreSQL attempt still in use')


def require_suite_closed(root):
    """A suite receipt is written only after all started jobs and database sessions have ended."""
    receipt = root / '04-tests/pg18/result.json'
    if not receipt.is_file() or receipt.is_symlink():
        raise RuntimeError('PG18 suite completion unknown, retain resources')
    if json.loads(receipt.read_text()).get('executor_closed') is not True:
        raise RuntimeError('PG18 suite executor not closed, retain resources')


def attempt_scope(binding, admin, slot):
    """Only the isolated suite creator may address one of its new scratch databases."""
    cid = binding.get('container_id')
    if (type(slot) is not int or slot < 0 or binding.get('launch') != 'local-validation'
            or not isinstance(cid, str) or not re.fullmatch('[0-9a-f]{64}', cid)
            or admin[-13:] != ['exec', '-i', '--user', 'postgres', cid, 'psql', '-X', '-v',
                               'ON_ERROR_STOP=1', '-U', 'mp_owner', '-d', 'mp_f8']):
        raise RuntimeError('unbound PG18 suite owner')
    attempt = f's{slot}'
    database = 'mp_f8_pgsuite_' + attempt
    role = 'mp_test_pgsuite_' + attempt
    # Keep the cluster and postmaster in the identity as well as both catalog OIDs.
    scope = f"""FROM pg_catalog.pg_database d, pg_catalog.pg_roles r
WHERE current_database()='mp_f8' AND current_user='mp_owner'
AND current_setting('server_version_num')::int / 10000 = 18
AND d.datname='{database}' AND NOT d.datistemplate AND d.datdba=current_user::regrole
AND r.rolname='{role}' AND NOT (r.rolsuper OR r.rolcreatedb OR r.rolcreaterole
OR r.rolreplication OR r.rolbypassrls)"""
    return attempt, database, role, scope


# In psql, \gset requires exactly one row. ON_ERROR_STOP prevents the following
# statement if a name is missing or an identity or fence no longer matches.
IDENTITY = """concat_ws(':', (pg_control_system()).system_identifier,
    extract(epoch FROM pg_postmaster_start_time())::bigint, d.oid, r.oid)"""


def run_postgres_suite(root, source, binding, admin, podenv, command, selection=None, mode=None, impact=None):
    scope, selected = plan(source, selection, mode, impact)
    result_dir = root / '04-tests/pg18'
    result_dir.mkdir(mode=0o700)
    if scope == 'not_applicable':
        result = dict(executor_closed=True, scope=scope, impact=impact, verdict='NOT_APPLICABLE',
                      targets=[], passed=None)
        (result_dir / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
        return None
    outcomes = []
    for slot, target in selected:
        attempt, database, role, scope_sql = attempt_scope(binding, admin, slot)
        query = admin + ['-qAt']
        password = secrets.token_urlsafe(32)
        password_file = root / '07-runtime/private-correction' / (role + '-password')
        password_file.touch(mode=0o600)
        password_file.write_text(password)
        identity = command('suite-create-' + attempt, query, environment=podenv, input=
                "CREATE ROLE " + role + " LOGIN NOSUPERUSER NOCREATEROLE NOCREATEDB NOREPLICATION NOBYPASSRLS PASSWORD '" + password + "';\n"
                "CREATE DATABASE " + database + " TEMPLATE template0;\n"
                "REVOKE ALL ON DATABASE " + database + " FROM PUBLIC;\n"
                "GRANT CONNECT, CREATE, TEMP ON DATABASE " + database + " TO " + role + ";\n"
                f"SELECT {IDENTITY} {scope_sql} AND d.datallowconn AND r.rolcanlogin;")
        if not re.fullmatch(r'[1-9][0-9]*(:[1-9][0-9]*){3}', identity):
            raise RuntimeError('missing PG18 creation identity')
        owned = f"{scope_sql} AND {IDENTITY}='{identity}'"
        command('suite-public-' + attempt, admin[:-1] + [database], environment=podenv,
                input="GRANT CREATE, USAGE ON SCHEMA public TO " + role + ";")
        receipt = result_dir / (attempt + '-binding.json')
        receipt.touch(mode=0o600)
        receipt.write_text(json.dumps(dict(binding, run='pgsuite', attempt=attempt)))
        out = result_dir / attempt
        command_ok = True
        try:
            command('pg18-' + attempt, ['python3', '-I', '-B', str(source / 'scripts/test-infra'), 'pg18-local',
                    '--binding', str(receipt), '--password-file', str(password_file),
                    '--classpath-file', str(root / '03-build/platform-app-test-classpath.txt'),
                    '--output', str(out)], timeout=360)
        except RuntimeError:
            # Retain the failed result and complete independent classes only after proving job exit.
            command_ok = False
        cases = verified_cases(out, slot, target)
        passed = command_ok and bool(cases)
        outcome = dict(target=target, passed=passed, cases=cases, scratch_identity=identity)
        command('suite-fence-' + attempt, query, environment=podenv, input=
                f"SELECT 1 AS owned {owned} AND d.datallowconn AND r.rolcanlogin \\gset\n"
                f"ALTER ROLE {role} NOLOGIN;\nALTER DATABASE {database} ALLOW_CONNECTIONS false;")
        confirm_closed(command, admin, podenv, attempt, database, role)
        if passed:
            # Keep failed attempts for normal stack teardown. Release only the
            # verified successful database, never another session or application data.
            size = command('suite-release-' + attempt, query, environment=podenv, input=
                    f"SELECT pg_database_size(d.oid) AS db_bytes {owned} "
                    f"AND NOT d.datallowconn AND NOT r.rolcanlogin AND NOT EXISTS "
                    f"(SELECT FROM pg_stat_activity WHERE datid=d.oid OR usesysid=r.oid) \\gset\n"
                    f"DROP DATABASE {database};\n"
                    f"SELECT :db_bytes WHERE NOT EXISTS "
                    f"(SELECT FROM pg_database WHERE datname='{database}');")
            if not re.fullmatch('[1-9][0-9]*', size):
                raise RuntimeError('unconfirmed PG18 scratch release')
            outcome['released_database_bytes'] = int(size)
        outcomes.append(outcome)
        password_file.unlink()
    result = dict(executor_closed=True, scope=scope, targets=outcomes, passed=len(outcomes) == len(selected) > 0 and all(o['passed'] for o in outcomes))
    (result_dir / 'result.json').write_text(json.dumps(result, indent=2) + '\n')
    return result['passed']
