import { splitDraft } from './split-suggestion'
import { generatedProposalBasis, prepareProposalBasis } from './proposal-basis'
import sample from '../../../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json'
import { defaultVocabulary } from './editorial-vocabulary'
import { act, renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { CutFramePair } from '../../api/source-cut-candidates'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { batchConflicts, batchPlan, incompletePreview, savedLabelVersions, useEditSuggestionDraft, type StagedCutProposal } from './edit-suggestion-batch'
import { transitionPolicySchema, generateCutSuggestions } from './cut-suggestion-generation'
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
const report = generateCutSuggestions(pin, fixture, { schemaVersion: 'platform.shot-labels.v2', vocabulary: defaultVocabulary, ...pin,
  shots: edits.flatMap(trackId => [
    { trackId, clipId: trackId + '-out', label: 'INTERVIEW' },
    { trackId, clipId: trackId + '-in', label: 'GARDEN_WIDE' },
  ]) }, transitionPolicySchema.parse(sample.transitionPolicy))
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

const nextPair: CutFramePair = { ...pair, boundaryPts: '25', splitTimelineTime: '97/24',
  earlierBoundaryPts: '24', laterBoundaryPts: '26',
  before: pair.after, after: { ...pair.after, nativePts: '25', presentationTimestamp: '25/24' } }

const isSplit = (row: import('./edit-suggestion-batch').EditSuggestion) => row.kind === 'split'

function setup() {
  const hook = renderHook(({ scope }) => useEditSuggestionDraft(scope), { initialProps: { scope: 'a' } })
  act(() => hook.result.current.setTransitions({ suggestions: report.suggestions.suggestions, decisions: report.report.decisions,
    timeline: fixture, labelInput: { kind: 'saved', version: 1 },
    basis: generatedProposalBasis({ kind: 'saved', version: 1 }, null, transitionPolicySchema.parse(sample.transitionPolicy)) }))
  act(() => hook.result.current.stageSplit(clip, pair))
  return hook
}

describe('suggestion batch review', () => {
  it('hashes the reviewed coordinates exactly and ignores PNG bytes and command identity', async () => {
    const [initial, final, sameFinal] = await prepareProposalBasis([
      ...splitDraft(pair, clip, 'initial').proposalBasis,
      ...splitDraft(nextPair, clip, 'final').proposalBasis,
      ...splitDraft({ ...nextPair, before: { ...nextPair.before, png: 'different image bytes' } }, clip, 'another').proposalBasis,
    ])
    expect(initial.observationDigest).not.toEqual(final.observationDigest)
    expect(final).toEqual(sameFinal)
    expect(final.framePair).toEqual({
      format: 'cut-frame-pair.v1', artifactId: 'artifact', contentDigest: 'a'.repeat(64), streamId: 'stream',
      sourceStart: '0/1', sourceEnd: '2/1', playbackOrigin: '0/1', timeBase: '1/24',
      boundaryPts: '25', beforePts: '24', afterPts: '25',
    })
    expect(final.observationDigest).toBe('8162d53b6f9e1e3ee0788ca2da8fd83a3eefd74a6b632411b074adc25be77289')
  })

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
    const read = new AbortController()
    act(() => result.current.nudgeStarted(split.id, '25', read.signal))
    act(() => result.current.nudgeFinished(split.id, '25', nextPair, undefined, read.signal))
    expect(batchPlan([result.current.rows[2]]).steps[0]).toEqual({
      ...initial, parameters: { ...('parameters' in initial ? initial.parameters : {}), splitTimelineTime: '97/24' },
    })
    rerender({ scope: 'b' })
    rerender({ scope: 'a' })
    expect(result.current.rows).toEqual([])
    expect(result.current.included).toEqual([])
  })

  it('stages distinct current boundaries after a nudge without changing the reviewed row, right clip, or inclusion order', () => {
    const { result } = setup()
    const push = result.current.rows[1]
    const original = result.current.rows.filter(isSplit)[0]
    act(() => {
      result.current.include(original.id, true)
      result.current.include(push.id, true)
    })
    const read = new AbortController()
    act(() => result.current.nudgeStarted(original.id, '25', read.signal))
    act(() => result.current.nudgeFinished(original.id, '25', nextPair, undefined, read.signal))
    const reviewedVersion = result.current.version
    act(() => {
      result.current.stageSplit(clip, pair)
      result.current.stageSplit(clip, nextPair)
      result.current.stageSplit(clip, pair)
      result.current.stageSplit(clip, nextPair)
    })
    const [moved, restaged] = result.current.rows.filter(isSplit)
    expect([moved.pair.boundaryPts, restaged.pair.boundaryPts]).toEqual(['25', '24'])
    expect(moved.id).toBe(original.id)
    expect(moved.rightClipId).toBe(original.rightClipId)
    expect(restaged.id).not.toBe(original.id)
    expect(restaged.rightClipId).not.toBe(original.rightClipId)
    expect(result.current.included).toEqual([original.id, push.id])
    expect(result.current.version).toBe(reviewedVersion)
  })

  it('preserves split identity, batch order and selection when re-staging unchanged proposals', () => {
    const { result } = setup()
    const [first, second, split] = result.current.rows
    const [left, right]: StagedCutProposal[] = report.suggestions.suggestions.map((suggestion, i) => ({
      ...suggestion, evidenceSource: 'example · v1',
      basis: { source: 'TEMPLATE', labelOrigin: 'SAVED', savedLabelVersion: 1,
        template: { id: 'example', version: 1, digest: 'a'.repeat(64) } },
      step: { definitionId: 'timeline.transition.cross-dissolve.create', target: { clipId: suggestion.outgoingClipId },
        parameters: { duration: '1/2', transitionId: 'template-' + i, incomingClipId: suggestion.incomingClipId } },
    }))
    const read = new AbortController()
    act(() => result.current.nudgeStarted(split.id, '25', read.signal))
    act(() => result.current.nudgeFinished(split.id, '25', nextPair, undefined, read.signal))
    act(() => result.current.include(split.id, true))
    act(() => result.current.stageCutProposals([left, right]))
    const [,, nudged, a, b] = result.current.rows
    act(() => result.current.include(b.id, true))
    const { version, included } = result.current
    act(() => result.current.stageCutProposals([{ ...left }, { ...right }, { ...right }]))
    expect(result.current.version).toBe(version)
    expect(result.current.rows).toEqual([first, second, nudged, a, b])
    expect(result.current.included).toEqual(included)
    expect(batchPlan([nudged, b]).steps[0]).toMatchObject({ definitionId: 'timeline.clip.split',
      parameters: { splitTimelineTime: '97/24', rightClipId: isSplit(split) ? split.rightClipId : null } })
    expect(batchPlan([nudged, b]).proposalBasis).toEqual([
      splitDraft(nextPair, clip, 'independent-right-clip').proposalBasis[0], { ...right.basis, stepIndex: 1 },
    ])
    expect(batchPlan([b, nudged]).proposalBasis).toEqual([
      { ...right.basis, stepIndex: 0 }, { ...splitDraft(nextPair, clip, 'another-id').proposalBasis[0], stepIndex: 1 },
    ])
    expect(batchConflicts([a, first])).toEqual([{ rows: [a, first] }])
    expect(batchConflicts([a, nudged])).toEqual([{ rows: [a, nudged], clip: 'first-in' }])
    act(() => result.current.setTransitions(null))
    expect(result.current.rows).toEqual([nudged, a, b])
    expect(result.current.included).toEqual([split.id, b.id])
    act(() => result.current.stageCutProposals([{ ...right, basis: { ...right.basis, savedLabelVersion: 2 } }]))
    expect(result.current.included).toEqual([split.id])
    expect(savedLabelVersions(result.current.rows)).toEqual(new Set([1, 2]))
  })

  it('keeps the original boundary reserved during a read and rejects an occupied destination at completion', () => {
    const { result } = setup()
    const split = result.current.rows.filter(isSplit)[0]
    act(() => result.current.include(split.id, true))
    const read = new AbortController()
    act(() => result.current.nudgeStarted(split.id, '25', read.signal))
    act(() => {
      result.current.stageSplit(clip, pair)
      result.current.stageSplit(clip, nextPair)
    })
    const before = result.current.rows.filter(isSplit)
    act(() => result.current.nudgeFinished(split.id, '25', nextPair, undefined, read.signal))
    const after = result.current.rows.filter(isSplit)
    expect(after.map(row => [row.id, row.rightClipId, row.pair.boundaryPts]))
      .toEqual(before.map(row => [row.id, row.rightClipId, row.pair.boundaryPts]))
    expect(result.current.included).toEqual([split.id])
    expect(after[0].issue).toMatch(/97\/24 s .*25.*already staged/)
  })

  it('does not release a verified boundary on failure or let an old response finish a repeated nudge', () => {
    const { result } = setup()
    const split = result.current.rows.filter(isSplit)[0]
    const oldRead = new AbortController()
    const currentRead = new AbortController()
    act(() => result.current.nudgeStarted(split.id, '25', oldRead.signal))
    act(() => result.current.nudgeStarted(split.id, '25', currentRead.signal))
    const readingVersion = result.current.version
    act(() => result.current.nudgeFinished(split.id, '25', nextPair, undefined, oldRead.signal))
    expect(result.current.version).toBe(readingVersion)
    expect(result.current.rows.filter(isSplit)[0].pair.boundaryPts).toBe('24')
    act(() => result.current.nudgeFinished(split.id, '25', undefined, 'Frame unavailable', currentRead.signal))
    act(() => result.current.stageSplit(clip, pair))
    expect(result.current.rows.filter(isSplit)).toMatchObject([
      { id: split.id, rightClipId: split.rightClipId, pair: { boundaryPts: '24' }, issue: 'Frame unavailable' },
    ])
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
