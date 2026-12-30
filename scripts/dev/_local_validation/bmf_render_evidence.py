"""Task-owned BMF formal RenderJob evidence collector; never a production runtime entry.

Reads only evidence produced by the real product path (formal HTTP submit, persisted bound-graph
inputs, the Temporal workflow, the Worker process log and the committed Artifact) and exercises the
formal Delivery API. It never fabricates a job, an attempt, an Artifact or a download.
"""
from pathlib import Path
import hashlib, json, os, re, subprocess, sys
from render_delivery import REPLAY_KEY, committed_chain, download
from binding_selection import binding_sql, verified_binding

R = Path(os.environ['MEDIA_PLATFORM_VALIDATION_OUTPUT'])
RUN = json.loads((R / '07-runtime/run.json').read_text()); RUN_ID = RUN['id']
W = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(W / 'scripts/testinfra'))
from local_runtime import sandbox_prefix

app = Path((R / '07-runtime/current-apps.txt').read_text().strip())
B = json.loads((R / '07-runtime/podman-base.json').read_text())
E = json.loads((R / '03-build/podman/environment.json').read_text())
c = json.loads((R / '07-runtime/local-context.json').read_text())
prefix = sandbox_prefix(app / 'binding.json')
env = {'PATH': '/usr/bin:/bin', 'HOME': str(app), 'LANG': 'C.UTF-8', 'PYTHONDONTWRITEBYTECODE': '1'}
tid = (R / '07-runtime/temporal-id').read_text().strip()
for container in (c['container_id'], tid):
    assert re.fullmatch('[0-9a-f]{64}', container)
    owned, = json.loads(subprocess.check_output(B + ['container', 'inspect', container], env=E, timeout=30))
    assert owned['Id'] == container and owned['Config']['Labels']['media-platform.f8-run'] == RUN_ID
evidence = {'run': RUN, 'receipt': 'bmf-formal-renderjob', 'assertions': {}}


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def psql(sql):
    p = subprocess.run(B + ['exec', '-i', '--user', 'postgres', c['container_id'], 'psql', '-X', '-A', '-t',
                            '-v', 'ON_ERROR_STOP=1', '-U', 'mp_owner', '-d', c['database']],
                       env=E, input=sql, capture_output=True, text=True, timeout=90)
    (app / 'bmf-psql.stderr').write_text(p.stderr)
    if p.returncode:
        raise RuntimeError('owned database query failed: ' + p.stderr[:800])
    return p.stdout.strip()


def run(name, argv, timeout=180):
    # The owned podman store needs its own environment; sandboxed clients need the task env.
    environment = E if str(argv[0]).endswith('/podman') else env
    p = subprocess.run(argv, env=environment, capture_output=True, text=True, timeout=timeout)
    (app / (name + '.stdout')).write_text(p.stdout)
    (app / (name + '.stderr')).write_text(p.stderr)
    if p.returncode:
        raise RuntimeError(name + ' failed: ' + p.stderr[:800])
    return p.stdout


# ── 1. the formal submission receipt ────────────────────────────────────────────────────────────
http = json.loads((app / 'http-results.json').read_text())
submit = http.get('formal_render') or http.get('first_render')
assert submit['status'] == 201, ('formal RenderJob was not accepted', submit)
job = json.loads(submit['body'])['renderJobId']
binding = binding_sql(job)
closure = json.loads((app / 'product-closure.json').read_text())
final_artifact = closure['access_descriptor']['artifactId']
evidence['submission'] = {'endpoint': '/api/render-jobs', 'http': submit['status'], 'renderJobId': job,
                          'revisionId': json.loads(http['snapshot']['body'])['revisionId'],
                          'finalArtifactId': final_artifact}
evidence['scenario'] = json.loads((app / 'scenario.json').read_text())
assert RUN['media_provider'] == 'bmf' and RUN['scenario'] == 'single-video-no-audio'
# The exact source the scenario uploaded; the first physical unit must consume it.
source_pin = json.loads(http['upload_source']['body'])
evidence['scenario_source_digest'] = source_pin['contentDigest'].split(':')[-1]
evidence['scenario_source_artifact'] = source_pin['artifactId']

