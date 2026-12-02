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

  it('retains authored keys before the first grid sample and identifies the exact key an alignment replaces', () => {
    const boundary = t('121/60'), authored = t('61/30'), visible = t('49/24'), later = t('3')
    const incoming: ProjectedClip = { ...right, start: boundary,
      positionKeys: [
        { time: authored, xMicros: 31415, yMicros: -27182, easing: 'SMOOTHSTEP' },
        { time: visible, xMicros: 40000, yMicros: 10000, easing: 'SMOOTHSTEP' },
        { time: later, xMicros: 80000, yMicros: 20000 },
      ],
      scaleKeys: [{ time: authored, multiplierMicros: 1025000, easing: 'SMOOTHSTEP' }, { time: later, multiplierMicros: 1100000 }],
      opacityKeys: { firstTime: authored, firstValue: .83, lastTime: later, lastValue: 1 },
    }
    const seam = { ...cut, time: boundary, left: { ...left, end: boundary }, right: incoming }
    const plan = matchPlan(seam, 0, 24, { x: .15, y: .1, scale: 1.25 }, .4)
    expect(plan.steps.map(s => s.definitionId)).toEqual(['timeline.clip.position.keyframes.set',
      'timeline.clip.scale.keyframes.set', 'timeline.clip.opacity.keyframes.set'])
    expect(plan.steps[0].parameters).toMatchObject({ keys: [
      { time: '121/60', xMicros: 31415, yMicros: -27182 },
      { time: '61/30', xMicros: 31415, yMicros: -27182, easing: 'SMOOTHSTEP' },
      { time: '49/24', xMicros: 150000, yMicros: 100000, easing: 'SMOOTHSTEP' },
      { time: '3/1', xMicros: 80000, yMicros: 20000 },
    ] })
    expect(plan.steps[1].parameters).toMatchObject({ keys: expect.arrayContaining([
      { time: '61/30', multiplierMicros: 1025000, easing: 'SMOOTHSTEP' },
    ]) })
    expect(plan.steps[2].parameters).toMatchObject({ interiorKeys: expect.arrayContaining([{ time: '61/30', value: .83 }]) })
    expect(plan.replacements).toEqual(['position at 49/24 s · X 4%, Y 1% → X 15.0000%, Y 10.0000% · SMOOTHSTEP'])
    expect(plan.ranges).toContain('Keep position at 61/30 s · X 3.1415%, Y -2.7182% · SMOOTHSTEP')
  })

  it('identifies a side with no editing sample and recovers at the source frame rate', () => {
    const start = t('121/60'), seam = { ...cut, time: start, left: { ...left, end: start },
      right: { ...right, start, end: t('122/60') } }
    expect(() => matchTimes(seam, 0, 24)).toThrow(/incoming.*24 fps/)
    expect(matchTimes(seam, 0, 60).incoming).toEqual(start)
  })
})
