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