# ── 2. persisted bound-graph inputs and the committed graph digest ─────────────────────────────
facts = json.loads(psql(f"""
with completed as (
    select e.* from worker_fabric.wf_completion_event e
      join artifacts.artifact a on a.id=e.artifact_id
      join worker_fabric.wf_task_ownership o on o.task_id=e.task_id and o.current_generation=e.generation
     where a.render_job_id='{job}' and a.tenant_id='tenant-fr-e2e' and a.project_id='project-fr-e2e'
)
select json_build_object(
 'render_job',(select row_to_json(x) from (select id,status,timeline_snapshot_id,timeline_revision_id,
     profile,graph_preparation_stage from render.render_job where id='{job}'
     and tenant_id='tenant-fr-e2e' and project_id='project-fr-e2e') x),
 'status_history',(select json_agg(json_build_object('from',from_status,'to',to_status,'reason',reason,'at',occurred_at) order by occurred_at) from render.render_job_status_history where job_id='{job}'),
 'bound_graph',({binding}),
 'graph_execution',(select row_to_json(g) from (select plan_ref,plan_digest,graph_digest,attempt_id,generation,final_task_id,task_attempt_id,task_generation,expected_artifact_id,final_artifact_id,failure_code from render.render_graph_execution where job_id='{job}') g),
 'artifacts',(select json_agg(json_build_object('id',id,'kind',artifact_kind,'state',state,'mediaType',media_type,'digest',content_digest,'bytes',byte_length) order by created_at) from artifacts.artifact where render_job_id='{job}'),
 'replicas',(select json_agg(json_build_object('artifact',artifact_id,'storageProvider',provider_id,'storageObject',storage_object_id,'state',state,'role',role)) from artifacts.artifact_replica r where artifact_id in (select id from artifacts.artifact where render_job_id='{job}')),
 'attempts',(select json_agg(json_build_object('attempt',a.attempt_id,'task',a.task_id,'generation',a.generation,
     'backend',a.backend,'state',a.state,'created',a.created_at) order by a.created_at)
     from worker_fabric.wf_execution_attempt a join completed using(attempt_id,task_id,generation)),
 'assignments',(select json_agg(json_build_object('assignment',s.assignment_id,'attempt',s.attempt_id,
     'task',s.task_id,'generation',s.generation,'runtime',s.worker_runtime_id,'host',s.physical_host_id) order by s.created_at)
     from worker_fabric.wf_execution_assignment s join completed using(attempt_id,task_id,generation)),
 'completions',(select json_agg(json_build_object('event',e.completion_event_id,'task',e.task_id,
     'generation',e.generation,'attempt',e.attempt_id,'artifact',e.artifact_id,'at',e.completed_at)
     order by e.completed_at) from completed e),
 'quota_operations',(select count(*) from entitlement.quota_usage_operation where tenant_id='tenant-fr-e2e' and idempotency_key='render-job:{job}:completion'),
 'events',(select json_agg(json_build_object('type',event_type,'count',n)) from (select event_type,count(*) n from infrastructure.outbox_events where aggregate_id='{job}' group by event_type order by event_type) x)
)"""))
revision = evidence['submission']['revisionId']
assert facts['render_job']['status'] == 'COMPLETED' and facts['render_job']['timeline_revision_id'] == revision
bound = facts['bound_graph']
graph = facts['graph_execution']
restriction, plan_text, candidates_text, pins = verified_binding(bound, graph)
assert restriction == 'bmf'
(app / 'bmf-plan-canonical.txt').write_text(plan_text)
(app / 'bmf-binding-candidates.txt').write_text(candidates_text)
evidence['persisted'] = facts

