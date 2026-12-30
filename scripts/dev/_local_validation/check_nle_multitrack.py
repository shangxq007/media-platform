"""Correlate browser delivery with the formal BMF-bound RenderJob and Temporal run."""
from binding_selection import binding_sql, verified_binding
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess

root = Path(os.environ['MEDIA_PLATFORM_VALIDATION_OUTPUT'])
app = Path((root / '07-runtime/current-apps.txt').read_text().strip())
output = root / '04-tests/nle-multitrack-browser'
browser = json.loads((output / 'multitrack-result.json').read_text())
assert browser['status'] == 'PASS'
job = browser['render']['jobId']
context = json.loads((root / '07-runtime/local-context.json').read_text())
run = json.loads((root / '07-runtime/run.json').read_text())
podman = json.loads((root / '07-runtime/podman-base.json').read_text())
environment = json.loads((root / '03-build/podman/environment.json').read_text())

def run_podman(args, data=None):
    return subprocess.run(podman + args, env=environment, input=data, text=True,
                          capture_output=True, check=True, timeout=60).stdout

psql = ['exec', '-i', '--user', 'postgres', context['container_id'], 'psql',
        '-XAt', '-v', 'ON_ERROR_STOP=1', '-U', 'mp_owner', '-d', context['database']]

def read_binding(job):
    sql = f"""
select json_build_object(
    'revision', (select timeline_revision_id from render.render_job where id = '{job}'),
    'binding', ({binding_sql(job)}),
    'execution', (select row_to_json(g) from
        (select plan_ref, plan_digest, graph_digest, final_artifact_id, final_task_id,
                task_attempt_id, task_generation, attempt_id, generation
        from render.render_graph_execution where job_id = '{job}') g),
    'master', (select row_to_json(a) from
        (select id, content_digest, byte_length from artifacts.artifact
        where render_job_id = '{job}' and artifact_kind = 'RENDER_MASTER') a)
);
"""
    fact = json.loads(run_podman(psql, sql))
    bound = fact['binding']
    restriction, plan, candidates, pins = verified_binding(bound, fact['execution'])
    fact['binding'] = dict(ref=bound['plan_ref'], planDigest=bound['plan_digest'],
                           graphDigest=bound['expected_etg_digest'], candidateDigest=bound['candidate_set_digest'])
    return fact, restriction, plan, candidates, pins


facts, restriction, plan, candidates, _ = read_binding(job)
assert facts['revision'] == browser['revisionId'] and restriction == 'bmf'
binding = facts['binding']
execution = facts['execution']
assert browser['render']['artifactId'] == execution['final_artifact_id'] == facts['master']['id']
assert browser['render']['sha256'] == facts['master']['content_digest'].split(':')[-1]
assert browser['render']['bytes'] == facts['master']['byte_length']
for operation in ('decode', 'audio-decode', 'multitrack-composite', 'encode-multitrack', 'TIMED_TRACK_INPUT'):
    assert operation in plan, operation
(output / 'physical-plan.txt').write_text(plan)
(output / 'binding-candidates.txt').write_text(candidates)

temporal = (root / '07-runtime/temporal-id').read_text().strip()
def completed_workflow(render_job_id):
    workflow_id = f'render:tenant-fr-e2e:{render_job_id}'
    workflow = json.loads(run_podman(['exec', temporal, 'temporal', '--address', '127.0.0.1:7233',
                                     '--namespace', f"f8-pg18-{run['id']}", 'workflow', 'describe',
                                     '--workflow-id', workflow_id, '--output', 'json']))
    assert workflow['workflowExecutionInfo']['status'] == 'WORKFLOW_EXECUTION_STATUS_COMPLETED'
    return workflow_id

