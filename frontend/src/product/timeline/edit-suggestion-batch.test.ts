import { act, renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { CutFramePair } from '../../api/source-cut-candidates'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { batchConflicts, batchPlan, incompletePreview, useEditSuggestionDraft } from './edit-suggestion-batch'
import { generateCutSuggestions } from './cut-suggestion-generation'
import { projectTimeline } from './timeline-projection'

const pin = { projectId: 'garden', baseRevisionId: 'revision', baseContentHash: 'hash' }
const rawClip = (clipId: string, startTime: string, endTime: string, trimEnd: string) => ({
  clipId, sourceKind: 'MEDIA_STREAM', mediaAssetId: 'asset', artifactId: 'artifact', mediaStreamId: 'stream',
  contentDigest: 'a'.repeat(64), startTime, endTime, trimStart: '0', trimEnd,
  temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
})
const edits = ['first', 'second']
const fixture = projectTimeline({ schemaVersion: 'timeline-1.0', transitions: [],
  tracks: edits.map(trackId => ({ trackId, name: trackId, type: 'video',
    clips: [rawClip(trackId + '-out', '0', '3', '3'), rawClip(trackId + '-in', '3', '5', '2')] })),
})
const report = generateCutSuggestions(pin, fixture, { schemaVersion: 'platform.shot-labels.v1', ...pin,
  shots: edits.flatMap(trackId => [
    { trackId, clipId: trackId + '-out', label: 'INTERVIEW' },
    { trackId, clipId: trackId + '-in', label: 'GARDEN_WIDE' },
  ]) })
const clip = fixture.clips.find(row => row.clipId === 'first-in')!
const pair: CutFramePair = {
  evidence: { pin: { projectId: 'garden', revisionId: 'revision', contentHash: 'hash',
    trackId: 'first', clipId: 'first-in' }, mediaAssetId: 'asset', artifactId: 'artifact',
  sourceDigest: 'a'.repeat(64), streamId: 'stream', sourceStart: '0/1', sourceEnd: '2/1',
  playbackOrigin: '0/1', timeBase: '1/24' },
  boundaryPts: '24', splitTimelineTime: '4/1', earlierBoundaryPts: '23', laterBoundaryPts: '25',
  before: { nativePts: '23', presentationTimestamp: '23/24', png: 'fixture' },
  after: { nativePts: '24', presentationTimestamp: '1/1', png: 'fixture' },
}

function setup() {
  const hook = renderHook(({ scope }) => useEditSuggestionDraft(scope), { initialProps: { scope: 'a' } })
  act(() => hook.result.current.setTransitions({ suggestions: report.suggestions.suggestions, decisions: report.report.decisions,
    timeline: fixture, labelInput: { kind: 'saved', version: 1 } }))
  act(() => hook.result.current.stageSplit(clip, pair))
  return hook
}

describe('suggestion batch review', () => {
  it('stages without including, separates same-time tracks, and identifies only overlapping split targets', () => {
    const { result } = setup()
    const [first, second, split] = result.current.rows
    expect(result.current.included).toEqual([])
    expect(first.id).not.toBe(second.id)
    expect(batchConflicts([first, second])).toEqual([])
    expect(batchConflicts([second, split])).toEqual([])
    expect(batchConflicts([first, split])).toEqual([{ rows: [first, split], clip: 'first-in' }])
    act(() => result.current.include(second.id, true))
    act(() => result.current.include(first.id, true))
    expect(result.current.included).toEqual([second.id, first.id])
  })

  it('retires A → B → A and keeps the same right clip identity through a verified nudge', () => {
    const { result, rerender } = setup()
    const split = result.current.rows[2]
    act(() => result.current.include(split.id, true))
    const first = result.current.version
    act(() => result.current.include(split.id, false))
    act(() => result.current.include(split.id, true))
    expect(result.current.version).toBeGreaterThan(first)
    const initial = batchPlan([split]).steps[0]
    act(() => result.current.nudgeStarted(split.id, '25'))
    const nudged = { ...pair, boundaryPts: '25', splitTimelineTime: '97/24',
      before: pair.after, after: { ...pair.after, nativePts: '25', presentationTimestamp: '25/24' } }
    act(() => result.current.nudgeFinished(split.id, '25', nudged))
    expect(batchPlan([result.current.rows[2]]).steps[0]).toEqual({
      ...initial, parameters: { ...('parameters' in initial ? initial.parameters : {}), splitTimelineTime: '97/24' },
    })
    rerender({ scope: 'b' })
    rerender({ scope: 'a' })
    expect(result.current.rows).toEqual([])
    expect(result.current.included).toEqual([])
  })

  it('rejects mismatched scope, incomplete, reordered, and no-op Preview receipts', () => {
    const { result } = setup()
    const plan = batchPlan([result.current.rows[2], result.current.rows[1]])
    const body: SemanticBatch = { batchId: 'b', baseRevisionId: 'revision', baseContentHash: 'hash', operations: plan.steps }
    const receipt = { batchDigest: '0'.repeat(64), batchId: body.batchId, baseRevisionId: body.baseRevisionId,
      baseContentHash: body.baseContentHash, noOp: false,
      steps: plan.steps.map((step, index) => ({ index, definitionId: step.definitionId, changes: [] })),
      outcomes: plan.steps.map((_, index) => ({ index, status: 'APPLIED' as const })) }
    expect(incompletePreview(body, receipt, plan.owners)).toBeUndefined()
    expect(incompletePreview(body, { ...receipt, batchId: 'old' }, plan.owners)).toContain('exact')
    expect(incompletePreview(body, { ...receipt, steps: receipt.steps.slice(0, 1) }, plan.owners)).toContain('every')
    expect(incompletePreview(body, { ...receipt, steps: [...receipt.steps].reverse() }, plan.owners)).toContain('Split · first')
    expect(incompletePreview(body, { ...receipt, outcomes: [{ index: 0, status: 'NO_OP' }, receipt.outcomes[1]] }, plan.owners))
      .toContain('Split · first')
  })
})