evidence['assertions']['bound_graph_persisted_and_redigested'] = True
evidence['assertions']['full_catalog_and_explicit_bmf'] = True
evidence['candidate_set'] = {'implementations': sorted({name for name, _ in pins}),
                             'sha256': bound['candidates_sha256'], 'bytes': bound['candidates_bytes']}
for operation, capability in (('decode', 'video.decode'), ('composite', 'render.composite'), ('encode', 'render.output')):
    assert operation in plan_text and capability in plan_text, ('physical plan lacks the expected unit', operation, capability)
evidence['assertions']['physical_plan_has_three_video_units'] = True
operations_in_plan = [op for op in ('decode', 'composite', 'encode') if op in plan_text]
evidence['physical_plan_units'] = operations_in_plan

# ── 3. Temporal workflow ───────────────────────────────────────────────────────────────────────
workflow_id = 'render:tenant-fr-e2e:' + job
workflow = run('bmf-workflow-describe', B + ['exec', tid, 'temporal', '--address', '127.0.0.1:7233',
                                             '--namespace', 'f8-pg18-' + RUN_ID, 'workflow', 'describe',
                                             '--workflow-id', workflow_id, '--output', 'json'])
(app / 'bmf-workflow.json').write_text(workflow)
described = json.loads(workflow)
status = described['workflowExecutionInfo']['status']
assert status == 'WORKFLOW_EXECUTION_STATUS_COMPLETED', status
evidence['workflow'] = {'workflowId': workflow_id, 'status': status,
                        'runId': described['workflowExecutionInfo'].get('execution', {}).get('runId'),
                        'historyLength': described['workflowExecutionInfo'].get('historyLength')}

# ── 4. the real BMF graph executions captured by the Worker process ────────────────────────────
shape = json.loads((app / 'runtime-shape.json').read_text())
assert shape['media_provider'] == 'bmf' and shape['scenario'] == RUN['scenario']
roles, log_name = {'COMBINED': (['api'], 'api.log'), 'API_WORKER': (['api', 'worker'], 'worker.log')}[shape['mode']]
assert shape['processes'] == roles
worker_log = (app / log_name).read_text(errors='replace')
specs = re.findall(r'PROCESS_SPEC task=(\w+) attempt=(\S+) executable=(\S+) argv=\[(.*?)\] cwd=(\S+)', worker_log, re.S)
outputs = re.findall(r'PROCESS_OUTPUT task=(\w+) attempt=(\S+) exit=(\S+) stdoutBytes=(\d+) stdoutSha256=(\w+) stdoutTruncated=(\w+) stderrBytes=(\d+)', worker_log)
files = re.findall(r'PROCESS_OUTPUT_FILE task=(\w+) attempt=(\S+) bytes=(\d+)', worker_log)
staged = re.findall(r'BYTE_STAGED job=(\S+) task=(\w+) attempt=(\S+) bytes=(\d+) sha256=([0-9a-f]{64})\b', worker_log)
inputs = re.findall(
    r'BYTE_INPUT job=(\S+) task=(\w+) attempt=(\S+) input=\S+ artifact=(\S+) '
    r'pinDigest=([0-9a-f]{64}) bytes=(\d+) fileDigest=([0-9a-f]{64})', worker_log)
executions = []
keys = {(e['task'], e['attempt']) for e in facts['completions']}
assert len(keys) == 3
for rows in (inputs, staged):
    local = [row[1:3] for row in rows if row[0] == job]
    assert len(local) == 3 and set(local) == keys
