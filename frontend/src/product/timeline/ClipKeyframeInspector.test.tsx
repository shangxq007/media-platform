import { act, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { FormalRenderAPI } from '../../api/formal-render'
import { ClipKeyframeInspector } from './ClipKeyframeInspector'
import type { ConfirmedEditProps } from './ConfirmedClipEdit'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'
import { contentHash, projectId, revisionId, timelineId } from './types'
import { parseRational, type Rational } from './trim'

const t = (v: string) => parseRational(v)!
const clip: ProjectedClip = {
  clipId: 'clip-A', trackId: 'front', artifactId: 'a', mediaStreamId: 'a:s0', contentDigest: '1'.repeat(64),
  start: t('2'), end: t('4'), sourceStart: t('1'), sourceEnd: t('3'), rate: t('1'), direction: 'FORWARD',
  transform: { ...IDENTITY_VIDEO_TRANSFORM, opacity: 0.4 }, effect: IDENTITY_VIDEO_EFFECT,
}
const result = { batchDigest: 'a'.repeat(64), steps: [] }
function hold<T>() {
  let deliver!: (value: T) => void
  const promise = new Promise<T>(resolve => { deliver = resolve })
  return { promise, resolve: deliver }
}
const head = { projectId: projectId('project'), timelineId: timelineId('timeline'),
  revisionId: revisionId('r1'), contentHash: contentHash('A'.repeat(43) + '=') }
function fixture(initial: ProjectedClip = clip, start = '5/2', stillPhoto = false) {
  const props: ConfirmedEditProps = { head, tenant: 'tenant', disabled: false,
    access: { blocked: false, claim: () => true, canStart: () => true, release: () => {} },
    readback: async () => head, onAccepted: vi.fn() }
  let active = initial, playhead = t(start)
  const onPreview = vi.fn()
  const surface = () => <ClipKeyframeInspector {...props} stillPhoto={stillPhoto} clip={active} playhead={playhead} editingFps={24} onPreview={onPreview} />
  const view = render(surface())
  const panel = () => within(screen.getByRole('region', { name: 'Clip keyframe inspector' }))
  const press = (name: string | RegExp) => fireEvent.click(panel().getByRole('button', { name }))
  const edit = (label: string, value: string) => fireEvent.change(panel().getByLabelText(label), { target: { value } })
  const propose = () => vi.spyOn(FormalRenderAPI, 'previewBatch').mockResolvedValue(result)
  return { panel, press, edit, propose, seek(time: Rational) { playhead = time; view.rerender(surface()) },
    switchClip(next: ProjectedClip) { active = next; view.rerender(surface()) } }
}

afterEach(() => vi.restoreAllMocks())

describe('N54 unified clip keyframes', () => {
  it('preserves off-grid historical positions, builds exact paired keys, and rejects a delayed result after value edits', async () => {
    const f = fixture({ ...clip, positionKeys: [
      { time: t('61/30'), xMicros: -123456, yMicros: 50000 },
      { time: t('5/2'), xMicros: 200000, yMicros: 0 },
    ] }, '5/2')
    f.press('Select key at playhead')
    expect(f.panel().getByText(/Nothing was replaced/)).toBeTruthy()
    expect(f.panel().getByLabelText<HTMLInputElement>('Clip-local editing frame').value).toBe('12')
    f.edit('Key Y (%)', '2.75')
    const held = hold<typeof result>()
    const preview = f.propose().mockReturnValueOnce(held.promise)
    f.press('Preview position')
    f.edit('Key X (%)', '20.00001')
    f.edit('Key X (%)', '20')
    await act(async () => held.resolve(result))
    expect(f.panel().queryByRole('button', { name: 'Confirm position' })).toBeNull()
    f.press('Preview position')
    await f.panel().findByRole('button', { name: 'Confirm position' })
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.position.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { keys: [{ time: '61/30', xMicros: -123456, yMicros: 50000 },
        { time: '5/2', xMicros: 200000, yMicros: 27500 }] },
    }])
    f.press('Cancel position')
    expect(f.panel().queryByRole('button', { name: 'Confirm position' })).toBeNull()
  })

  it.each(['clip', 'property', 'value'])('discards a late opacity Preview across a %s round trip', async field => {
    const saved = { ...clip, opacityKeys: { firstTime: t('2'), firstValue: 0.4, lastTime: t('5/2'), lastValue: 0.3 } }
    const f = fixture(saved, '5/2')
    f.edit('Keyframe property', 'opacity')
    const editOpacity = () => { f.press('Select key at playhead'); f.edit('Key opacity (0–1)', '1') }
    editOpacity()
    const held = hold<typeof result>()
    const preview = f.propose().mockReturnValueOnce(held.promise)
    const commit = vi.spyOn(FormalRenderAPI, 'commitBatch')
    f.press('Preview opacity')
    if (field === 'clip') { f.switchClip({ ...clip, clipId: 'clip-B' }); f.switchClip(saved); editOpacity() }
    else if (field === 'property') { f.edit('Keyframe property', 'scale'); f.edit('Keyframe property', 'opacity'); editOpacity() }
    else { f.edit('Key opacity (0–1)', '0.5'); f.edit('Key opacity (0–1)', '1') }
    await act(async () => held.resolve(result))
    expect(f.panel().queryByRole('button', { name: 'Confirm opacity' })).toBeNull()
    expect(preview.mock.calls[0][3]?.aborted).toBe(true)
    expect(commit).not.toHaveBeenCalled()
    f.press('Preview opacity')
    await f.panel().findByRole('button', { name: 'Confirm opacity' })
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.opacity.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { firstTime: '2/1', firstValue: 0.4, lastTime: '5/2', lastValue: 1 },
    }])
    f.edit('Clip-local editing frame', '0')
    f.press('Move selected key')
    expect(f.panel().getByRole('alert').textContent).toContain('already has a key')
    expect(f.panel().queryByRole('button', { name: 'Confirm opacity' })).toBeNull()
  })

  it('adds at the exact playhead, moves on the local grid, and clears position only when the list is empty', async () => {
    const f = fixture({ ...clip, positionKeys: [{ time: t('2'), xMicros: 0, yMicros: 0 },
      { time: t('3'), xMicros: 100000, yMicros: 200000 }] })
    f.press('Add key at playhead')
    expect(f.panel().getByLabelText<HTMLInputElement>('Key X (%)').value).toBe('5')
    f.edit('Key X (%)', '6')
    f.edit('Clip-local editing frame', '18')
    f.press('Move selected key')
    expect(f.panel().getByRole('button', { name: /Key at 11\/4 s/, pressed: true })).toBeTruthy()
    const preview = f.propose()
    f.press('Preview position')
    await f.panel().findByRole('button', { name: 'Confirm position' })
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({
      parameters: { keys: [{ time: '2/1', xMicros: 0, yMicros: 0 },
        { time: '11/4', xMicros: 60000, yMicros: 100000 }, { time: '3/1', xMicros: 100000, yMicros: 200000 }] },
    })
    for (const time of [/Key at 11\/4 s/, /Key at 2\/1 s/, /Key at 3\/1 s/]) {
      f.press(time); f.press('Delete selected key')
      if (time.source === /Key at 2\/1 s/.source) expect(f.panel().getByRole<HTMLButtonElement>('button', { name: 'Preview position' }).disabled).toBe(false)
    }
    f.press('Preview position')
    await f.panel().findByRole('button', { name: 'Confirm position' })
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({ parameters: { keys: [] } })
    f.seek(t('4'))
    expect(f.panel().getByRole<HTMLButtonElement>('button', { name: 'Add key at playhead' }).disabled).toBe(true)
  })

  it('reviews a retained opacity key and an explicit empty channel with its authored fallback', async () => {
    const f = fixture({ ...clip, opacityKeys: { firstTime: t('2'), firstValue: .4, lastTime: t('5/2'), lastValue: .7 } })
    const preview = f.propose()
    f.edit('Keyframe property', 'opacity')
    f.press('Select key at playhead')
    f.press('Delete selected key')
    f.press('Preview opacity')
    await f.panel().findByRole('button', { name: 'Confirm opacity' })
    expect(preview.mock.lastCall?.[2].operations).toEqual([{ definitionId: 'timeline.clip.picture-channels.set',
      target: { clipId: 'clip-A' }, parameters: { channels: [{ property: 'OPACITY', keys: [{ time: '0/1', value: .4 }] }] } }])
    f.press('Clear all opacity keys')
    f.press('Preview opacity')
    await f.panel().findByText('Clear all Opacity keys and restore 0.4.')
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({ parameters: { channels: [{ property: 'OPACITY', keys: [] }] } })
    f.press('Discard keyframe draft')
    expect(f.panel().getByRole('button', { name: /Key at 5\/2 s/ })).toBeTruthy()
  })
})

