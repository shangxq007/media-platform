import sample from '../../../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json'
import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { projectShotLabels } from '../../api/project-shot-labels'
import { CutSuggestionReview } from './CutSuggestionReview'
import { contentHash, projectId, revisionId } from './types'
import { shotLabelKey, shotLabelsPacket, type ShotLabel } from './shot-labels'
import { projectSnapshotJson, type TimelineProjection } from './timeline-projection'
import * as frames from '../../api/shot-representative-frame'
import { transitionPolicySchema, generateCutSuggestions } from './cut-suggestion-generation'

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
    mediaStreamId: 'video-0', startTime: i + '/1', endTime: (i === 2 ? 4 : i + 1) + '/1', trimStart: '0/1', trimEnd: i === 2 ? '2/1' : '1/1',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  })) }],
}))
const head = { projectId: projectId('project'), revisionId: revisionId('r1'), contentHash: contentHash('A'.repeat(43) + '=') }
const pin = { projectId: head.projectId, baseRevisionId: head.revisionId, baseContentHash: head.contentHash }

function openPanel(snapshot = timeline, saved = new Map<string, ShotLabel>([[key('interview'), 'INTERVIEW'], [key('inset'), 'OTHER']]), explicitPolicy = true) {
  vi.spyOn(projectShotLabels, 'sources').mockResolvedValue([])
  vi.spyOn(projectShotLabels, 'load').mockResolvedValue({ version: 1, document: shotLabelsPacket(pin, snapshot, saved) })
  const onClear = vi.fn()
  const onLocate = vi.fn()
  render(<CutSuggestionReview head={head} timeline={snapshot} disabled={false} snapshotRejected={false}
    onReloadSnapshot={vi.fn()} onLocate={onLocate} onClear={onClear} />)
  fireEvent.click(button('Review cut suggestions'))
  if (explicitPolicy) {
    fireEvent.change(screen.getByLabelText('Transition policy JSON'), { target: { value: JSON.stringify(sample.transitionPolicy) } })
    fireEvent.click(button('Use transition policy'))
  }
  return { onClear, onLocate }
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


const labeled = () => new Map<string, ShotLabel>([
  [key('interview'), 'INTERVIEW'], [key('garden'), 'GARDEN_WIDE'], [key('inset'), 'OTHER'],
])
const mainDecision = 'Inspect decision · video · interview → garden at 1/1 s'
const nextDecision = 'Inspect decision · video · garden → inset at 2/1 s'
const evidencePanel = () => within(screen.getByRole('region', { name: 'Cut decision evidence' }))

it('opens only the selected decision and explains the actual saved labels and dissolve', async () => {
  const reads = vi.spyOn(frames, 'readShotRepresentativeFrame')
  const { onClear: clearPreview } = openPanel(timeline, labeled())
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  fireEvent.click(button('Generate cut suggestions'))
  expect(reads).not.toHaveBeenCalled()
  fireEvent.click(button(mainDecision))
  expect(evidencePanel().getByText('Saved shot labels · version 1')).toBeTruthy()
  expect(evidencePanel().getByText('1/1 s')).toBeTruthy()
  expect(evidencePanel().getByText('video.cross-dissolve · 1/2 s')).toBeTruthy()
  expect(evidencePanel().getByText('Label used · INTERVIEW')).toBeTruthy()
  expect(evidencePanel().getByText('Label used · GARDEN_WIDE')).toBeTruthy()
  expect(reads.mock.calls.map(([, track, clip]) => [track, clip])).toEqual([['video', 'interview'], ['video', 'garden']])

  const original = reads.mock.calls.map(([, , , signal]) => signal)
  clearPreview.mockClear()
  fireEvent.click(button(nextDecision))
  expect(clearPreview).toHaveBeenCalledTimes(1)
  expect(original.every(signal => signal.aborted)).toBe(true)
  expect(screen.queryByRole('button', { name: 'Locate cut' })).toBeNull()
  expect(evidencePanel().getByText('Label used · OTHER')).toBeTruthy()
})

it('shows the matched subtitle and exact range, then keeps a cleared label in a fresh draft decision', async () => {
  const snapshot: TimelineProjection = { ...timeline, subtitles: [
    { cueId: 'q1', start: '1/2', end: '9/8', text: 'Welcome to the garden expo.', width: 100, fontSize: 20, keys: [] },
  ] }
  openPanel(snapshot, labeled())
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  select('interview')
  fireEvent.click(button('Generate cut suggestions'))
  fireEvent.click(button(mainDecision))
  const evidence = evidencePanel()
  expect(evidence.getByText('SUBTITLE_SPANS_CUT')).toBeTruthy()
  expect(evidence.getByText('Welcome to the garden expo.')).toBeTruthy()
  expect(evidence.getByText('q1 · [1/2, 9/8) s')).toBeTruthy()
  expect(evidence.getByText('Keep hard cut')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Locate cut' })).toBeNull()

  clear()
  expect(screen.queryByRole('region', { name: 'Cut decision evidence' })).toBeNull()
  fireEvent.click(button('Generate cut suggestions'))
  fireEvent.click(button(mainDecision))
  expect(evidencePanel().getByText('MISSING_SHOT_LABEL')).toBeTruthy()
  expect(evidencePanel().getByText('Label used · Unlabeled')).toBeTruthy()
  expect(evidencePanel().getByText('Unsaved shot label draft')).toBeTruthy()
  expect(value()).toBe('')
})

it('marks a decision generated from imported inputs even if the saved labels match', async () => {
  openPanel(timeline, labeled())
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  const file = { text: async () => JSON.stringify(shotLabelsPacket(pin, timeline, labeled())) }
  fireEvent.change(screen.getByLabelText('Shot labels file'), { target: { files: [file] } })
  fireEvent.click(button('Generate cut suggestions'))
  await screen.findByRole('button', { name: mainDecision })
  fireEvent.click(button(mainDecision))
  expect(evidencePanel().getByText('Imported shot labels')).toBeTruthy()
})


const withChapter = () => labeled().set(key('inset'), 'CHAPTER_OPENING')
const suggestionControl = () => screen.getByRole<HTMLSelectElement>('combobox', { name: 'Suggestion' })
const chooseSuggestion = (id: string) => fireEvent.change(suggestionControl(), { target: { value: id } })

it('keeps the inspected evidence and Locate on the same pinned suggestion across the dropdown and decision controls', async () => {
  const { onLocate, onClear } = openPanel(timeline, withChapter())
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  fireEvent.click(button('Generate cut suggestions'))
  fireEvent.click(button(mainDecision))
  expect(suggestionControl().value).toBe('cut/video/interview/garden')
  expect(evidencePanel().getByText('1/1 s')).toBeTruthy()

  onClear.mockClear()
  chooseSuggestion('cut/video/garden/inset')
  expect(onClear).toHaveBeenCalledTimes(1)
  expect(suggestionControl().value).toBe('cut/video/garden/inset')
  expect(evidencePanel().getByText('2/1 s')).toBeTruthy()
  expect(evidencePanel().getByText('Label used · CHAPTER_OPENING')).toBeTruthy()
  expect(evidencePanel().queryByText('Label used · INTERVIEW')).toBeNull()
  fireEvent.click(button('Locate cut'))
  expect(onLocate).toHaveBeenLastCalledWith(expect.objectContaining({
    ...pin, id: 'cut/video/garden/inset', trackId: track, outgoingClipId: 'garden', incomingClipId: 'inset', cutTime: '2/1',
  }), expect.objectContaining({ source: 'GENERATED', labelOrigin: 'SAVED', savedLabelVersion: 1 }))

  chooseSuggestion('cut/video/interview/garden')
  expect(evidencePanel().getByText('1/1 s')).toBeTruthy()
  fireEvent.click(button(nextDecision))
  expect(suggestionControl().value).toBe('cut/video/garden/inset')
  chooseSuggestion('')
  expect(screen.queryByRole('region', { name: 'Cut decision evidence' })).toBeNull()
  expect(screen.queryByRole('button', { name: 'Locate cut' })).toBeNull()
})

it('clears prior evidence for a standalone packet even when the imported suggestion has the same ID', async () => {
  const { onLocate } = openPanel(timeline, withChapter())
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  fireEvent.click(button('Generate cut suggestions'))
  fireEvent.click(button(mainDecision))
  expect(evidencePanel().getByText('Saved shot labels · version 1')).toBeTruthy()

  const { suggestions } = generateCutSuggestions(pin, timeline, shotLabelsPacket(pin, timeline, withChapter()), transitionPolicySchema.parse(sample.transitionPolicy))
  fireEvent.change(screen.getByLabelText('Cut suggestions JSON'), { target: { value: JSON.stringify(suggestions) } })
  fireEvent.click(button('Load suggestions'))
  chooseSuggestion('cut/video/garden/inset')
  expect(screen.queryByRole('region', { name: 'Cut decision evidence' })).toBeNull()
  fireEvent.click(button('Locate cut'))
  expect(onLocate).toHaveBeenLastCalledWith(suggestions.suggestions[1],
    expect.objectContaining({ source: 'IMPORTED_PACKET', labelOrigin: 'UNKNOWN', observation: JSON.stringify(suggestions) }))
})


it('only proposes transitions after an explicit policy and returns to empty suggestions after clearing', async () => {
  openPanel(timeline, labeled(), false)
  fireEvent.click(button('Load saved shot labels'))
  await screen.findByText('Loaded saved shot labels.')
  const generate = () => fireEvent.click(button('Generate cut suggestions'))
  generate()
  expect(screen.getByText('No transition policy selected. No transitions were proposed.')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Locate cut' })).toBeNull()
  fireEvent.change(screen.getByLabelText('Transition policy JSON'), { target: { value: JSON.stringify(sample.transitionPolicy) } })
  fireEvent.click(button('Use transition policy'))
  generate()
  expect(screen.getByRole('button', { name: 'Locate cut' })).toBeTruthy()
  fireEvent.click(button('Clear transition policy'))
  expect(screen.queryByRole('region', { name: 'Generated cut decisions' })).toBeNull()
  generate()
  expect(screen.getByText('No transition policy selected. No transitions were proposed.')).toBeTruthy()
  expect(screen.queryByRole('button', { name: 'Locate cut' })).toBeNull()
})
