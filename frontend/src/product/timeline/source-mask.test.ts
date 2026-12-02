import { expect, it } from 'vitest'
import { sourceMask, sourceMaskEdge } from './source-mask'
import { parseRational } from './trim'

it('samples native-picture edges on the exact clip-local clock and holds both ends', () => {
  const keys = sourceMask({ firstTime: '1/2', firstEdgeMicros: 350000, lastTime: '7/2', lastEdgeMicros: 950000 })
  for (const [time, expected] of [['0', .35], ['1/2', .35], ['3/2', .55], ['7/2', .95], ['4', .95]] as const)
    expect(sourceMaskEdge(keys, parseRational(time)!)).toBeCloseTo(expected, 10)
  expect(() => sourceMask({ firstTime: '1', firstEdgeMicros: 100, lastTime: '1', lastEdgeMicros: 0 })).toThrow()
  expect(() => sourceMask({ firstTime: '0', firstEdgeMicros: .5, lastTime: '1', lastEdgeMicros: 0 })).toThrow()
})