describe('N59 photo interval easing', () => {
  it('binds an easing Preview to both ordered key times and leaves the adjacent interval untouched', async () => {
    const f = fixture({ ...clip, positionKeys: [
      { time: t('2'), xMicros: 700000, yMicros: 375000 },
      { time: t('5/2'), xMicros: 250000, yMicros: 300000 },
      { time: t('7/2'), xMicros: 450000, yMicros: 400000 },
    ] }, '5/2', true)
    const held = hold<typeof result>()
    const preview = f.propose().mockReturnValueOnce(held.promise)
    f.edit('Keyframe interval', '2/1 → 5/2')
    f.edit('Interval easing', 'SMOOTHSTEP')
    f.press('Preview position')
    expect(preview.mock.calls[0][2].operations[0]).toMatchObject({ parameters: {
      keys: [
        { time: '2/1', xMicros: 700000, yMicros: 375000, easing: 'SMOOTHSTEP' },
        { time: '5/2', xMicros: 250000, yMicros: 300000 },
        { time: '7/2', xMicros: 450000, yMicros: 400000 },
      ],
    } })
    f.edit('Keyframe interval', '5/2 → 7/2')
    expect(f.panel().getByLabelText<HTMLSelectElement>('Interval easing').value).toBe('LINEAR')
    await act(async () => held.resolve(result))
    expect(f.panel().queryByRole('button', { name: 'Confirm position' })).toBeNull()
    expect(preview.mock.calls[0][3]?.aborted).toBe(true)
    f.press('Preview position')
    const confirm = await f.panel().findByRole('button', { name: 'Confirm position' })
    const lines = within(f.panel().getByLabelText('Position preview')).getAllByText(/ · (Linear|Smoothstep) → /)
    expect(lines.map(line => line.textContent)).toEqual(['Position · 2/1 → 5/2 · Linear → Smoothstep'])
    expect(f.panel().getByText('2/1 s · X 70% · Y 37.5%', { selector: 'p' })).toBeTruthy()
    expect(f.panel().getByLabelText<HTMLSelectElement>('Keyframe interval').value).toBe('5/2 → 7/2')
    const sent = preview.mock.calls[1][2]
    expect(sent.operations).toEqual(preview.mock.calls[0][2].operations)
    expect([sent.baseRevisionId, sent.baseContentHash]).toEqual([head.revisionId, head.contentHash])
    const apply = vi.spyOn(FormalRenderAPI, 'commitBatch').mockResolvedValue({ revisionId: revisionId('r2'), contentHash: head.contentHash })
    fireEvent.click(confirm)
    await f.panel().findByText(/Position accepted at revision/)
    expect(apply.mock.calls[0].slice(0, 5)).toEqual(['tenant', head.projectId, sent, head.revisionId, result.batchDigest])
  })

  it('lists all proposed Scale interval changes in time order and omits a reverted draft', async () => {
    const f = fixture({ ...clip, end: t('6'), scaleKeys: [
      { time: t('2'), multiplierMicros: 1000000 },
      { time: t('4'), multiplierMicros: 1500000 },
      { time: t('11/2'), multiplierMicros: 1750000 },
    ] }, '4', true)
    const preview = f.propose()
    f.edit('Keyframe property', 'scale')
    const set = (interval: string, mode: string) => {
      f.edit('Keyframe interval', interval)
      f.edit('Interval easing', mode)
    }
    const show = async () => {
      f.press('Preview scale')
      const region = await f.panel().findByLabelText('Scale preview')
      return within(region).getAllByText(/Scale · .* · .* → /).map(line => line.textContent)
    }
    // Edit out of chronological order to prove the summary follows the operation.
    set('4/1 → 11/2', 'SMOOTHSTEP')
    set('2/1 → 4/1', 'SMOOTHSTEP')
    expect(await show()).toEqual([
      'Scale · 2/1 → 4/1 · Linear → Smoothstep', 'Scale · 4/1 → 11/2 · Linear → Smoothstep',
    ])
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.scale.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { keys: [{ time: '2/1', multiplierMicros: 1000000, easing: 'SMOOTHSTEP' },
        { time: '4/1', multiplierMicros: 1500000, easing: 'SMOOTHSTEP' }, { time: '11/2', multiplierMicros: 1750000 }] },
    }])
    set('2/1 → 4/1', 'LINEAR')
    expect(f.panel().queryByRole('button', { name: 'Confirm scale' })).toBeNull()
    expect(await show()).toEqual(['Scale · 4/1 → 11/2 · Linear → Smoothstep'])
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.scale.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { keys: [{ time: '2/1', multiplierMicros: 1000000 },
        { time: '4/1', multiplierMicros: 1500000, easing: 'SMOOTHSTEP' }, { time: '11/2', multiplierMicros: 1750000 }] },
    }])
  })

  it('describes omission in the operation as a change back to Linear only when saved Smoothstep', async () => {
    const f = fixture({ ...clip, positionKeys: [
      { time: t('2'), xMicros: 100000, yMicros: 0, easing: 'SMOOTHSTEP' },
      { time: t('5/2'), xMicros: 250000, yMicros: 0 },
      { time: t('7/2'), xMicros: 450000, yMicros: 0 },
    ] }, '5/2', true)
    const preview = f.propose()
    f.edit('Keyframe interval', '2/1 → 5/2')
    f.edit('Interval easing', 'LINEAR')
    f.press('Preview position')
    const region = await f.panel().findByLabelText('Position preview')
    const summaries = within(region).getAllByText(/Position · .* · .* → /)
    expect(summaries.map(p => p.textContent)).toEqual(['Position · 2/1 → 5/2 · Smoothstep → Linear'])
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({
      parameters: { keys: [{ time: '2/1', xMicros: 100000, yMicros: 0 },
        { time: '5/2', xMicros: 250000, yMicros: 0 }, { time: '7/2', xMicros: 450000, yMicros: 0 }] },
    })
    expect(JSON.stringify(preview.mock.lastCall?.[2].operations[0])).not.toContain('easing')
  })
})

