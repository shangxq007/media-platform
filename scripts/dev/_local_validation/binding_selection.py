"""Read the persisted, UTF-8 byte-framed binding selection for formal runtime evidence."""
import base64
import hashlib
import re


def binding_sql(job):
    if not re.fullmatch(r'rj_[0-9a-f]{32}', job):
        raise ValueError('invalid render job')
    return f"""select json_build_object(
        'plan_ref',plan_ref,'plan_digest',plan_digest,'expected_etg_digest',expected_etg_digest,
        'candidate_set_digest',candidate_set_digest,'declarations_bytes',octet_length(declarations_json),
        'plan_bytes',octet_length(plan_json),'plan_sha256',encode(sha256(plan_json),'hex'),
        'candidates_bytes',octet_length(candidates_json),'candidates_sha256',encode(sha256(candidates_json),'hex'),
        'plan',convert_from(plan_json,'UTF8'),'candidates',convert_from(candidates_json,'UTF8'))
        from render.render_binding_inputs where tenant_id='tenant-fr-e2e' and render_job_id='{job}'"""


def frames(data):
    while data:
        length, delimiter, rest = data.partition(b":")
        assert delimiter and length.isdigit()
        size = int(length)
        assert str(size).encode() == length and len(rest) >= size
        yield rest[:size].decode()
        data = rest[size:]


def implementation(candidate):
    header, binding, pin, *metadata = frames(candidate)
    assert header == 'p25a.provider-candidate.v3' and binding == 'bindingPin'
    assert metadata[::2] == ['descriptor', 'executionContract', 'capabilityProfile', 'staticCompatibility']
    assert len(metadata) == 8
    tag, provider_key, provider, key, name, version_key, version, *profile = frames(pin.encode())
    contract, contract_version, reference, profile_ref, count, *capabilities = profile
    assert contract == 'contractVersion' and reference == 'profileReference' and contract_version and profile_ref
    assert count == str(len(capabilities)) and capabilities == sorted(capabilities)
    assert tag == 'ProviderBindingPin' and provider_key == 'providerId' and provider
    assert key == 'implementationId' and version_key == 'version' and name and version
    return name, version


def selection(text):
    header, field, policy, count, *entries = frames(text.encode())
    assert header == 'binding-selection-v1' and field == 'policy'
    tag = 'bmf-preferred-homogeneous-v1'
    prefix = str(len(tag)) + ':' + tag
    restriction = {prefix + '0': None, prefix + '13:bmf': 'bmf', prefix + '16:ffmpeg': 'ffmpeg'}[policy]
    assert entries and count == str(len(entries)) and entries == sorted(entries)
    candidates = []
    pins = set()
    for entry in entries:
        data = base64.b64decode(entry, validate=True)
        assert base64.b64encode(data).decode() == entry
        pins.add(implementation(data))
        candidates.append(data.decode())
    assert {'bmf.cpu.v1', 'ffmpeg.cpu.native-pull.v1'} <= {key for key, _ in pins}
    return restriction, "\n".join(candidates), pins


def verified_binding(bound, graph):
    """Compare the actual persisted bytes with the frozen reference before reporting selection."""
    assert bound['plan_ref'] and bound['plan_ref'] == graph['plan_ref']
    assert bound['plan_digest'] == graph['plan_digest']
    assert bound['expected_etg_digest'] == graph['graph_digest']
    assert re.fullmatch('[0-9a-f]{64}', graph['graph_digest'])
    for key, digest in [('plan', 'plan_digest'), ('candidates', 'candidate_set_digest')]:
        data = bound[key].encode()
        assert data and len(data) == bound[key + '_bytes']
        assert hashlib.sha256(data).hexdigest() == bound[key + '_sha256'] == bound[digest]
    restriction, candidates, pins = selection(bound.pop('candidates'))
    return restriction, bound.pop('plan'), candidates, pins
