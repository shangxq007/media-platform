import { expect, it } from 'vitest'
import { sourceMask, retainedSourceColumns, sourceFeatherColumns } from './source-mask'
import { parseRational } from './trim'

it('samples native-picture edges on the exact clip-local clock and holds both ends', () => {
  const keys = sourceMask({ firstTime: '1/2', firstEdgeMicros: 350000, lastTime: '7/2', lastEdgeMicros: 950000 })
  for (const [time, expected] of [['0', 35], ['1/2', 35], ['3/2', 55], ['7/2', 95], ['4', 95]] as const)
    expect(retainedSourceColumns(keys, parseRational(time)!, 100)).toBe(expected)
  expect(() => sourceMask({ firstTime: '1', firstEdgeMicros: 100, lastTime: '1', lastEdgeMicros: 0 })).toThrow()
  expect(() => sourceMask({ firstTime: '0', firstEdgeMicros: .5, lastTime: '1', lastEdgeMicros: 0 })).toThrow()
})

it.each([[500000, 160], [501500, 160], [501600, 161], [0, 0], [1000000, 320]])(
  'retains %i millionths of a native 320-column source by pixel center', (edge, expected) => {
    const mask = sourceMask({ firstTime: '0', firstEdgeMicros: edge, lastTime: '1', lastEdgeMicros: edge })
    expect(retainedSourceColumns(mask, parseRational('1/2')!, 320)).toBe(expected)
  },
)

it('excludes a column exactly at its center even for a descending edge', () => {
  const mask = sourceMask({ firstTime: '0', firstEdgeMicros: 503125, lastTime: '1', lastEdgeMicros: 500000 })
  for (const [time, count] of [
    ['499999999999999999/1000000000000000000', 161],
    ['1/2', 160],
    ['500000000000000001/1000000000000000000', 160],
  ] as const) {
    expect(retainedSourceColumns(mask, parseRational(time)!, 320)).toBe(count)
  }
})

it('centers source feather coverage on the same edge and clips at source endpoints', () => {
  const mask = sourceMask({ firstTime: '0', firstEdgeMicros: 0, lastTime: '1', lastEdgeMicros: 1000000,
    featherWidthMicros: 500000 })
  expect(sourceFeatherColumns(mask, parseRational('0')!, 4)).toBeNull()
  expect(sourceFeatherColumns(mask, parseRational('1')!, 4)).toBeNull()
  expect(Array.from(sourceFeatherColumns(mask, parseRational('1/2')!, 4)!)).toEqual([255, 191, 64, 0])
  expect(Array.from(sourceFeatherColumns(mask, parseRational('1/8')!, 4)!)).toEqual([128, 0, 0, 0])
  expect(() => sourceMask({ firstTime: '0', firstEdgeMicros: 0, lastTime: '1', lastEdgeMicros: 1000000,
    featherWidthMicros: 500001 })).toThrow()
})
