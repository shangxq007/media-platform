import { describe, expect, it } from 'vitest'
import { easedKeyframeProgress } from './photo-keyframe-easing'
import { scaleAt } from './timeline-preview'
import { parseRational } from './trim'

describe('photo keyframe interval sampling', () => {
  it('samples quarter, midpoint, and third quarter against the outgoing mode', () => {
    expect([0, .25, .5, .75, 1].map(t => easedKeyframeProgress(t, 'SMOOTHSTEP')))
      .toEqual([0, .15625, .5, .84375, 1])
    const time = (s: string) => parseRational(s)!
    const keys = [
      { time: time('2/1'), multiplierMicros: 1000000, easing: 'SMOOTHSTEP' as const },
      { time: time('4/1'), multiplierMicros: 2000000 },
      { time: time('6/1'), multiplierMicros: 3000000 },
    ]
    expect(['1/1', '5/2', '3/1', '7/2', '4/1', '9/2', '7/1'].map(s => scaleAt(keys, time(s))))
      .toEqual([1, 1.15625, 1.5, 1.84375, 2, 2.25, 3])
  })
})
