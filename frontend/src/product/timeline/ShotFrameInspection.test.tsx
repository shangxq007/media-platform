import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { createHash, randomUUID, webcrypto } from 'node:crypto'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import * as api from '../../api/shot-representative-frame'
import { ShotLabelEditor } from './ShotLabelEditor'
import { shotLabelKey, type ShotLabel } from './shot-labels'
import { projectSnapshotJson } from './timeline-projection'

const pngSha256 = (base64: string) => createHash('sha256').update(Buffer.from(base64, 'base64')).digest('hex')
const frame = (pts: string) => ({ presentationTimestamp: pts, requestedSampleTime: '3/4', png: 'AA==' })
const pin = { projectId: 'project', baseRevisionId: 'r1', baseContentHash: 'saved' }
const key = (clipId: string) => shotLabelKey('main', clipId)
const timeline = projectSnapshotJson(JSON.stringify({ schemaVersion: 'timeline-1.0', tracks: [
  { trackId: 'main', type: 'video', clips: ['A', 'B'].map((clipId, i) => ({
    clipId, sourceKind: 'MEDIA_STREAM', mediaAssetId: 'asset', artifactId: 'asset', contentDigest: '0'.repeat(64),
    mediaStreamId: 'asset:s0', startTime: i + '/1', endTime: (i + 1) + '/1',
    trimStart: '1/2', trimEnd: '3/2',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  })) },
] }))

function setup() {
  const reads: { signal: AbortSignal; resolve: (v: api.ShotRepresentativeFrame) => void; reject: (error: unknown) => void }[] = []
  const read = vi.spyOn(api, 'readShotRepresentativeFrame').mockImplementation((_pin, _track, _clip, signal) =>
    new Promise((resolve, reject) => reads.push({ signal, resolve, reject })))
  const change = vi.fn()
  const labels = new Map<string, ShotLabel>([[key('A'), 'OTHER']])
  const editor = (scope = pin) => <ShotLabelEditor key={scope.baseRevisionId} pin={scope} timeline={timeline}
    labels={labels} disabled={false} onChange={change} onDownload={vi.fn()} />
  const view = render(editor())
  const select = (clip: string) => fireEvent.change(screen.getByLabelText('Shot label clip'), { target: { value: key(clip) } })
  return { reads, read, change, select, switchRevision: () => view.rerender(editor({ ...pin, baseRevisionId: 'r2' })) }
}

beforeEach(() => {
  vi.stubGlobal('crypto', { subtle: { digest: webcrypto.subtle.digest.bind(webcrypto.subtle) }, randomUUID })
})

afterEach(() => { cleanup(); vi.restoreAllMocks(); vi.unstubAllGlobals() })

function loadImage() {
  const image = screen.getByRole<HTMLImageElement>('img')
  Object.defineProperty(image, 'currentSrc', { configurable: true, get: () => image.src })
  fireEvent.load(image)
}

async function loadVerifiedImage() {
  loadImage()
  await screen.findByRole('button', { name: 'Analyze displayed frame' })
}

it('ignores an earlier A and a B error after A → B → A without changing the draft', async () => {
  const { reads, read, change, select } = setup()
  select('A'); select('B'); select('A')
  expect(read.mock.calls.map(([scope, track, clip]) => [scope, track, clip]))
    .toEqual([[pin, 'main', 'A'], [pin, 'main', 'B'], [pin, 'main', 'A']])
  expect(reads.map(row => row.signal.aborted)).toEqual([true, true, false])
  await act(async () => { reads[2].resolve(withEvidence('A')) })
  await loadVerifiedImage()
  await act(async () => {
    reads[0].resolve(frame('1/1'))
    reads[1].reject(Error('Outdated B'))
  })
  expect(screen.getByText('1/2 s')).toBeTruthy()
  expect(screen.getByText('3/4 s')).toBeTruthy()
  expect(screen.queryByText('1/1 s')).toBeNull()
  expect(screen.queryByRole('alert')).toBeNull()
  expect(screen.getByLabelText<HTMLSelectElement>('Shot label', { exact: true }).value).toBe('OTHER')
  expect(change).not.toHaveBeenCalled()
})

