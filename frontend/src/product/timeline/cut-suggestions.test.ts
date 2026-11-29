import { describe, expect, it } from 'vitest'
import { CUT_SUGGESTIONS_SCHEMA, locateCutSuggestion, readCutSuggestions, suggestionPinIssue } from './cut-suggestions'
import type { CanonicalHeadReference } from './gateways'
import { projectTimeline, sharedTransitionCuts } from './timeline-projection'

const pin = { projectId: 'project', revisionId: 'revision', contentHash: 'hash' } as CanonicalHeadReference
const cut = { id: 'chapter', projectId: pin.projectId, baseRevisionId: pin.revisionId, baseContentHash: pin.contentHash,
  trackId: 'track', outgoingClipId: 'left', incomingClipId: 'right', cutTime: '72/24', reason: 'Ease into the chapter.',
  transition: { definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' } }
const parse = (...suggestions: unknown[]) => readCutSuggestions({ schemaVersion: CUT_SUGGESTIONS_SCHEMA, suggestions })
const projection = projectTimeline({ schemaVersion: 'timeline-1.0', tracks: [{
  trackId: 'track', type: 'video', clips: ['left', 'right'].map((clipId, i) => ({
    clipId, sourceKind: 'MEDIA_STREAM', artifactId: 'asset', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64),
    startTime: i ? '3' : '0', endTime: i ? '5' : '3', trimStart: '0', trimEnd: i ? '2' : '3',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  })),
}] })
const cuts = sharedTransitionCuts(projection.tracks, 'VIDEO')
describe('platform cut suggestions', () => {
  it('normalizes the typed recipe and locates only the exact pinned track and clips', () => {
    const [suggestion] = parse(cut)
    expect(locateCutSuggestion(suggestion, pin, 'tenant', cuts, []).claim).toMatchObject({
      scope: { baseRevisionId: 'revision', baseContentHash: 'hash' },
      resolvedRole: { role: 'chapter', trackId: 'track', outgoingClipId: 'left', incomingClipId: 'right', cutTime: '3/1' },
      recipe: { duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' },
    })
    expect(suggestionPinIssue(suggestion, { ...pin, projectId: 'other' as CanonicalHeadReference['projectId'] })).toMatch(/another project/)
    expect(suggestionPinIssue(suggestion, { ...pin, contentHash: 'changed' as CanonicalHeadReference['contentHash'] })).toMatch(/different revision/)
  })
  it('reports missing and ambiguous cuts and forbids duplicated IDs or incomplete geometry', () => {
    const [suggestion] = parse(cut)
    expect(() => parse(cut, cut)).toThrow(/Ambiguous suggestion ID/)
    expect(() => parse({ ...cut, trackId: undefined })).toThrow(/Track ID for an unambiguous cut/)
    expect(() => locateCutSuggestion(suggestion, pin, 'tenant', [], [])).toThrow(/chapter.*Missing video cut/)
    expect(() => locateCutSuggestion(suggestion, pin, 'tenant', [...cuts, ...cuts], [])).toThrow(/chapter.*Ambiguous video cut/)
    expect(() => locateCutSuggestion(suggestion, { ...pin, revisionId: 'other' as CanonicalHeadReference['revisionId'] }, 'tenant', cuts, [])).toThrow(/different revision/)
  })
})