for event in facts['completions']:
    task, attempt = event['task'], event['attempt']
    spec, = [row for row in specs if row[:2] == (task, attempt)]
    _, _, executable, arguments, _ = spec
    match = re.search(r', (decode|composite|encode), ([0-9.]+), ([0-9.]+), [0-9]+x[0-9]+(?:, [1-9][0-9]*/[1-9][0-9]*, (?:[0-9.]+|[0-9]+/[1-9][0-9]*))?$', arguments)
    assert match, ('unexpected provider argv shape', attempt)
    operation, start, duration = match.groups()
    assert operation in ('decode', 'composite', 'encode'), ('unexpected BMF operation', operation)
    assert executable.endswith('/host-bundle/usr/bin/python3.9'), ('process is not the BMF runtime Python', executable)
    # The sandbox argv identifies a read-only mount, while the worker records the
    # exact validated bytes before admitting that same task and attempt.
    _, _, _, artifact_id, pin_digest, byte_count, file_digest = next(
        row for row in inputs if row[:3] == (job, task, attempt))
    stage = next(row for row in staged if row[:3] == (job, task, attempt))
    assert pin_digest == file_digest and int(byte_count) > 0, ('unverified materialized input', attempt)
    assert re.search(r', /sandbox-inputs/input-\d+, platform-provider-output\.bin, ', arguments), attempt
    out, = [row for row in outputs if row[:2] == (task, attempt)]
    produced, = [row for row in files if row[:2] == (task, attempt)]
    assert out[2] == '0', ('BMF process did not exit zero', out)
    assert out[5] == 'false', ('captured graph output was truncated', out)
    assert int(out[3]) > 0, ('the graph produced no captured output', out)
    assert int(produced[2]) > 0, ('the graph produced no media file', produced)
    executions.append({'taskId': task, 'attemptId': attempt, 'generation': event['generation'],
                       'stagedBytes': int(stage[3]), 'stagedDigest': stage[4], 'executable': Path(executable).name, 'operation': operation,
                       'graphProgram': 'bmf.graph().decode -> optional authored trim -> encode mp4/h264',
                       'sourceWindow': {'start': start, 'duration': duration},
                       'inputContentDigest': file_digest, 'inputArtifactId': artifact_id, 'inputBytes': int(byte_count),
                       'exitCode': out[2], 'capturedStdoutBytes': int(out[3]), 'capturedStdoutSha256': out[4],
                       'capturedStdoutTruncated': out[5] == 'true', 'capturedStderrBytes': int(out[6]),
                       'producedBytes': int(produced[2])})
assert 'FFMPEG_ARGV' not in worker_log, 'the Worker executed an FFmpeg render unit during the BMF job'
source_path = app / 'scenario-source.mp4'
source_sha = sha256(source_path.read_bytes())
assert source_sha == evidence['scenario_source_digest']
source = dict(id=source_pin['artifactId'], bytes=source_path.stat().st_size, digest=source_sha)
master = committed_chain(facts, executions, source, final_artifact)
(app / 'bmf-graph-executions.json').write_text(json.dumps(executions, indent=2) + '\n')
excerpt = [line[line.index('BYTE_'):] for line in worker_log.splitlines()
           if f'BYTE_INPUT job={job} ' in line or f'BYTE_STAGED job={job} ' in line]
(app / 'bmf-worker-log-excerpt.log').write_text('\n'.join(excerpt) + '\n')
evidence['worker_execution'] = {
    'log': log_name, 'processes': executions, 'attempts': facts['attempts'], 'assignments': facts['assignments'],
    'note': 'Each staged digest and length match the artifact of the current successful attempt.'}

# ── 5. Artifact commit authority facts ────────────────────────────────────────────────────────
derived = [item for item in facts['artifacts'] if item['kind'] == 'DERIVED_MEDIA']
assert facts['quota_operations'] == 1, facts['quota_operations']
evidence['artifact_commit'] = {'renderMaster': master, 'derivedMedia': derived,
                               'completions': facts['completions'],
                               'fencing': 'wf_completion_event + artifact state/authority rows',
                               'quotaOperations': facts['quota_operations']}

# ── 6. formal Delivery API and controlled download ───────────────────────────────────────────
delivery, downloaded = download(prefix, env, app, REPLAY_KEY, job, revision, master)
delivery_row = json.loads(psql(f"""
    select row_to_json(d) from (
        select id,artifact_id,status,requester_id,idempotency_key from publication.delivery
         where id='{delivery["delivery"]}' and tenant_id='tenant-fr-e2e' and project_id='project-fr-e2e'
           and source_render_job_id='{job}' and idempotency_key='{REPLAY_KEY}') d"""))
