import { describe, expect, it, vi } from 'vitest'
import { projectTimeline, sharedTransitionCuts } from './timeline-projection'
import { bindTransitionCut, planVideoTransitionBatch, readVideoTransitionRecipe, recipeFromSaved } from './transition-paste-plan'

const track = (trackId: string) => ({
  trackId, name: trackId, type: 'video',
  clips: [0, 1].map(index => ({
    clipId: trackId + (index ? '-in' : '-out'), sourceKind: 'MEDIA_STREAM',
    artifactId: 'asset', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64),
    startTime: index ? '3' : '0', endTime: index ? '5' : '3',
    trimStart: '0', trimEnd: index ? '2' : '3',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  })),
})
const raw = {
  schemaVersion: 'timeline-1.0',
  tracks: [track('one'), track('two')],
  transitions: [{
    transitionId: 'occupied', transitionDefinitionId: 'video.cross-dissolve', transitionDefinitionVersion: '1.0',
    outgoingClipId: 'two-out', incomingClipId: 'two-in', mediaType: 'VIDEO', duration: '1/1',
    alignment: 'START_AT_CUT', temporalPolicy: 'USE_SOURCE_HANDLES', parameters: { curve: 'LINEAR' },
  }],
}
const { tracks, transitions } = projectTimeline(raw)
const targets = sharedTransitionCuts(tracks, 'VIDEO').map(bindTransitionCut)
const recipe = readVideoTransitionRecipe({
  definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP',
})

describe('shared transition batch planning', () => {
  it('preserves explicit order, exact duration and the occupied identity, allocating only for the hard cut', () => {
    const allocate = vi.fn(() => 'new-id')
    const plan = planVideoTransitionBatch(tracks, transitions, recipe, [
      { ...targets[1], cutTime: '72/24' }, targets[0],
    ], allocate)
    expect(allocate).toHaveBeenCalledTimes(1)
    expect(plan).toEqual([
      { definitionId: 'timeline.transition.cross-dissolve.delete', target: { transitionId: 'occupied' } },
      { definitionId: 'timeline.transition.vertical-push.create', target: { clipId: 'two-out' },
        parameters: { transitionId: 'occupied', incomingClipId: 'two-in', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' } },
      { definitionId: 'timeline.transition.vertical-push.create', target: { clipId: 'one-out' },
        parameters: { transitionId: 'new-id', incomingClipId: 'one-in', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' } },
    ])
  })

  it('rejects incomplete, duplicate and mismatched cut bindings before allocating an ID', () => {
    const allocate = vi.fn(() => 'new-id')
    const plan = (...requested: typeof targets) => planVideoTransitionBatch(tracks, transitions, recipe, requested, allocate)
    expect(() => plan()).toThrow(/at least one/)
    expect(() => plan({ ...targets[0], trackId: '' })).toThrow(/bind a track/)
    expect(() => plan(targets[0], { ...targets[0], cutTime: '72/24' })).toThrow(/Ambiguous/)
    expect(() => plan(targets[0], { ...targets[1], trackId: 'one' })).toThrow(/Missing/)
    // This is strictly greater than three despite rounding to three as a binary64 value.
    expect(() => plan({ ...targets[0], cutTime: '27021597764222977/9007199254740992' })).toThrow(/Missing/)
    expect(allocate).not.toHaveBeenCalled()
    expect(() => planVideoTransitionBatch(tracks, [...transitions, ...transitions], recipe, [targets[1]], allocate))
      .toThrow(/Ambiguous saved transition/)
    expect(() => planVideoTransitionBatch(tracks, transitions, recipe, [targets[0]], () => 'occupied'))
      .toThrow(/unique/)
  })

  it('keeps saved linear easing and legacy wipe definitions distinct', () => {
    const saved = transitions[0]
    expect(recipeFromSaved(saved)).toEqual({ definitionId: 'video.cross-dissolve', duration: '1/1' })
    expect(recipeFromSaved({ ...saved, definitionId: 'video.wipe-left-to-right', wipeDirection: 'LEFT_TO_RIGHT' }))
      .toEqual({ definitionId: 'video.wipe-left-to-right', duration: '1/1' })
    expect(recipeFromSaved({ ...saved, definitionId: 'video.wipe-easing', wipeDirection: 'LEFT_TO_RIGHT', wipeCurve: 'LINEAR' }))
      .toEqual({ definitionId: 'video.wipe-easing', duration: '1/1', direction: 'LEFT_TO_RIGHT', curve: 'LINEAR' })
    expect(() => readVideoTransitionRecipe({ ...recipe, direction: 'LEFT' })).toThrow(/Unsupported/)
    expect(() => readVideoTransitionRecipe({ ...recipe, duration: '0/24' })).toThrow(/positive exact rational/)
  })
})