it('clears on revision change and shows a current failure without carrying image or time', async () => {
  const { reads, select, switchRevision } = setup()
  select('A')
  await act(async () => { reads[0].resolve(withEvidence('A')) })
  await loadVerifiedImage()
  select('B')
  expect(screen.queryByRole('img')).toBeNull()
  switchRevision()
  select('B')
  await act(async () => {
    reads[2].reject({ response: { status: 503, data: { code: 'SOURCE_UNAVAILABLE' } } })
    reads[1].resolve(frame('7/8'))
  })
  expect(screen.getByRole('alert').textContent).toContain('source version or video stream is unavailable')
  expect(screen.queryByRole('img')).toBeNull()
  expect(screen.queryByText('Displayed frame presentation timestamp')).toBeNull()
})

const withEvidence = (clipId: string, revisionId = 'r1') => {
  const f = frame('1/2')
  return { ...f, evidence: { projectId: 'project', revisionId, contentHash: 'saved', trackId: 'main', clipId,
    mediaAssetId: 'asset', artifactId: 'asset', sourceDigest: '0'.repeat(64), streamId: 'asset:s0',
    sourceStart: '1/2', sourceEnd: '3/2', requestedSampleTime: f.requestedSampleTime,
    presentationTimestamp: f.presentationTimestamp, nativePts: '24', timeBase: '1/48', pngSha256: pngSha256(f.png) } }
}
const button = (name: string) => screen.getByRole('button', { name })

