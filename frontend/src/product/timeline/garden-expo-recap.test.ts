import { act, renderHook } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { gardenExpoRecap, planGardenExpoRecap, runGardenExpoRecap } from './garden-expo-recap'
import { batchPlan, useEditSuggestionDraft } from './edit-suggestion-batch'
import { projectTimeline } from './timeline-projection'
import { shotLabelKey } from './shot-labels'

const pin = { projectId: 'p', baseRevisionId: 'r', baseContentHash: 'h' }
const raw = (id: string, start: number) => ({
  clipId: id, startTime: String(start), endTime: String(start + 3), trimStart: '0', trimEnd: '3',
  contentDigest: 'a'.repeat(64), sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream',
  temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
})
const fixture = (prefix = '', start = 0, extra = false) => projectTimeline({
  schemaVersion: 'timeline-1.0', tracks: [
    { trackId: 'main', type: 'video', clips: ['i', 'g', 'c'].map((id, i) => raw(prefix + id, start + i * 3)) },
    ...(extra ? [{ trackId: 'inset', type: 'video', clips: [raw('inset-i', 0)] }] : []),
  ], transitions: [],
})
const saved = (prefix = '', chapter = true, alternate = false, version = 1) => ({
  version, document: { schemaVersion: 'platform.shot-labels.v1', ...pin, shots: [
    { trackId: 'main', clipId: prefix + 'i', label: 'INTERVIEW' },
    { trackId: 'main', clipId: prefix + 'g', label: 'GARDEN_WIDE' },
    ...(chapter ? [{ trackId: 'main', clipId: prefix + 'c', label: 'CHAPTER_OPENING' }] : []),
    ...(alternate ? [{ trackId: 'inset', clipId: 'inset-i', label: 'INTERVIEW' }] : []),
  ] },
})

describe('Garden Expo recap', () => {
  it('uses unchanged template roles on relocated and renamed shots with exact times', () => {
    expect(gardenExpoRecap.version).toBe(1)
    const run = planGardenExpoRecap('t', pin, fixture('shifted-', 2), saved('shifted-'))
    expect(run.basis).toMatchObject({ ...pin, labelVersion: 1 })
    expect(run.suggestions.map(s => [s.outgoingClipId, s.incomingClipId, s.cutTime, s.transition])).toEqual([
      ['shifted-i', 'shifted-g', '5/1', { definitionId: 'video.cross-dissolve', duration: '1/2' }],
      ['shifted-g', 'shifted-c', '8/1', { definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' }],
    ])
  })

  it('requires explicit ambiguity resolution, reports missing roles, and keeps an independent push', () => {
    const timeline = fixture('', 0, true)
    const missing = planGardenExpoRecap('t', pin, timeline, saved('', false, true))
    expect(missing.roles.map(r => r.status)).toEqual(['AMBIGUOUS', 'RESOLVED', 'MISSING'])
    const independent = planGardenExpoRecap('t', pin, timeline, saved('', true, true))
    expect(independent.suggestions.map(x => x.cutTime)).toEqual(['6/1'])
    const crossing = { ...timeline, subtitles: [{ cueId: 'cross', start: '5/2', end: '7/2', text: 'garden', width: 200, fontSize: 22, keys: [] }] } as typeof timeline
    const bound = planGardenExpoRecap('t', pin, crossing, saved('', true, true), { interview: shotLabelKey('main', 'i') })
    expect(bound.cuts[0].decision?.code).toBe('SUBTITLE_SPANS_CUT')
    expect(bound.suggestions.map(x => x.cutTime)).toEqual(['6/1'])
  })

  it('preserves staging IDs and selection on equivalent runs and retires a changed basis', () => {
    const timeline = fixture()
    const plan = planGardenExpoRecap('t', pin, timeline, saved())
    const { result } = renderHook(() => useEditSuggestionDraft('scope'))
    act(() => result.current.stageRecap(plan, timeline))
    const id = result.current.rows[0].id
    act(() => result.current.include(id, true))
    const first = result.current.version
    const steps = batchPlan(result.current.rows).steps
    act(() => result.current.stageRecap(planGardenExpoRecap('t', pin, timeline, saved()), timeline))
    expect(result.current.version).toBe(first)
    expect(result.current.included).toEqual([id])
    expect(batchPlan(result.current.rows).steps).toEqual(steps)
    act(() => result.current.staleRecap(result.current.recap!.basis, 2))
    expect(result.current.version).toBeGreaterThan(first)
    expect(result.current.recap?.labelChanged).toBe(2)
    act(() => result.current.stageRecap(plan, timeline))
    expect(result.current.recap?.labelChanged).toBe(2)
    act(() => result.current.stageRecap(planGardenExpoRecap('t', pin, timeline, saved('', true, false, 2)), timeline))
    expect(result.current.recap?.labelChanged).toBeUndefined()
    expect(result.current.included).toEqual([id])
    expect(batchPlan(result.current.rows).steps).toEqual(steps)
  })

  it('rejects unconfirmed labels and a callable snapshot with a different digest', async () => {
    expect(() => planGardenExpoRecap('t', pin, fixture(), saved('', true, false, 0))).toThrow(/Version zero/)
    await expect(runGardenExpoRecap('t', pin, { revisionId: 'r', canonicalTimelineJson: '{}' }, saved())).rejects.toThrow(/pinned/)
  })
})
