import { describe, expect, it } from 'vitest'
import { alignedPose, matchPlan, matchTimes } from './match-cut'
import { IDENTITY_VIDEO_EFFECT, IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'
import { formatRational, parseRational } from './trim'

const t = (v: string) => parseRational(v)!
const left: ProjectedClip = { clipId: 'out', trackId: 'video', mediaStreamId: 'stream', artifactId: 'artifact',
  contentDigest: 'a'.repeat(64), start: t('0'), end: t('2'), sourceStart: t('1/2'), sourceEnd: t('5/2'),
  rate: t('1'), direction: 'FORWARD', transform: IDENTITY_VIDEO_TRANSFORM, effect: IDENTITY_VIDEO_EFFECT }
const right = { ...left, clipId: 'in', start: left.end, end: t('4'),
  positionKeys: [{ time: t('5/2'), xMicros: 50000, yMicros: 0 }, { time: t('3'), xMicros: 150000, yMicros: 25000 }] }
const cut = { key: 'cut', time: left.end, trackId: 'video', trackName: 'Video', left, right }

describe('manual match cut', () => {
  it('samples the composition frames on either side of an off-grid boundary on each trimmed source clock', () => {
    const time = t('201/100')
    const result = matchTimes({ ...cut, time, left: { ...left, end: time }, right: { ...right, start: time } }, 0, 24)
    expect([result.outgoing, result.incoming, result.leftSource, result.rightSource].map(formatRational))
      .toEqual(['2/1', '49/24', '5/2', '319/600'])
  })
  it('aligns in output coordinates, restores saved motion, and emits a single bounded opacity dip', () => {
    const pose = alignedPose({ x: .05, y: 0, scale: 1 }, { x: .65, y: .4 }, { x: .3, y: .4 }, 1.25, { x: 0, y: 0 })
    expect(pose.x).toBeCloseTo(-.45)
    const plan = matchPlan(cut, 1, 24, pose, .4)
    expect(plan.steps.map(s => s.definitionId)).toEqual(['timeline.clip.roll', 'timeline.clip.position.keyframes.set',
      'timeline.clip.scale.keyframes.set', 'timeline.clip.opacity.keyframes.set'])
    expect(plan.steps[1].parameters).toMatchObject({ keys: [{ time: '49/24', xMicros: -450000, yMicros: -100000 },
      { time: '5/2', xMicros: 50000, yMicros: 0 }, { time: '3/1', xMicros: 150000, yMicros: 25000 }] })
    expect(plan.steps[3].parameters).toEqual({ firstTime: '49/24', firstValue: 1, lastTime: '61/24', lastValue: 1,
      interiorKeys: [{ time: '55/24', value: .4 }] })
    expect(() => matchPlan(cut, 13, 24, pose, null)).toThrow(/discard an existing position key/)
  })
})