it('keeps a human label while reviewing, distinguishes abstention from OTHER and applies a correction only on click', async () => {
  const { reads, change, select } = setup()
  const wire = vi.spyOn(api, 'suggestForFrame').mockImplementation(async (_pin, evidence, _verified, requestId) => ({
    requestId, evidence, model: 'fixture', modelDigest: 'sha256:' + '2'.repeat(64),
    outcome: 'INSUFFICIENT_EVIDENCE', label: null, reason: 'No visible subject.',
  }))
  select('A')
  await act(async () => reads[0].resolve(withEvidence('A')))
  await loadVerifiedImage()
  await act(async () => fireEvent.click(button('Analyze displayed frame')))
  expect(wire).toHaveBeenCalledTimes(1)
  expect(screen.getByText('Insufficient evidence')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Accept suggestion' })).toBeNull()
  expect(change).not.toHaveBeenCalled()
  fireEvent.change(screen.getByLabelText('Correct model suggestion'), { target: { value: 'GARDEN_WIDE' } })
  fireEvent.click(button('Apply correction'))
  expect(change).toHaveBeenCalledExactlyOnceWith(key('A'), 'GARDEN_WIDE')
})

it('retires a held model request across A → B → A and reports a current invalid observation', async () => {
  const { reads, change, select } = setup()
  const requests: { signal: AbortSignal; resolve: (r: api.ShotModelObservation) => void; reject: (err: unknown) => void }[] = []
  const wire = vi.spyOn(api, 'suggestForFrame').mockImplementation((_pin, _frame, _verified, _uuid, signal) =>
    new Promise((resolve, reject) => requests.push({ signal, resolve, reject })))
  select('A')
  const f = withEvidence('A')
  await act(async () => reads[0].resolve(f))
  await loadVerifiedImage()
  fireEvent.click(button('Analyze displayed frame'))
  select('B'); select('A')
  await act(async () => reads[2].resolve(f))
  await loadVerifiedImage()
  expect(requests[0].signal.aborted).toBe(true)
  await act(async () => requests[0].resolve({ requestId: wire.mock.calls[0][3], evidence: f.evidence,
    model: 'fixture', modelDigest: 'sha256:' + '2'.repeat(64), outcome: 'SUGGESTED',
    label: 'INTERVIEW', reason: 'An old observation.' }))
  expect(screen.queryByText('An old observation.')).toBeNull()
  fireEvent.click(button('Analyze displayed frame'))
  await act(async () => requests[1].reject({ response: { data: { code: 'INVALID_MODEL_OUTPUT' } } }))
  expect(screen.getByRole('alert').textContent).toMatch(/invalid observation/)
  expect(change).not.toHaveBeenCalled()
})

it('blocks a mismatched displayed PNG, preserves the draft and supplies the calculated digest after Retry', async () => {
  const { reads, change, select } = setup()
  const digest = vi.spyOn(crypto.subtle, 'digest')
  const wire = vi.spyOn(api, 'suggestForFrame').mockImplementation(async (_pin, evidence, _digest, requestId) => ({
    requestId, evidence, model: 'fixture', modelDigest: 'sha256:' + '2'.repeat(64),
    outcome: 'SUGGESTED', label: 'INTERVIEW', reason: 'An interview cue.',
  }))
  select('A')
  const correct = withEvidence('A')
  await act(async () => reads[0].resolve({ ...correct, png: 'AQ==' }))
  expect(screen.queryByRole('button', { name: 'Analyze displayed frame' })).toBeNull()
  expect(digest).not.toHaveBeenCalled()
  loadImage()
  expect((await screen.findByRole('alert')).textContent).toMatch(/displayed frame does not match/)
  expect(Array.from(digest.mock.calls[0][1] as Uint8Array)).toEqual([1])
  expect(wire).not.toHaveBeenCalled()
  expect(screen.queryByRole('img')).toBeNull()
  expect(screen.queryByRole('button', { name: 'Accept suggestion' })).toBeNull()
  expect(screen.getByLabelText<HTMLSelectElement>('Shot label', { exact: true }).value).toBe('OTHER')
  expect(change).not.toHaveBeenCalled()

  fireEvent.click(button('Retry frame'))
  expect(reads[0].signal.aborted).toBe(true)
  await act(async () => reads[1].resolve(correct))
  await loadVerifiedImage()
  await act(async () => fireEvent.click(button('Analyze displayed frame')))
  expect(Array.from(digest.mock.calls[1][1] as Uint8Array)).toEqual([0])
  expect(wire.mock.calls[0].slice(0, 3)).toEqual([pin, correct.evidence, pngSha256(correct.png)])
})

it('does not let an earlier A verification enable Analyze during the returned A read', async () => {
  const { reads, change, select } = setup()
  const held: ((hash: ArrayBuffer) => void)[] = []
  vi.spyOn(crypto.subtle, 'digest').mockImplementation(() => new Promise(resolve => held.push(resolve)))
  const hash = await webcrypto.subtle.digest('SHA-256', new Uint8Array([0]))
  select('A')
  await act(async () => reads[0].resolve(withEvidence('A')))
  loadImage()
  select('B')
  await act(async () => reads[1].resolve(withEvidence('B')))
  loadImage()
  select('A')
  await act(async () => reads[2].resolve(withEvidence('A')))
  loadImage()
  expect(held).toHaveLength(3)
  await act(async () => { held[0](hash); held[1](hash) })
  expect(screen.queryByRole('button', { name: 'Analyze displayed frame' })).toBeNull()
  expect(screen.getByText('Verifying representative frame…')).toBeTruthy()
  await act(async () => held[2](hash))
  expect((button('Analyze displayed frame') as HTMLButtonElement).disabled).toBe(false)
  expect(change).not.toHaveBeenCalled()
})


it('displays the loaded legacy frame and both times without hashing or enabling model review', async () => {
  const { reads, change, select } = setup()
  const digest = vi.spyOn(crypto.subtle, 'digest')
  const wire = vi.spyOn(api, 'suggestForFrame')
  select('A')
  const legacy = { png: 'AA==', requestedSampleTime: '1/24', presentationTimestamp: '1/8' }
  await act(async () => reads[0].resolve(legacy))
  expect(screen.queryByText('1/24 s')).toBeNull()
  loadImage()
  expect(screen.getByRole<HTMLImageElement>('img').getAttribute('src')).toBe('data:image/png;base64,' + legacy.png)
  expect(screen.getByText('1/24 s')).toBeTruthy()
  expect(screen.getByText('1/8 s')).toBeTruthy()
  expect(screen.queryByRole('region', { name: 'Local model suggestion' })).toBeNull()
  expect(screen.queryByRole('alert')).toBeNull()
  expect(screen.getByLabelText<HTMLSelectElement>('Shot label', { exact: true }).value).toBe('OTHER')
  expect(digest).not.toHaveBeenCalled()
  expect(wire).not.toHaveBeenCalled()
  expect(change).not.toHaveBeenCalled()
})

it('keeps a failed legacy image and a frame from another revision out of the browse state', async () => {
  const { reads, change, select } = setup()
  const digest = vi.spyOn(crypto.subtle, 'digest')
  select('A')
  await act(async () => reads[0].resolve(frame('1/2')))
  fireEvent.error(screen.getByRole('img'))
  expect(screen.getByRole('alert').textContent).toMatch(/could not be displayed/)
  expect(screen.queryByText('1/2 s')).toBeNull()
  fireEvent.click(button('Retry frame'))
  await act(async () => reads[1].resolve(withEvidence('A', 'r2')))
  loadImage()
  expect(screen.getByRole('alert').textContent).toMatch(/displayed frame does not match/)
  expect(screen.queryByRole('img')).toBeNull()
  expect(screen.queryByRole('region', { name: 'Local model suggestion' })).toBeNull()
  expect(digest).not.toHaveBeenCalled()
  expect(change).not.toHaveBeenCalled()
})
