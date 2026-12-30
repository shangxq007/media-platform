"""Bind a synthetic render, graph, master and private download to the same revision."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request

PROJECT = 'project-fr-e2e'
REPLAY_KEY = 'bmf-r1-delivery'
OUTPUTS = {
    REPLAY_KEY: ('delivery-download.mp4', 'delivery-http.json'),
    'bmf-multi-delivery': ('scenario-delivery.mp4', 'delivery-http.json'),
    'batch-delivery': ('batch-delivery.mp4', 'batch-delivery.json'),
    'split-delivery': ('split-delivery.mp4', 'split-delivery.json'),
}


def completed_render(psql, job, revision, timeout):
    if not re.fullmatch(r'rj_[A-Za-z0-9-]+', job):
        raise ValueError('invalid render job')
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        status = psql(f"select status from render.render_job where id='{job}';")
        if status in ('COMPLETED', 'FAILED', 'CANCELLED'):
            break
        time.sleep(2)
    else:
        raise AssertionError('render timeout')
    assert status == 'COMPLETED', ('render did not complete', status, job)
    facts = json.loads(psql(f"""
    select json_build_object(
      'job',(select row_to_json(x) from (select id,status,timeline_snapshot_id,timeline_revision_id,profile,
         graph_preparation_stage from render.render_job where id='{job}'
         and tenant_id='tenant-fr-e2e' and project_id='{PROJECT}') x),
      'graph_execution',(select row_to_json(g) from (select plan_ref,plan_digest,graph_digest,
         attempt_id,generation,final_task_id,final_artifact_id,failure_code
         from render.render_graph_execution where job_id='{job}') g),
      'artifacts',(select json_agg(json_build_object('id',id,'kind',artifact_kind,'state',state,
         'digest',content_digest,'bytes',byte_length)) from artifacts.artifact where render_job_id='{job}'))
    """))
    record = facts['job']
    assert revision and record and record['id'] == job and record['status'] == 'COMPLETED'
    assert record['timeline_revision_id'] == revision, 'render revision mismatch'
    graph = facts['graph_execution']
    assert isinstance(graph, dict) and graph['final_artifact_id'], 'missing graph result'
    assert graph['failure_code'] is None, 'graph failed'
    masters = [v for v in facts['artifacts'] or [] if v['kind'] == 'RENDER_MASTER']
    assert len(masters) == 1, 'expected one committed master'
    master = masters[0]
    assert master['state'] == 'AVAILABLE' and master['id'] == graph['final_artifact_id'], 'wrong master'
    assert re.fullmatch('[0-9a-f]{64}', master['digest']) and master['bytes'] > 0
    return facts, master


def committed_chain(facts, executions, source, final):
    """Correlate equal-content stages by the winning attempt and its exact Artifact ID."""
    graph = facts['graph_execution']
    assert graph['failure_code'] is None and graph['final_artifact_id'] == graph['expected_artifact_id'] == final
    assert len(facts['artifacts']) == len(executions) == 3
    artifacts = {item['id']: item for item in facts['artifacts']}
    assert len(artifacts) == 3
    assert all(item['state'] == 'AVAILABLE' and re.fullmatch('[a-f0-9]{64}', item['digest'])
               for item in artifacts.values())
    by_op = {item['operation']: item for item in executions}
    assert set(by_op) == {'decode', 'composite', 'encode'}

    def index(key):
        rows = facts[key]
        result = {(row['task'], row['attempt'], row['generation']): row for row in rows}
        assert len(result) == len(rows) == 3
        return result

    completed = index('completions')
    assert completed.keys() == index('assignments').keys() == index('attempts').keys()
    assert all(row['state'] == 'SUCCEEDED' for row in facts['attempts'])
    assert set(artifacts) == {row['artifact'] for row in completed.values()}
    assert len({task for task, _, _ in completed}) == 3
    assert len({attempt for _, attempt, _ in completed}) == 3
    previous = source
    for op in ('decode', 'composite', 'encode'):
        item = by_op[op]
        assert item['inputArtifactId'] == previous['id'] and item['inputContentDigest'] == previous['digest']
        assert item['inputBytes'] == previous['bytes'] > 0
        key = item['taskId'], item['attemptId'], item['generation']
        assert key in completed
        current = artifacts[completed.pop(key)['artifact']]
        assert current['bytes'] == item['producedBytes'] == item['stagedBytes'] > 0
        assert current['digest'] == item['stagedDigest']
        if op == 'encode':
            assert current['kind'] == 'RENDER_MASTER' and current['id'] == final
            assert key == (graph['final_task_id'], graph['task_attempt_id'], graph['task_generation'])
        else:
            assert current['kind'] == 'DERIVED_MEDIA'
        previous = current
    return previous


def download(prefix, env, app, key, job, revision, master):
    video, receipt = OUTPUTS[key]
    subprocess.run(prefix + ['/usr/bin/python3', '-IB', __file__, key, job, revision, master['id']],
                   env=env, check=True, timeout=240)
    result = json.loads((app / receipt).read_text())
    path = app / video
    assert re.fullmatch(r'dlv_[0-9a-f]{32}', result['delivery'])
    assert result['status'] == 'READY' and result['downloadHttp'] == 200
    assert result['artifactId'] == master['id'] and result['sourceRenderJobId'] == job
    assert result['timelineRevisionId'] == revision
    assert result['bytes'] == master['bytes'] == path.stat().st_size
    with path.open('rb') as stream:
        assert result['sha256'] == master['digest'] == hashlib.file_digest(stream, 'sha256').hexdigest()
    return result, path


def fetch(key, job, revision, artifact):
    """Run inside the existing local namespace with private scratch as cwd."""
    video, receipt = OUTPUTS[key]
    binding = json.loads(Path('binding.json').read_text())
    if (Path(binding['scratch']) != Path.cwd()
            or binding['network_namespace'] != os.readlink('/proc/self/ns/net')):
        raise RuntimeError('private application binding required')
    base = 'http://127.0.0.1:18080/api/projects/' + PROJECT + '/deliveries'
    token = Path('token').read_text()

    result_headers = {}

    def call(path, data=None):
        headers = {'Authorization': 'Bearer ' + token}
        if data is not None:
            headers.update({'Content-Type': 'application/json', 'Idempotency-Key': key})
        request = urllib.request.Request(base + path, data, headers)
        try:
            with urllib.request.urlopen(request, timeout=120) as response:
                if path.endswith('/result') and key == REPLAY_KEY:
                    result_headers.update(contentType=response.headers.get('Content-Type'),
                                          contentDisposition=response.headers.get('Content-Disposition'))
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            with error:
                return error.code, error.read()

    body = json.dumps({'sourceRenderJobId': job, 'artifactId': artifact}).encode()
    deadline = time.monotonic() + 60
    while True:
        status, response = call('', body)
        if status == 201:
            break
        if key == REPLAY_KEY or status not in (403, 409) or time.monotonic() > deadline:
            raise AssertionError(('delivery rejected', status))
        time.sleep(2)
    delivery = json.loads(response)['deliveryId']
    assert re.fullmatch(r'dlv_[0-9a-f]{32}', delivery)
    if key == REPLAY_KEY:
        repeat, replay = call('', body)
        assert repeat == 200 and json.loads(replay)['deliveryId'] == delivery, 'delivery idempotency'
    deadline = time.monotonic() + 60
    while True:
        status, response = call('/' + delivery)
        assert status == 200, status
        view = json.loads(response)
        assert view['deliveryId'] == delivery and view['projectId'] == PROJECT
        assert view['sourceRenderJobId'] == job and view['timelineRevisionId'] == revision
        assert view['artifactId'] == artifact
        if view['status'] == 'READY':
            break
        if time.monotonic() > deadline:
            raise AssertionError('delivery not ready')
        time.sleep(1)
    status, content = call('/' + delivery + '/result')
    assert status == 200, status
    Path(video).write_bytes(content)
    result = dict(delivery=delivery, status=view['status'], artifactId=view['artifactId'],
                  sourceRenderJobId=job, timelineRevisionId=revision, downloadHttp=status,
                  sha256=hashlib.sha256(content).hexdigest(), bytes=len(content))
    if key == REPLAY_KEY:
        result.update(createHttp=201, repeatCreateHttp=repeat, resultPath=view['resultPath'],
                      runId=job, **result_headers)
    Path(receipt).write_text(json.dumps(result, indent=2))


if __name__ == '__main__':
    fetch(*sys.argv[1:])
