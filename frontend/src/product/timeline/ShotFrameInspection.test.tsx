import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import * as api from '../../api/shot-representative-frame'
import { ShotLabelEditor } from './ShotLabelEditor'
import { shotLabelKey, type ShotLabel } from './shot-labels'
import { projectSnapshotJson } from './timeline-projection'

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

afterEach(() => { cleanup(); vi.restoreAllMocks() })

it('ignores an earlier A and a B error after A → B → A without changing the draft', async () => {
  const { reads, read, change, select } = setup()
  select('A'); select('B'); select('A')
  expect(read.mock.calls.map(([scope, track, clip]) => [scope, track, clip]))
    .toEqual([[pin, 'main', 'A'], [pin, 'main', 'B'], [pin, 'main', 'A']])
  expect(reads.map(row => row.signal.aborted)).toEqual([true, true, false])
  await act(async () => { reads[2].resolve(frame('1/2')) })
  fireEvent.load(screen.getByRole('img', { name: 'Representative source frame for A' }))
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
  await act(async () => { reads[0].resolve(frame('1/2')) })
  fireEvent.load(screen.getByRole('img'))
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
    presentationTimestamp: f.presentationTimestamp, nativePts: '24', timeBase: '1/48', pngSha256: '1'.repeat(64) } }
}
const button = (name: string) => screen.getByRole('button', { name, exact: true })

it('keeps a human label while reviewing, distinguishes abstention from OTHER and applies a correction only on click', async () => {
  const { reads, change, select } = setup()
  const wire = vi.spyOn(api, 'suggestForFrame').mockImplementation(async (_pin, evidence, requestId) => ({
    requestId, evidence, model: 'fixture', modelDigest: 'sha256:' + '2'.repeat(64),
    outcome: 'INSUFFICIENT_EVIDENCE', label: null, reason: 'No visible subject.',
  }))
  select('A')
  await act(async () => reads[0].resolve(withEvidence('A')))
  fireEvent.load(screen.getByRole('img'))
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
  const wire = vi.spyOn(api, 'suggestForFrame').mockImplementation((_pin, _frame, _uuid, signal) =>
    new Promise((resolve, reject) => requests.push({ signal, resolve, reject })))
  select('A')
  const f = withEvidence('A')
  await act(async () => reads[0].resolve(f))
  fireEvent.load(screen.getByRole('img'))
  fireEvent.click(button('Analyze displayed frame'))
  select('B'); select('A')
  await act(async () => reads[2].resolve(f))
  fireEvent.load(screen.getByRole('img'))
  expect(requests[0].signal.aborted).toBe(true)
  await act(async () => requests[0].resolve({ requestId: wire.mock.calls[0][2], evidence: f.evidence,
    model: 'fixture', modelDigest: 'sha256:' + '2'.repeat(64), outcome: 'SUGGESTED',
    label: 'INTERVIEW', reason: 'An old observation.' }))
  expect(screen.queryByText('An old observation.')).toBeNull()
  fireEvent.click(button('Analyze displayed frame'))
  await act(async () => requests[1].reject({ response: { data: { code: 'INVALID_MODEL_OUTPUT' } } }))
  expect(screen.getByRole('alert').textContent).toMatch(/invalid observation/)
  expect(change).not.toHaveBeenCalled()
})
