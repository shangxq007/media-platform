import sample from '../../../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json'
import { defaultVocabulary } from './editorial-vocabulary'
import { describe, expect, it } from 'vitest'
import { readCutSuggestions } from './cut-suggestions'
import { transitionPolicySchema, generateCutSuggestions, SHOT_LABELS_SCHEMA } from './cut-suggestion-generation'
import { projectTimeline, type ProjectedTransition, type TimelineProjection } from './timeline-projection'
import { parseRational } from './trim'

const policy = transitionPolicySchema.parse(sample.transitionPolicy)
const pin = { projectId: 'project-one', baseRevisionId: 'rev-1', baseContentHash: 'hash-a' }
const source = { sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64),
  temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' } }
const clip = (clipId: string, startTime: string, endTime: string) => ({
  ...source, clipId, startTime, endTime, trimStart: '0/1', trimEnd: '3/1',
})
const first = { trackId: 'main', type: 'video', clips: [
  clip('interview', '0/1', '7/3'), clip('wide', '7/3', '6/1'), clip('opening', '6/1', '8/1'),
] }
const second = { trackId: 'insert', type: 'video', clips: [
  clip('overlay-1', '0/1', '7/3'), clip('overlay-2', '7/3', '6/1'),
] }
const make = (tracks = [first, second], end = '7/3'): TimelineProjection => ({
  ...projectTimeline({ schemaVersion: 'timeline-1.0', tracks }),
  subtitles: [{ cueId: 'q1', start: '1/1', end, text: 'Garden', width: 100, fontSize: 20, keys: [] }],
})
const observations = {
  schemaVersion: SHOT_LABELS_SCHEMA, vocabulary: defaultVocabulary, ...pin, shots: [
    { trackId: 'main', clipId: 'interview', label: 'INTERVIEW' },
    { trackId: 'main', clipId: 'wide', label: 'GARDEN_WIDE' },
    { trackId: 'main', clipId: 'opening', label: 'CHAPTER_OPENING' },
    { trackId: 'insert', clipId: 'overlay-1', label: 'OTHER' },
    { trackId: 'insert', clipId: 'overlay-2', label: 'OTHER' },
  ],
}

describe('offline cut suggestion generation', () => {
  it('reads the historical vocabulary without implicitly activating a transition policy', () => {
    const output = generateCutSuggestions(pin, make(), observations)
    expect(readCutSuggestions(output.suggestions)).toEqual([])
    expect(output.report.policy).toBeNull()
    expect(output.report.decisions[1]).toMatchObject({ outcome: 'KEEP_HARD_CUT', code: 'NO_TRANSITION_POLICY',
      labels: { outgoing: 'INTERVIEW', incoming: 'GARDEN_WIDE' } })
    expect(generateCutSuggestions(pin, make(), observations, policy).suggestions.suggestions).toHaveLength(2)
  })

  it('derives exact stable targets including independent same-time cuts and emits N49 inputs', () => {
    const output = generateCutSuggestions(pin, make(), observations, policy)
    const suggestions = readCutSuggestions(output.suggestions)
    expect(suggestions).toEqual(output.suggestions.suggestions)
    expect(suggestions.map(s => [s.trackId, s.outgoingClipId, s.incomingClipId, s.cutTime, s.transition])).toEqual([
      ['main', 'interview', 'wide', '7/3', { definitionId: 'video.cross-dissolve', duration: '1/2' }],
      ['main', 'wide', 'opening', '6/1', { definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' }],
    ])
    expect(output.report.decisions.map(d => [d.trackId, d.cutTime, d.code])).toEqual([
      ['insert', '7/3', 'NO_TRANSITION_RULE'],
      ['main', '7/3', 'INTERVIEW_TO_GARDEN_WIDE'],
      ['main', '6/1', 'CHAPTER_OPENING'],
    ])
    expect(JSON.stringify(generateCutSuggestions(pin, make([second, first]), {
      ...observations, shots: [...observations.shots].reverse(),
    }, policy))).toBe(JSON.stringify(output))
  })

  it('changes only the relevant editorial decision for a shot-label change or a subtitle end crossing', () => {
    const baseline = generateCutSuggestions(pin, make(), observations, policy)
    const shots = observations.shots.map(o => o.clipId === 'interview' ? { ...o, label: 'OTHER' } : o)
    const changedLabel = generateCutSuggestions(pin, make(), { ...observations, shots }, policy)
    const next = { ...pin, baseRevisionId: 'rev-2', baseContentHash: 'hash-b' }
    const extending = generateCutSuggestions(next, make(undefined, '701/300'), { ...observations, ...next }, policy)
    for (const out of [changedLabel, extending]) {
      expect(out.report.decisions[0]).toEqual(baseline.report.decisions[0])
      expect(out.report.decisions[2]).toEqual(baseline.report.decisions[2])
      expect(out.suggestions.suggestions).toHaveLength(1)
    }
    expect(changedLabel.report.decisions[1]).toMatchObject({ outcome: 'KEEP_HARD_CUT', code: 'NO_TRANSITION_RULE' })
    expect(extending.report.decisions[1]).toMatchObject({ outcome: 'KEEP_HARD_CUT', code: 'SUBTITLE_SPANS_CUT',
      crossingCues: [{ cueId: 'q1', start: '1/1', end: '701/300' }] })
    expect(extending.suggestions.suggestions[0]).toEqual({ ...baseline.suggestions.suggestions[1], ...next })
  })

  it('leaves occupied cuts, unlabeled clips, and insufficient incoming extent alone', () => {
    const timeline = make()
    const saved: ProjectedTransition = { transitionId: 'existing', outgoingClipId: 'interview', incomingClipId: 'wide',
      duration: parseRational('1/2')!, outgoingHandle: true }
    const occupied = generateCutSuggestions(pin, { ...timeline, transitions: [saved] }, observations, policy)
    expect(occupied.report.decisions[1]).toMatchObject({ outcome: 'KEEP_TRANSITION', code: 'EXISTING_TRANSITION', transitionId: 'existing' })
    expect(generateCutSuggestions(pin, timeline, { ...observations, shots: observations.shots.slice(1) }, policy)
      .report.decisions[1].code).toBe('MISSING_SHOT_LABEL')
    const short = { ...first, clips: [first.clips[0], first.clips[1], clip('opening', '6/1', '13/2')] }
    expect(generateCutSuggestions(pin, make([short, second]), observations, policy).report.decisions[2].code).toBe('INCOMING_SHOT_TOO_SHORT')
  })

  it.each([
    ['different project', { ...observations, projectId: 'project-two' }],
    ['pinned revision', { ...observations, baseRevisionId: 'rev-2' }],
    ['content hash', { ...observations, baseContentHash: 'hash-b' }],
    ['not in the pinned revision', { ...observations, shots: [{ ...observations.shots[0], trackId: 'insert' }] }],
    ['Duplicate shot label', { ...observations, shots: [observations.shots[0], observations.shots[0]] }],
    ['known label', { ...observations, shots: [{ ...observations.shots[0], label: 'FREE TEXT' }] }],
  ])('rejects observations with %s', (message, input) => {
    expect(() => generateCutSuggestions(pin, make(), input)).toThrow(message)
  })
})
