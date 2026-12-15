import { describe, expect, it } from 'vitest'
import { constantRateDraft, rateTarget } from './ConstantRateEdit'
import { projectSnapshotJson } from './timeline-projection'
import { formatRational } from './trim'

const trimmed = projectSnapshotJson(JSON.stringify({
  schemaVersion: 'timeline-1.0',
  tracks: [{ trackId: 'picture', type: 'video', clips: [{
    clipId: 'selected', sourceKind: 'MEDIA_STREAM', artifactId: 'asset',
    contentDigest: 'a'.repeat(64), mediaStreamId: 'stream', startTime: '1/1',
    endTime: '7/1', trimStart: '2/1', trimEnd: '8/1',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
  }] }],
})).clips[0]

describe('constant rate draft', () => {
  it('keeps the trim and start, and lowers one exact rate plus the selected clip audio choice', () => {
    const draft = constantRateDraft(trimmed, '6/4', 'follow')!
    expect(formatRational(draft.end)).toBe('5/1')
    expect(draft.steps).toEqual([
      { definitionId: 'timeline.temporal.set-rate', target: { clipId: 'selected' },
        parameters: { numerator: 3, denominator: 2 } },
      { definitionId: 'audio.mute.set', target: { audioTrackId: 'picture', clipId: 'selected' },
        parameters: { muted: false } },
    ])
    expect(constantRateDraft(trimmed, '3/2', 'mute')?.steps[1]?.parameters).toEqual({ muted: true })
    expect(constantRateDraft(trimmed, '3/2', null)?.steps).toHaveLength(1)
  })

  it('accepts both directions and rejects out-of-range rates', () => {
    for (const invalid of ['0', '-2', '3/0', '5', '1/5', '9007199254740997/9007199254740999']) {
      expect(constantRateDraft(trimmed, invalid, 'mute')).toBeNull()
    }
    expect(constantRateDraft({ ...trimmed, direction: 'REVERSE' }, '3/2', 'follow', 'FORWARD')?.steps[1]).toEqual({
      definitionId: 'timeline.temporal.set-direction', target: { clipId: 'selected' }, parameters: { direction: 'FORWARD' },
    })
  })
})

it('binds a rate draft to its branch, track, clip and source even when a clip ID is reused', () => {
  const target = rateTarget('main', trimmed)
  expect(rateTarget('alternate', trimmed)).not.toBe(target)
  for (const key of ['clipId', 'trackId', 'contentDigest', 'artifactId', 'mediaStreamId']) {
    expect(rateTarget('main', { ...trimmed, [key]: 'other' })).not.toBe(target)
  }
  expect(rateTarget('main', { ...trimmed, rate: { numerator: 3n, denominator: 2n } })).toBe(target)
})