describe('N59-F2 retiming summaries', () => {
  const scale = { ...clip, end: t('6'), scaleKeys: [
    { time: t('2'), multiplierMicros: 1000000, easing: 'SMOOTHSTEP' as const },
    { time: t('4'), multiplierMicros: 1500000 },
    { time: t('11/2'), multiplierMicros: 1750000 },
  ] }
  function move(f: ReturnType<typeof fixture>, from: RegExp, frame: string) {
    f.press(from)
    f.edit('Clip-local editing frame', frame)
    f.press('Move selected key')
  }
  async function summary(f: ReturnType<typeof fixture>, property: 'Position' | 'Scale') {
    f.press('Preview ' + property.toLowerCase())
    const region = await f.panel().findByLabelText(property + ' preview')
    return [...region.querySelectorAll('p')].map(p => p.textContent)
  }

  it.each([false, true])('reports the actual modes of retimed Scale intervals (change mode: %s)', async change => {
    const f = fixture(scale, '4', true)
    f.edit('Keyframe property', 'scale')
    move(f, /Key at 4\/1 s/, '54')
    f.edit('Keyframe interval', '2/1 → 17/4')
    if (change) f.edit('Interval easing', 'LINEAR')
    const preview = f.propose()
    expect(await summary(f, 'Scale')).toEqual([
      'clip-A · Scale', '2/1 s · 1×', '17/4 s · 1.5×', '11/2 s · 1.75×',
      'Scale · Key moved · 4/1 → 17/4 s',
      'Scale · 2/1 → 4/1 becomes 2/1 → 17/4 · ' + (change ? 'Smoothstep → Linear' : 'Smoothstep (unchanged)'),
      'Scale · 4/1 → 11/2 becomes 17/4 → 11/2 · Linear (unchanged)',
    ])
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.scale.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { keys: [
        { time: '2/1', multiplierMicros: 1000000, ...(change ? {} : { easing: 'SMOOTHSTEP' }) },
        { time: '17/4', multiplierMicros: 1500000 }, { time: '11/2', multiplierMicros: 1750000 },
      ] },
    }])
  })

  it('separates saved and proposed Position intervals for an ambiguous multi-key edit', async () => {
    const f = fixture({ ...clip, end: t('6'), positionKeys: [
      { time: t('2'), xMicros: 700000, yMicros: 375000, easing: 'SMOOTHSTEP' },
      { time: t('4'), xMicros: 250000, yMicros: 300000 },
      { time: t('11/2'), xMicros: 450000, yMicros: 400000, easing: 'SMOOTHSTEP' },
      { time: t('23/4'), xMicros: 500000, yMicros: 410000 },
    ] }, '4', true)
    move(f, /Key at 4\/1 s/, '54')
    move(f, /Key at 11\/2 s/, '78')
    const preview = f.propose()
    expect((await summary(f, 'Position')).slice(5)).toEqual([
      'Position · Saved interval 2/1 → 4/1 · Smoothstep',
      'Position · Saved interval 4/1 → 11/2 · Linear',
      'Position · Saved interval 11/2 → 23/4 · Smoothstep',
      'Position · Proposed interval 2/1 → 17/4 · Smoothstep',
      'Position · Proposed interval 17/4 → 21/4 · Linear',
      'Position · Proposed interval 21/4 → 23/4 · Smoothstep',
    ])
    expect(preview.mock.lastCall?.[2].operations).toEqual([{
      definitionId: 'timeline.clip.position.keyframes.set', target: { clipId: 'clip-A' },
      parameters: { keys: [
        { time: '2/1', xMicros: 700000, yMicros: 375000, easing: 'SMOOTHSTEP' },
        { time: '17/4', xMicros: 250000, yMicros: 300000 },
        { time: '21/4', xMicros: 450000, yMicros: 400000, easing: 'SMOOTHSTEP' },
        { time: '23/4', xMicros: 500000, yMicros: 410000 },
      ] },
    }])
  })

  it('does not match an interval by time alone when multiple moves reuse a timestamp', async () => {
    const f = fixture(scale, '4', true)
    f.edit('Keyframe property', 'scale')
    move(f, /Key at 4\/1 s/, '54')
    move(f, /Key at 11\/2 s/, '48')
    move(f, /Key at 17\/4 s/, '84')
    const preview = f.propose()
    expect((await summary(f, 'Scale')).slice(4)).toEqual([
      'Scale · Saved interval 2/1 → 4/1 · Smoothstep', 'Scale · Saved interval 4/1 → 11/2 · Linear',
      'Scale · Proposed interval 2/1 → 4/1 · Smoothstep', 'Scale · Proposed interval 4/1 → 11/2 · Linear',
    ])
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({ parameters: { keys: [
      { time: '2/1', multiplierMicros: 1000000, easing: 'SMOOTHSTEP' },
      { time: '4/1', multiplierMicros: 1750000 }, { time: '11/2', multiplierMicros: 1500000 },
    ] } })
  })

  it('does not call a delete and equal-value insert a move', async () => {
    const f = fixture({ ...scale, scaleKeys: scale.scaleKeys.map(key => ({ ...key, multiplierMicros: 1000000 })) }, '4', true)
    f.edit('Keyframe property', 'scale')
    f.press(/Key at 4\/1 s/)
    f.press('Delete selected key')
    f.seek(t('17/4'))
    f.press('Add key at playhead')
    const preview = f.propose()
    expect((await summary(f, 'Scale')).slice(4)).toEqual([
      'Scale · Delete key at 4/1 s',
      'Scale · Saved interval 2/1 → 4/1 · Smoothstep', 'Scale · Saved interval 4/1 → 11/2 · Linear',
      'Scale · Proposed interval 2/1 → 17/4 · Smoothstep', 'Scale · Proposed interval 17/4 → 11/2 · Linear',
    ])
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({ parameters: { keys: [
      { time: '2/1', multiplierMicros: 1000000, easing: 'SMOOTHSTEP' },
      { time: '17/4', multiplierMicros: 1000000 }, { time: '11/2', multiplierMicros: 1000000 },
    ] } })
  })
})

