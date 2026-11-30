/**
 * N57 editorial restoration for an isolated real editor. The harness provisions
 * the project and the two audio tracks. All clip, cue, motion and transition
 * authoring below uses the mounted editor and its normal confirmation controls.
 */
import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { readFileSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { visibleExport } from './n57-visible-export.mjs'

const equal = assert.deepEqual
const hash = (bytes, format = 'hex') => createHash('sha256').update(bytes).digest(format)
const assets = join(dirname(fileURLToPath(import.meta.url)), 'n57-assets')
const title = '花漾荔湾·方寸花里'
const venue = '第33届广州园林博览会荔湾分会场'
const cueName = 'title'
const sampleTimes = [
  ['before-title', 23], ['title-start', 24], ['title-slide', 27], ['title-rest', 30],
  ['crop-start', 132], ['fade', 141], ['title-last', 143], ['title-end', 144],
  ['hard-before', 167], ['photo-start', 168], ['photo-middle', 276],
  ['photo-end', 383], ['dissolve-start', 384], ['dissolve-mid', 390],
  ['dissolve-after', 396], ['close', 540],
]
const gcd = (a, b) => b ? gcd(b, a % b) : a
function exact(frame) {
  const n = gcd(frame, 24)
  return (frame / n) + '/' + (24 / n)
}

export async function runGardenFilm(ctx) {
  const { page, project, base, scope, headers, endpoint, url, outputRoot, addTrack, syncHead, waitRevision, cp, post } = ctx
  const path = name => join(outputRoot, name)
  const r = { status: 'RUNNING', project, chrome: page.context().browser().version(),
    editorial: { duration: '24/1', fps: 24, hardCut: '7/1', dissolveCut: '16/1', title, venue, media: [] },
    sources: {}, db: {}, snapshots: {}, http: {}, downloads: {}, frameCaptures: {} }
  const save = () => writeFileSync(path('n57-result.json'), JSON.stringify(r, null, 2) + '\n')
  const checkpoint = async name => { r.db[name] = await cp(name); save(); return r.db[name] }
  const unchanged = async (name, before) => equal(await checkpoint(name), r.db[before], name)
  async function increment(name, before, expectedHead) {
    const p = await checkpoint(name), q = r.db[before]
    equal([p.head, p.rows-q.rows, p.commands-q.commands], [expectedHead, 1, 1], name)
  }
  const wire = u => page.waitForResponse(e => e.url() === u && e.request().method() === 'POST')
  async function record(name, response, status, request = undefined) {
    const data = await response.json()
    r.http[name] = { status: response.status(), path: new URL(response.url()).pathname,
      body: request ?? response.request().postDataJSON(), ifMatch: (await response.request().allHeaders())['if-match'] ?? null, response: data }
    save()
    assert.equal(response.status(), status, name + ': ' + JSON.stringify(data))
    return data
  }
  const button = (region, name) => region.getByRole('button', { name, exact: true })
  const field = (region, name) => region.getByLabel(name, { exact: true })
  async function preview(region, name, tag) {
    const pending = wire(endpoint+'/preview')
    await button(region, 'Preview '+name).click()
    const response = await pending
    const data = await record(tag, response, 200)
    await button(region, 'Confirm '+name).waitFor()
    return { body: response.request().postDataJSON(), digest: data.batchDigest }
  }
  async function confirm(region, name, tag, plan) {
    const pending = wire(endpoint+'/apply')
    await button(region, 'Confirm '+name).click()
    const response = await pending
    equal(response.request().postDataJSON(), plan.body)
    equal(response.request().headers()['if-match'], '"'+plan.digest+'"')
    const data = await record(tag, response, 201)
    await waitRevision(data.newRevisionId)
    return data
  }
  async function capture(frame, name, id) {
    const input = field(page, 'Exact preview time (seconds)')
    if (!await input.isVisible()) await page.getByText('Precise seek', { exact: true }).click()
    const time = exact(frame)
    await input.fill(time)
    await button(page, 'Seek exact time').click()
    await page.locator('[data-preview-cursor="'+time+'"]').waitFor()
    // Give the backing media decoder time to return the seeked source frame.
    await page.waitForTimeout(230)
    const result = await field(page, 'Timeline preview canvas').evaluate(el => {
      const v = el.closest('[data-preview-revision]')
      return { png: el.toDataURL('image/png').split(',')[1], revision: v.dataset.previewRevision,
        cursor: v.dataset.previewCursor, activeCues: v.dataset.activeSubtitles, paused: v.dataset.previewStatus,
        width: el.width, height: el.height }
    })
    equal([result.revision, result.cursor], [id, time])
    assert(['READY', 'PAUSED'].includes(result.paused))
    const file = 'chrome-'+name+'.png'
    writeFileSync(path(file), Buffer.from(result.png, 'base64'))
    delete result.png
    r.frameCaptures[name] = { frame, ...result, file }
    save()
  }
  async function snapshot(name) {
    const revisionId = r.db[name].head
    const response = await page.request.get(base+'/api/render/projects/'+project+'/timeline/revisions/'+revisionId+'/snapshot', { headers })
    assert.equal(response.status(), 200)
    const data = await response.json()
    equal(data.revisionId, revisionId)
    const contentHash = hash(data.canonicalTimelineJson, 'base64')
    r.snapshots[name] = { revisionId, contentHash, document: JSON.parse(data.canonicalTimelineJson) }
    writeFileSync(path('canonical-'+name+'.json'), data.canonicalTimelineJson)
    save()
    return r.snapshots[name]
  }
  async function exportVideo(name, id, contentHash, from, to) {
    const { path: file, ...evidence } = await visibleExport(ctx, id, from, to, name, 24)
    const probe = JSON.parse(execFileSync('/usr/bin/ffprobe', ['-v', 'error', '-count_frames', '-show_entries',
      'stream=codec_name,width,height,avg_frame_rate,nb_read_frames,sample_rate,channels', '-of', 'json', file]))
    const frames = (to - from) * 24 / 1000
    const video = probe.streams.find(s => s.width)
    equal([video.width, video.height, video.avg_frame_rate, +video.nb_read_frames], [320, 240, '24/1', frames])
    const audio = probe.streams.find(s => s.channels)
    equal([audio.sample_rate, audio.channels], ['48000', 2])
    r.downloads[name] = { ...evidence, revision: id, contentHash, file: name+'.mp4', frames, probe }
    save()
  }

  await addTrack('AUDIO', 'voiceover', 'voiceover-track')
  await addTrack('AUDIO', 'music', 'music-track')
  const initial = await syncHead()
  await page.goto(url)
  await waitRevision(initial.revisionId)
  assert.equal(await field(page, 'Editing frame rate (fps)').inputValue(), '24')
  const placement = page.locator('section.ff-operation-panel').filter({
    has: page.getByRole('heading', { name: 'Add media clip', exact: true }),
  })
  save()
  const sources = page.getByRole('region', { name: 'Source media', exact: true })
  async function place(file, clip, track, start, end, sourceStart, sourceEnd) {
    const upload = wire(base+scope+'/source-media')
    await field(sources, 'Upload video, audio or JPEG (64 MiB maximum)').setInputFiles(join(assets, file))
    await button(sources, 'Upload source').click()
    const response = await upload
    assert.equal(response.status(), 201, await response.text())
    const pin = await response.json()
    const bytes = readFileSync(join(assets, file))
    equal(pin.contentDigest, hash(bytes))
    await sources.getByText(new RegExp('^Accepted '+file.replace('.', '\\.')+' as Source Artifact ')).waitFor()
    r.sources[file] = { ...pin, sha256: hash(bytes), byteLength: bytes.length, uploadHttp: response.status() }
    for (const [name, value] of [['Track ID', track], ['Clip ID', clip],
      ['Timeline start (exact rational)', start], ['Timeline end (exact rational)', end],
      ['Source start (exact rational)', sourceStart], ['Source end (exact rational)', sourceEnd]]) {
      await field(placement, name).fill(value)
    }
    if (file.endsWith('.jpg')) {
      const plan = await preview(placement, 'photo placement', clip+'-preview')
      await confirm(placement, 'photo placement', clip+'-apply', plan)
    } else {
      const api = base+scope+'/timeline-operations/add-media-clip'
      let pending = wire(api+'/preview')
      await button(placement, 'Preview operation').click()
      const plan = await record(clip+'-preview', await pending, 200)
      const region = placement.getByRole('region', { name: 'Server operation preview', exact: true })
      await region.getByRole('checkbox', { name: /I confirm this exact frozen draft/ }).check()
      pending = wire(api+'/apply')
      await button(region, 'Confirm and apply').click()
      const apply = await record(clip+'-apply', await pending, 201)
      equal(r.http[clip+'-apply'].body.expectedPlanDigest, plan.planDigest)
      await waitRevision(apply.newRevisionId)
    }
    r.editorial.media.push({ file, clip, track, start, end, sourceStart, sourceEnd })
    save()
  }
  await place('entrance.mp4', 'entrance', 'track-1', '0/1', '7/1', '1/1', '8/1')
  await place('planting.jpg', 'planting', 'track-1', '7/1', '16/1', '1/1', '10/1')
  await place('flowers.mp4', 'flowers', 'track-1', '16/1', '24/1', '1/1', '9/1')
  await place('narration.wav', 'narration', 'voiceover', '0/1', '24/1', '0/1', '24/1')
  await place('bed.wav', 'bed', 'music', '0/1', '24/1', '0/1', '24/1')

  await field(page, 'Clip').selectOption('planting')
  const framing = page.getByRole('region', { name: 'Still photo framing', exact: true })
  await button(framing, 'Inspect start framing').click()
  await field(framing, 'End focus X (%)').fill('65')
  await field(framing, 'End focus Y (%)').fill('64')
  await field(framing, 'End zoom (×)').fill('1.65')
  const framed = await preview(framing, 'photo framing', 'motion-preview')
  equal(framed.body.operations.map(s => s.parameters.keys.map(k => k.time)), [['7/1', '383/24'], ['7/1', '383/24']])
  await page.screenshot({ path: path('chrome-photo-framing.png') })
  await confirm(framing, 'photo framing', 'motion-apply', framed)

  const cut = page.getByRole('group', { name: 'Timeline trim', exact: true }).getByRole('button', { name: /: planting to flowers at 16\/1 s$/ })
  await cut.click()
  const inspector = page.locator('[data-cut-inspector]')
  equal(JSON.parse(await field(inspector, 'Shared video cut').inputValue()), ['track-1', 'planting', 'flowers'])
  await field(inspector, 'Video transition').selectOption('dissolve')
  await field(inspector, 'Transition duration (editing frames)').fill('12')
  const dissolution = await preview(inspector, 'dissolve', 'dissolve-preview')
  equal(dissolution.body.operations[0].parameters.duration, '1/2')
  await confirm(inspector, 'dissolve', 'dissolve-apply', dissolution)
  const clean = await checkpoint('no-text')
  const noText = await snapshot('no-text')
  for (const [name, frame] of sampleTimes.filter(([,frame]) => frame <= 144)) await capture(frame, 'background-'+name, clean.head)
  await exportVideo('background-reference', clean.head, noText.contentHash, 0, 7000)
  await unchanged('background-export', 'no-text')

  const subtitle = page.getByRole('region', { name: 'Subtitle edit', exact: true })
  const chooseCue = id => field(subtitle, 'Subtitle cue').selectOption(id)
  async function authorCue(text, font, start, end, size, pos, tag) {
    await chooseCue('')
    await field(subtitle, 'Subtitle text').fill(text)
    for (const [name, value] of [['Subtitle start (timeline seconds)', start], ['Subtitle end (timeline seconds)', end],
      ['Subtitle width (at 320 px)', '280'], ['Subtitle font size (at 320 px)', size]]) await field(subtitle, name).fill(value)
    await field(subtitle, 'Subtitle font').selectOption(font)
    await field(subtitle, 'Animate whole subtitle').check()
    for (const n of [1, 2]) {
      await field(subtitle, 'Subtitle key '+n+' X (%)').fill(pos[0])
      await field(subtitle, 'Subtitle key '+n+' Y (%)').fill(pos[1])
      await field(subtitle, 'Subtitle key '+n+' opacity (%)').fill('100')
    }
    const plan = await preview(subtitle, 'subtitle', tag+'-preview')
    await confirm(subtitle, 'subtitle', tag+'-apply', plan)
    return plan.body.operations[0].parameters.cueId
  }
  const titleId = await authorCue(title, 'noto-serif-sc-color-emoji-v1', '1/1', '6/1', '24', ['8', '65'], cueName)
  await authorCue(venue, 'noto-sc-color-emoji-v1', '11/8', '27/4', '15', ['8', '83'], 'venue')
  await chooseCue(titleId)
  await field(subtitle, 'Subtitle entrance').selectOption('SLIDE_UP')
  await field(subtitle, 'Entrance duration (editing frames)').fill('6')
  await field(subtitle, 'Subtitle exit').selectOption('FADE_OUT')
  await field(subtitle, 'Exit duration (editing frames)').fill('8')
  const aPlan = await preview(subtitle, 'subtitle', 'title-a-preview')
  const a = await confirm(subtitle, 'subtitle', 'title-a-apply', aPlan)
  await checkpoint('A')
  const aSaved = await snapshot('A')
  equal(aSaved.revisionId, a.newRevisionId)
  const titleEntry = d => d.textElements.find(t => t.id === titleId)
  const anim = titleEntry(aSaved.document).subtitleCue.animation
  equal([anim.entrance, anim.entranceDuration, anim.exit, anim.exitDuration], ['SLIDE_UP', '1/4', 'FADE_OUT', '1/3'])
  r.editorial.titleId = titleId
  r.editorial.titleStart = '1/1'
  r.editorial.titleEnd = '6/1'
  r.editorial.cropStart = '11/2'
  await page.reload()
  await waitRevision(a.newRevisionId)
  await unchanged('A-reopened', 'A')
  for (const [name, frame] of sampleTimes.filter(([,frame]) => frame <= 144)) await capture(frame, 'A-'+name, a.newRevisionId)
  await exportVideo('revision-a-full', a.newRevisionId, aSaved.contentHash, 0, 24000)
  await unchanged('A-export', 'A')

  const changeExit = async () => {
    await chooseCue(titleId)
    equal(await field(subtitle, 'Exit duration (editing frames)').inputValue(), '8')
    await field(subtitle, 'Exit duration (editing frames)').fill('16')
    equal(await field(subtitle, 'Exact exit duration').textContent(), '2/3 s')
  }
  await changeExit()
  await preview(subtitle, 'subtitle', 'B-preview-canceled')
  await unchanged('B-preview-canceled', 'A')
  await button(subtitle, 'Cancel subtitle').click()
  equal(await field(subtitle, 'Exit duration (editing frames)').inputValue(), '8')
  await unchanged('B-canceled', 'A')
  await changeExit()
  const bPlan = await preview(subtitle, 'subtitle', 'B-preview')
  await unchanged('B-preview', 'A')
  eqAnimationOnly(aPlan, bPlan)
  const b = await confirm(subtitle, 'subtitle', 'B-apply', bPlan)
  await increment('B', 'A', b.newRevisionId)
  const bSaved = await snapshot('B')
  const expectedB = structuredClone(aSaved.document)
  titleEntry(expectedB).subtitleCue.animation.exitDuration = '2/3'
  equal(bSaved.document, expectedB)
  const retry = await post('apply', bPlan.body, bPlan.digest)
  const replay = await retry.json()
  r.http['B-exact-retry'] = { status: retry.status(), response: replay, body: bPlan.body, ifMatch: '"'+bPlan.digest+'"' }
  equal([retry.status(), replay], [200, { ...b, replayed: true }])
  await unchanged('B-retry', 'B')
  for (const [name, frame] of sampleTimes) await capture(frame, 'B-'+name, b.newRevisionId)
  await capture(60, 'B-watch-title', b.newRevisionId)
  await page.getByLabel('Timeline preview canvas', { exact: true }).screenshot({ path: path('chrome-title-and-venue.png') })
  await exportVideo('revision-b-full', b.newRevisionId, bSaved.contentHash, 0, 24000)
  await exportVideo('revision-b-crop', b.newRevisionId, bSaved.contentHash, 5500, 7500)
  await unchanged('B-export', 'B')
  await page.reload()
  await waitRevision(b.newRevisionId)
  await unchanged('B-reopened', 'B')
  for (const [label, name, previous, expected] of [['Undo', 'undo', 'B', aSaved], ['Redo', 'redo', 'undo', bSaved]]) {
    const pending = wire(endpoint+'/apply')
    await button(page, label+' subtitle animation').click()
    const receipt = await record(name, await pending, 201)
    await waitRevision(receipt.newRevisionId)
    await increment(name, previous, receipt.newRevisionId)
    const saved = await snapshot(name)
    equal([saved.contentHash, saved.document], [expected.contentHash, expected.document])
  }
  r.status = 'PASS'
  save()
}

function eqAnimationOnly(aPlan, bPlan) {
  const expected = structuredClone(aPlan.body.operations)
  expected[0].parameters.animation.exitDuration = '2/3'
  equal(bPlan.body.operations, expected, 'the controlled edit must change only title exit duration')
}