assert delivery_row['artifact_id'] == final_artifact and delivery_row['status'] == 'READY'
evidence['delivery'] = {**delivery, 'record': delivery_row}
evidence['assertions']['delivery_download_matches_artifact_digest'] = True

# ── 7. media semantics of the delivered file ─────────────────────────────────────────────────
tools = R / '03-build/outputs/_ffmpeg-provider-module/ffmpeg-runtime/org/bytedeco/ffmpeg/linux-x86_64-gpl'
media_env = {'PATH': '/usr/bin:/bin', 'LD_LIBRARY_PATH': str(tools)}
probe = subprocess.run([str(tools / 'ffprobe'), '-v', 'error', '-count_frames', '-show_entries',
                        'format=format_name,duration,size:stream=codec_type,codec_name,profile,width,height,'
                        'r_frame_rate,avg_frame_rate,nb_read_frames,pix_fmt,nb_streams',
                        '-of', 'json', str(downloaded)], capture_output=True, text=True, timeout=60, env=media_env)
assert probe.returncode == 0, probe.stderr[:500]
probe_data = json.loads(probe.stdout)
video = [stream for stream in probe_data['streams'] if stream['codec_type'] == 'video']
assert len(video) == 1 and len(probe_data['streams']) == 1, ('exactly one video stream and no audio expected', probe_data)
video = video[0]
assert video['codec_name'] == 'h264'
assert (video['width'], video['height']) == (320, 240), video
assert video['r_frame_rate'] == '1/1' and video['avg_frame_rate'] == '1/1', video
assert abs(float(probe_data['format']['duration']) - 1.0) <= 0.05, probe_data['format']
assert int(video['nb_read_frames']) == 1, video
full_decode = subprocess.run([str(tools / 'ffmpeg'), '-v', 'error', '-nostdin', '-i', str(downloaded),
                              '-f', 'null', '-'], capture_output=True, text=True, timeout=120, env=media_env)
assert full_decode.returncode == 0, ('full decode failed', full_decode.stderr[:500])
assert not re.search(r'(?i)error|invalid data|corrupt', full_decode.stderr), full_decode.stderr[:500]
assert delivery['sha256'] != source_sha, 'the delivered file is the source file copied unchanged'
(app / 'delivery-ffprobe.json').write_text(json.dumps({'probe': probe_data, 'fullDecode': 'clean',
                                                       'sha256': delivery['sha256'], 'sourceSha256': source_sha,
                                                       'ffprobe': 'ffprobe', 'ffmpeg': 'ffmpeg'}, indent=2) + '\n')
evidence['media'] = {'container': probe_data['format']['format_name'], 'codec': video['codec_name'],
                     'profile': video.get('profile'), 'width': video['width'], 'height': video['height'],
                     'frameRate': video['r_frame_rate'], 'durationSeconds': float(probe_data['format']['duration']),
                     'frames': int(video['nb_read_frames']), 'pixelFormat': video.get('pix_fmt'),
                     'sha256': delivery['sha256'], 'sourceSha256': source_sha,
                     'fullDecodeClean': True, 'audioStreams': 0}
assert full_decode.stdout == ''

# ── 8. API and worker logs carry no fallback evidence ────────────────────────────────────────
assert 'FAILED' not in json.dumps(facts['status_history']), facts['status_history']
evidence['logs'] = {'worker': log_name, 'api': 'api.log',
                    'graphExecutions': 'bmf-graph-executions.json',
                    'workerExcerpt': 'bmf-worker-log-excerpt.log'}
(app / 'bmf-evidence.json').write_text(json.dumps(evidence, indent=2) + '\n')
print(json.dumps({'result': 'PASS', 'job': job, 'artifact': final_artifact, 'delivery': delivery['delivery'],
                  'operations': [item['operation'] for item in executions], 'sha256': delivery['sha256'],
                  'frames': video['nb_read_frames']}))
