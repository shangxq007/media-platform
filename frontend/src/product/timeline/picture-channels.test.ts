import { describe, expect, it } from 'vitest'
import vectors from '../../../../contracts/media/picture-channel-vectors.json'
import { curveProgress, sampleChannel, type Mode } from './picture-channels'
import { parseRational, toSeconds } from './trim'

describe('placement-local picture channels', () => {
  it('solves the cross-language interval vectors including endpoint-flat controls', () => {
    for (const v of vectors) {
      const [x1,y1,x2,y2] = v.controls
      const handles = v.controls.length ? { x1,y1,x2,y2 } : undefined
      v.phases.forEach((phase, i) => {
        const actual = curveProgress(toSeconds(parseRational(phase)!), v.mode as Mode, handles)
        expect(Math.abs(actual-v.expected[i])).toBeLessThanOrEqual(1e-10)
      })
    }
  })
  it('holds the exact destination value on an off-grid boundary', () => {
    const keys = [{ time: parseRational('7/90')!, value: .75, easing: 'HOLD' as const },
      { time: parseRational('97/90')!, value: .25 }]
    expect(sampleChannel(keys, parseRational('1/1')!, 0)).toBe(.75)
    expect(sampleChannel(keys, keys[1].time, 0)).toBe(.25)
    expect(sampleChannel(keys, parseRational('2/1')!, 0)).toBe(.25)
  })
})
