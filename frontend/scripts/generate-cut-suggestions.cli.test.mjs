import { readFile as readVocabularyFixture } from 'node:fs/promises'
const defaultVocabulary = JSON.parse(await readVocabularyFixture(new URL('../../timeline-module/src/main/resources/editorial-vocabularies/garden-expo.v1.json', import.meta.url)))
import assert from 'node:assert/strict'
import { fork, spawnSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { once } from 'node:events'
import { mkdtemp, mkdir, readFile, readdir, rm, stat, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { build } from 'esbuild'

const encode = value => JSON.stringify(value, null, 2) + '\n'
const fault = fileURLToPath(new URL('./fixtures/cut-suggestion-output-fault.mjs', import.meta.url))
const alternative = new URL('../../docs/examples/editorial-policies/direct-cut-emphasis.v1.json', import.meta.url)
const garden = new URL('../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json', import.meta.url)
const entry = fileURLToPath(new URL('./generate-cut-suggestions.mjs', import.meta.url))
const pin = { projectId: 'test-project', baseRevisionId: 'test-revision' }
const target = { trackId: 'picture', outgoingClipId: 'a', incomingClipId: 'b', cutTime: '3/1' }
const transition = { definitionId: 'video.cross-dissolve', duration: '1/2' }
const reason = 'The shot labels change from INTERVIEW to GARDEN_WIDE. A short dissolve eases the change of scale.'
const suggestion = { id: 'cut/picture/a/b', ...pin, baseContentHash: '', ...target, transition, reason }
const clip = (clipId, startTime, endTime) => ({
  clipId, sourceKind: 'MEDIA_STREAM', artifactId: 'asset', mediaStreamId: 'stream', contentDigest: '0'.repeat(64),
  startTime, endTime, trimStart: '0/1', trimEnd: '3/1',
  temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
})
const canonicalTimelineJson = JSON.stringify({
  schemaVersion: 'timeline-1.0', tracks: [{
    trackId: target.trackId, type: 'video', clips: [clip('a', '0/1', '3/1'), clip('b', '3/1', '6/1')],
  }],
})
const baseContentHash = createHash('sha256').update(canonicalTimelineJson).digest('base64')
suggestion.baseContentHash = baseContentHash
const suggestions = encode({ schemaVersion: 'platform.cut-suggestions.v1', suggestions: [suggestion] })
const report = encode({
  schemaVersion: 'platform.cut-suggestion-generation.v1', policy: { id: 'garden-expo-cuts', version: 1 }, ...pin, baseContentHash,
  decisions: [{ ...target, labels: { outgoing: 'INTERVIEW', incoming: 'GARDEN_WIDE' }, outcome: 'SUGGEST',
    code: 'INTERVIEW_TO_GARDEN_WIDE', reason, suggestionId: suggestion.id, transition }],
})

let root, cli
const content = (dir, name) => readFile(join(dir, name), 'utf8')
const files = async dir => (await readdir(dir)).sort()
const createDir = async name => {
  const dir = join(root, name)
  await mkdir(dir)
  return dir
}
const args = ({ suggested = 'suggestions.json', reported = 'report.json', labels = 'labels.json', policy = 'garden-policy.json' } = {}) =>
  [join(root, 'revision.json'), join(root, 'snapshot.json'), join(root, labels), suggested, reported, ...(policy ? [join(root, policy)] : [])]
function execute(cwd, { preload = false, env, ...output } = {}) {
  const call = spawnSync(process.execPath, [...(preload ? ['--import', fault] : []), cli, ...args(output)],
    { cwd, env: { ...process.env, ...env }, encoding: 'utf8', timeout: 10000 })
  assert.ifError(call.error)
  assert.equal(call.signal, null)
  return call
}

before(async () => {
  root = await mkdtemp(join(tmpdir(), 'cut-suggestion-cli-'))
  cli = join(root, 'generate-cut-suggestions.mjs')
  await build({ entryPoints: [entry], bundle: true, platform: 'node', format: 'esm', outfile: cli, logLevel: 'silent' })
  await writeFile(join(root, 'revision.json'), encode({
    productId: pin.projectId, revisionId: pin.baseRevisionId, timelineContentHash: baseContentHash,
  }))
  await writeFile(join(root, 'snapshot.json'), encode({ revisionId: pin.baseRevisionId, canonicalTimelineJson }))
  const labels = label => encode({
    schemaVersion: 'platform.shot-labels.v2', vocabulary: defaultVocabulary, ...pin, baseContentHash, shots: [
      { trackId: target.trackId, clipId: 'a', label }, { trackId: target.trackId, clipId: 'b', label: 'GARDEN_WIDE' },
    ],
  })
  await writeFile(join(root, 'garden-policy.json'), encode(JSON.parse(await readFile(garden, 'utf8')).transitionPolicy))
  await writeFile(join(root, 'alternative-policy.json'), await readFile(alternative))
  await writeFile(join(root, 'labels.json'), labels('INTERVIEW'))
  await writeFile(join(root, 'other-labels.json'), labels('OTHER'))
})
after(async () => { if (root) await rm(root, { recursive: true }) })

test('a collision on suggestions cannot replace it or create the report', async () => {
  const dir = await createDir('collision-on-suggestions')
  const prior = Buffer.from([0, 0xff, 10, 42])
  await writeFile(join(dir, 'suggestions.json'), prior)
  const result = execute(dir)
  assert.equal(result.status, 1)
  assert.match(result.stderr, /EEXIST:.*suggestions\.json/)
  assert.deepEqual(await files(dir), ['suggestions.json'])
  assert.deepEqual(await readFile(join(dir, 'suggestions.json')), prior)
})

test('a collision on report rolls back the reserved suggestions only', async () => {
  const dir = await createDir('collision-on-report')
  const prior = Buffer.from([0xff, 11, 0, 64])
  await writeFile(join(dir, 'report.json'), prior)
  const result = execute(dir)
  assert.equal(result.status, 1)
  assert.match(result.stderr, /EEXIST:.*report\.json/)
  assert.deepEqual(await files(dir), ['report.json'])
  assert.deepEqual(await readFile(join(dir, 'report.json')), prior)
})

for (const file of ['suggestions.json', 'report.json']) {
  test('a short write to ' + file + ' removes both owned outputs', async () => {
    const dir = await createDir('short-' + file)
    const prior = 'unrelated existing bytes\n'
    await writeFile(join(dir, 'keep.txt'), prior)
    const result = execute(dir, { preload: true, env: {
      TEST_OUTPUT_FAULT_PATH: file, TEST_OUTPUT_FAULT_MODE: 'short-write',
    } })
    assert.equal(result.status, 1)
    assert.match(result.stderr, /Injected short write after 19 bytes/)
    assert.match(result.stderr, /ENOSPC: injected write failure/)
    assert.deepEqual(await files(dir), ['keep.txt'])
    assert.equal(await content(dir, 'keep.txt'), prior)
  })
}

test('competing runs do not delete or mix a winner’s reserved outputs', { timeout: 12000 }, async ctx => {
  const dir = await createDir('concurrent')
  const winner = fork(cli, args(), {
    cwd: dir, execArgv: ['--import', fault], stdio: ['ignore', 'pipe', 'pipe', 'ipc'],
    env: { ...process.env, TEST_OUTPUT_FAULT_PATH: 'report.json', TEST_OUTPUT_FAULT_MODE: 'hold' },
  })
  let errors = ''
  winner.stderr.setEncoding('utf8')
  winner.stderr.on('data', x => { errors += x })
  const done = once(winner, 'close')
  ctx.after(async () => {
    if (winner.exitCode === null && winner.signalCode === null) winner.kill()
    await done
  })
  const [arrived] = await Promise.race([
    once(winner, 'message'), done.then(([code]) => assert.fail('Winner exited before reserving both names: ' + code + ' ' + errors)),
  ])
  assert.equal(arrived, 'writing')
  assert.equal(await content(dir, 'suggestions.json'), suggestions)
  assert.equal(await content(dir, 'report.json'), '')

  const same = execute(dir, { labels: 'other-labels.json' })
  assert.equal(same.status, 1)
  assert.match(same.stderr, /EEXIST:.*suggestions\.json/)
  const shared = execute(dir, { labels: 'other-labels.json', suggested: 'alternate.json' })
  assert.equal(shared.status, 1)
  assert.match(shared.stderr, /EEXIST:.*report\.json/)
  assert.deepEqual(await files(dir), ['report.json', 'suggestions.json'])
  assert.equal(await content(dir, 'suggestions.json'), suggestions)
  assert.equal(await content(dir, 'report.json'), '')

  winner.send('release')
  assert.deepEqual(await done, [0, null], errors)
  assert.deepEqual(await files(dir), ['report.json', 'suggestions.json'])
  assert.equal(await content(dir, 'suggestions.json'), suggestions)
  assert.equal(await content(dir, 'report.json'), report)
  for (const file of await files(dir)) assert.equal((await stat(join(dir, file))).mode & 0o777, 0o600)
})


test('the same pinned inputs distinguish no policy, garden policy, and an explicit alternative', async () => {
  for (const [policy, name] of [[null, 'none'], ['garden-policy.json', 'garden'], ['alternative-policy.json', 'alternative']]) {
    const dir = await createDir(name)
    const result = execute(dir, { policy })
    assert.equal(result.status, 0, result.stderr)
    if (name === 'garden') {
      assert.equal(await content(dir, 'suggestions.json'), suggestions)
      assert.equal(await content(dir, 'report.json'), report)
      continue
    }
    const alternativePolicy = JSON.parse(await readFile(alternative, 'utf8'))
    const rule = alternativePolicy.rules[0]
    const different = name === 'alternative'
    const expected = encode({ schemaVersion: 'platform.cut-suggestions.v1', suggestions: different
      ? [{ ...suggestion, transition: rule.transition, reason: rule.reason }] : [] })
    assert.equal(await content(dir, 'suggestions.json'), expected)
    const decision = different
      ? { outcome: 'SUGGEST', code: rule.code, reason: rule.reason, suggestionId: suggestion.id, transition: rule.transition }
      : { outcome: 'KEEP_HARD_CUT', code: 'NO_TRANSITION_POLICY', reason: 'Keep the hard cut because no transition policy was selected.' }
    assert.equal(await content(dir, 'report.json'), encode({
      schemaVersion: 'platform.cut-suggestion-generation.v1',
      policy: different ? { id: alternativePolicy.id, version: alternativePolicy.version } : null, ...pin, baseContentHash,
      decisions: [{ ...target, labels: { outgoing: 'INTERVIEW', incoming: 'GARDEN_WIDE' }, ...decision }],
    }))
  }
})