describe('locked scale input', () => {
  const controls = { x1: 100000, y1: 600000, x2: 250000, y2: 800000 }
  const saved: ProjectedClip = { ...clip, end: t('6'), pictureChannels: {
    SCALE_X: [{ time: t('1'), value: 1000000 }],
    SCALE_Y: [{ time: t('0'), value: 1000000, easing: 'HOLD' }, { time: t('2'), value: 3000000 }],
  } }
  const label = 'Horizontal scale (×)'
  function lock(f: ReturnType<typeof fixture>) {
    f.edit('Keyframe property','sx')
    f.press('Select key at playhead')
    f.press('Lock scale aspect')
    return f.panel().getByLabelText<HTMLInputElement>(label)
  }

  it('keeps a HOLD partner absent from clean and existing drafts across focus, Enter, cancellation and a late Preview', async () => {
    const f = fixture(saved,'3')
    const box = lock(f)
    fireEvent.focus(box)
    fireEvent.blur(box)
    fireEvent.keyDown(box,{ key: 'Enter' })
    f.edit(label,'1.000000')
    fireEvent.keyDown(box,{ key: 'Enter' })
    fireEvent.blur(box)
    expect(f.panel().queryByText(/Pending channels/)).toBeNull()
    f.edit('Keyframe property','rotation')
    f.press('Add key at playhead')
    f.edit('Unwrapped rotation (° clockwise)','8')
    const locked = lock(f)
    const held = hold<typeof result>()
    const preview = f.propose().mockReturnValueOnce(held.promise)
    f.press('Preview horizontal scale')
    fireEvent.focus(locked)
    f.edit(label,'1.5')
    expect(f.panel().getByRole<HTMLButtonElement>('button',{name:'Preview horizontal scale'}).disabled).toBe(true)
    fireEvent.keyDown(locked,{key:'Escape'})
    fireEvent.blur(locked)
    await act(async () => held.resolve(result))
    expect(preview.mock.calls[0][3]?.aborted).toBe(true)
    expect(f.panel().queryByRole('button',{name:'Confirm horizontal scale'})).toBeNull()
    f.press('Preview horizontal scale')
    await f.panel().findByRole('button',{name:'Confirm horizontal scale'})
    expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({parameters:{channels:[
      {property:'ROTATION',keys:[{time:'1/1',value:8000000}]},
    ]}})
    f.edit(label,'.')
    fireEvent.blur(locked)
    expect(f.panel().queryByRole('button',{name:'Confirm horizontal scale'})).toBeNull()
    f.edit('Keyframe property','rotation')
    expect(f.panel().getByText('Pending channels · Rotation')).toBeTruthy()
    f.switchClip({...clip,clipId:'other'})
    f.switchClip(saved)
    expect(f.panel().queryByText(/Pending channels/)).toBeNull()
  })

  it('reviews a split Bézier, preserves handles, and applies the sampled ratio once per committed value', async () => {
    const f = fixture({...saved,pictureChannels:{...saved.pictureChannels,SCALE_Y:[
      {time:t('0'),value:2000000,easing:'CUBIC_BEZIER',controls},{time:t('2'),value:2000000},
    ]}},'3')
    const box = lock(f)
    const preview=f.propose()
    for (const [text,x,y] of [['.5',500000,1000000],['1.25',1250000,2500000],['20',5000000,10000000]] as const) {
      f.edit(label,text)
      fireEvent.keyDown(box,{key:'Enter'})
      fireEvent.blur(box)
      f.press('Preview horizontal scale')
      await f.panel().findByRole('button',{name:'Confirm horizontal scale'})
      expect(preview.mock.lastCall?.[2].operations[0]).toMatchObject({parameters:{channels:[
        {property:'SCALE_X',keys:[{time:'1/1',value:x}]},
        {property:'SCALE_Y',keys:[{time:'0/1',value:2000000,easing:'CUBIC_BEZIER',controls},
          {time:'1/1',value:y,easing:'CUBIC_BEZIER',controls},{time:'2/1',value:2000000}]},
      ]}})
      expect(f.panel().getByText(/Vertical scale · Insert key at clip 1\/1 s · 2× →/)).toBeTruthy()
      expect(f.panel().getByText(/Vertical scale · Saved interval .*Cubic Bézier/)).toBeTruthy()
    }
  })

  it('rejects an overflowing partner atomically and reuses an existing key at capacity', async () => {
    const vertical = Array.from({length:16},(_,i)=>({time:t(i+'/16'),value:1200000}))
    const f=fixture({...saved,pictureChannels:{...saved.pictureChannels,SCALE_Y:vertical}},'3')
    const box=lock(f)
    f.edit(label,'1.2');fireEvent.blur(box)
    expect(f.panel().getByRole('alert').textContent).toContain('sixteen keys')
    expect(f.panel().queryByText(/Pending channels/)).toBeNull()
    fireEvent.keyDown(box,{key:'Escape'});fireEvent.blur(box)
    f.switchClip({...saved,clipId:'second',pictureChannels:{SCALE_X:[{time:t('1/2'),value:1000000}],SCALE_Y:vertical}})
    f.seek(t('5/2'))
    const second=lock(f)
    const preview=f.propose()
    f.edit(label,'0.4');fireEvent.blur(second)
    f.press('Preview horizontal scale')
    await f.panel().findByRole('button',{name:'Confirm horizontal scale'})
    const op=preview.mock.lastCall![2].operations[0]
    if(op.definitionId!=='timeline.clip.picture-channels.set')throw Error('Expected linked axes')
    expect(op.parameters.channels[1].keys).toHaveLength(16)
    expect(op.parameters.channels[1].keys[8]).toEqual({time:'1/2',value:480000})
  })
})
