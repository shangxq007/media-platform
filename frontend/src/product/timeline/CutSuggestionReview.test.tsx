import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { projectShotLabels } from '../../api/project-shot-labels'
import { CutSuggestionReview } from './CutSuggestionReview'
import { contentHash, projectId, revisionId } from './types'
import { shotLabelKey, shotLabelsPacket, type ShotLabel } from './shot-labels'
import { projectSnapshotJson } from './timeline-projection'

vi.mock('../../api/shot-representative-frame', () => ({
  readShotRepresentativeFrame: () => new Promise(() => {}),
  shotFrameFailure: () => 'Frame unavailable',
}))

const track = 'video'
const key = (clipId: string) => shotLabelKey(track, clipId)
const timeline = projectSnapshotJson(JSON.stringify({
  schemaVersion: 'timeline-1.0',
  tracks: [{ trackId: track, type: 'video', clips: ['interview', 'garden', 'inset'].map((clipId, i) => ({
    clipId, sourceKind: 'MEDIA_STREAM', mediaAssetId: clipId, artifactId: clipId, contentDigest: '0'.repeat(64),
    mediaStreamId: 'video-0', startTime: i + '/1', endTime: (i + 1) + '/1', trimStart: '0/1', trimEnd: '1/1',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  })) }],
}))
const head = { projectId: projectId('project'), revisionId: revisionId('r1'), contentHash: contentHash('A'.repeat(43) + '=') }
const pin = { projectId: head.projectId, baseRevisionId: head.revisionId, baseContentHash: head.contentHash }

function openPanel() {
  vi.spyOn(projectShotLabels, 'sources').mockResolvedValue([])
  vi.spyOn(projectShotLabels, 'load').mockResolvedValue({
    version: 1, document: shotLabelsPacket(pin, timeline,
      new Map<string, ShotLabel>([[key('interview'), 'INTERVIEW'], [key('inset'), 'OTHER']])),
  })
  render(<CutSuggestionReview head={head} timeline={timeline} disabled={false} snapshotRejected={false}
    onReloadSnapshot={vi.fn()} onLocate={vi.fn()} onClear={vi.fn()} />)
  fireEvent.click(button('Review cut suggestions'))
}

const button = (name: string) => screen.getByRole<HTMLButtonElement>('button', { name })
const value = () => screen.getByLabelText<HTMLSelectElement>('Shot label', { exact: true }).value
function select(clipId: string) {
  fireEvent.change(screen.getByLabelText('Shot label clip', { exact: true }), { target: { value: key(clipId) } })
}
function assign(label: ShotLabel) {
  fireEvent.change(screen.getByLabelText('Shot label', { exact: true }), { target: { value: label } })
}
function clear() { fireEvent.click(button('Clear shot label')) }
async function reuse() {
  fireEvent.click(button('Reuse saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
}

afterEach(() => { cleanup(); vi.restoreAllMocks() })

describe('first shot-label load when opening reuse', () => {
  it('merges an explicit clear and assignment while loading an untouched saved shot', async () => {
    openPanel()
    select('interview'); assign('OTHER'); clear()
    select('garden'); assign('GARDEN_WIDE')

    await reuse()

    select('interview'); expect(value()).toBe('')
    select('garden'); expect(value()).toBe('GARDEN_WIDE')
    select('inset'); expect(value()).toBe('OTHER')
  })

  it('lets a later assignment supersede a clear of the same shot', async () => {
    openPanel()
    select('interview'); assign('OTHER'); clear(); assign('GARDEN_WIDE')

    await reuse()

    expect(value()).toBe('GARDEN_WIDE')
  })

  it('can discard a clear-only draft even before the saved baseline is loaded', async () => {
    openPanel()
    select('interview'); assign('OTHER'); clear()
    expect(button('Discard shot label draft').disabled).toBe(false)
    fireEvent.click(button('Discard shot label draft'))

    await reuse()

    expect(value()).toBe('INTERVIEW')
  })
})