workflow_id = completed_workflow(job)
worker = (app / 'worker.log').read_text()
assert 'FFMPEG_ARGV' in worker  # Explicit same-revision FFmpeg comparison.
assert 'bmf.cpu.v1' in worker and 'BMF_GRAPH_START multitrack-composite' in worker
facts.update(jobId=job, workflowId=workflow_id, temporal='COMPLETED', actualProvider='bmf.cpu.v1')
(output / 'bmf-formal-binding.json').write_text(json.dumps(facts, indent=2))
print(json.dumps({'jobId': job, 'finalArtifactId': facts['master']['id'],
                  'provider': facts['actualProvider'], 'graphDigest': binding['graphDigest']}))


auxiliary_deliveries = list(browser['partial']) + [
    browser['grayscale']['color'], browser['grayscale']['gray'],
    {**browser['embedded']['render'], 'renderJobId': browser['embedded']['render']['jobId'],
     'finalArtifactId': browser['embedded']['render']['artifactId'],
     'revisionId': browser['embedded']['revisionId'], 'path': str(output / 'embedded-output.mp4')},
]
auxiliary_deliveries.extend(browser['composition']['outputs'])
comparison = browser['composition']['providerComparison']
assert {row['provider'] for row in comparison['outputs']} == {'bmf','ffmpeg','preferred'}
assert all(row['revisionId'] == comparison['revision']['revisionId'] for row in comparison['outputs'])
auxiliary_deliveries.extend(comparison['outputs'])
auxiliary_deliveries.extend([browser['composition']['legalFfmpeg'], browser['composition']['rateConversion']])
auxiliary_facts = []
for delivered in auxiliary_deliveries:
    render_job_id = delivered['renderJobId']
    fact, restriction, plan, _, pins = read_binding(render_job_id)
    fingerprint = re.search(r'15:planFingerprint64:([0-9a-f]{64})', plan)
    assert fingerprint
    fact['logicalFingerprint'] = fingerprint[1]
    assert restriction == (None if delivered.get('policy', delivered.get('provider')) == 'preferred' else delivered.get('provider', 'bmf'))
    ffmpeg = delivered.get('provider') == 'ffmpeg'
    provider_id, version = ('ffmpeg.cpu.native-pull.v1', '1.3.0') if ffmpeg else ('bmf.cpu.v1', '1.2.0')
    assert (provider_id, version) in pins
    decisions = [json.JSONDecoder().raw_decode(line.split('RENDER_TASK_DECISION ', 1)[1])[0] for line in worker.splitlines()
                 if 'RENDER_TASK_DECISION ' in line]
    executed = [event for event in decisions if event['job'] == render_job_id and event['executed']
                and event['task'] == fact['execution']['final_task_id']]
    assert len(executed) == 1 and executed[0]['implementation'] == provider_id
    assert executed[0]['graphDigest'] == fact['binding']['graphDigest']
    fact['executedFinalTask'] = executed[0]
    assert fact['revision'] == delivered['revisionId']
    assert fact['execution']['task_attempt_id']
    assert fact['master']['id'] == fact['execution']['final_artifact_id'] == delivered['finalArtifactId']
    path = Path(delivered['path'])
    assert path.parent == output and path.suffix == '.mp4'
    sha256 = hashlib.sha256(path.read_bytes()).hexdigest()
    assert sha256 == fact['master']['content_digest'].split(':')[-1]
    assert 'p25a.physical-execution-plan.v3' in plan
    fact.update(jobId=render_job_id, workflowId=completed_workflow(render_job_id),
                temporal='COMPLETED', actualProvider=provider_id, providerVersion=version,
                deliveryId=delivered.get('deliveryId'), artifactSha256=sha256)
    auxiliary_facts.append(fact)
(output / 'bmf-auxiliary-formal-binding.json').write_text(json.dumps(auxiliary_facts, indent=2))

common_ids = {row['renderJobId'] for row in comparison['outputs']}
common = [row for row in auxiliary_facts if row['jobId'] in common_ids]
assert len(common) == 3 and len({row['logicalFingerprint'] for row in common}) == 1
