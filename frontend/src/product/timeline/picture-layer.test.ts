import vectors from "../../../../contracts/media/hard-mask-vectors.json"
import { describe, it, expect } from 'vitest'
import { applyShape, defaultShape, maskAt, type ShapeMask } from './picture-layer'
import { parseRational } from './trim'

function alpha(w: number, h: number, mask: ShapeMask) {
  const data = new Uint8ClampedArray(w*h*4).fill(255)
  applyShape(data,w,h,mask)
  return (x: number,y: number) => data[4*(y*w+x)+3]
}
describe('source-space shape coverage', () => {
  for (const shape of ['RECTANGLE','ELLIPSE'] as const) {
    it(shape+' excludes the exact hard boundary at the original pixel center', () => {
      const mask = { ...defaultShape, shape, centerXMicros: 500000, centerYMicros: 500000, widthMicros: 400000, heightMicros:1000000 }
      const row = (widthMicros: number) => alpha(5,3,{...mask,widthMicros})(3,1)
      expect([row(399999),row(400000),row(400001)]).toEqual([0,0,255])
      expect(alpha(5,3,{...mask,inverted:true})(3,1)).toBe(255)
    })
  }
  it('uses the shorter original dimension for the full feather band', () => {
    const mask: ShapeMask={...defaultShape,shape:'RECTANGLE',centerXMicros:505000,widthMicros:400000,heightMicros:1000000,featherMicros:200000}
    const at=alpha(100,50,mask)
    expect([65,68,70,72,75].map(x=>at(x,24))).toEqual([255,179,128,77,0])
  })
  it('rotates in source pixels and inverts partial off-frame support', () => {
    const mask: ShapeMask={...defaultShape,shape:'ELLIPSE',centerXMicros:0,widthMicros:500000,heightMicros:500000,angleMicroDegrees:90000000}
    const at=alpha(100,40,mask), inverse=alpha(100,40,{...mask,inverted:true})
    expect(at(0,0)).toBe(255);expect(at(12,19)).toBe(0)
    expect(inverse(0,0)).toBe(0);expect(inverse(12,19)).toBe(255)
  })
  it('samples exact local channels independently of discrete settings', () => {
    const t=parseRational('7/90')!
    const channels={MASK_WIDTH:[{time:parseRational('0/1')!,value:250000,easing:'HOLD' as const},{time:t,value:750000}]}
    expect(maskAt(defaultShape,channels,parseRational('69/900')!).widthMicros).toBe(250000)
    expect(maskAt(defaultShape,channels,t)).toEqual({...defaultShape,widthMicros:750000})
  })
})

describe('hard-mask conformance', () => {
  for (const row of vectors) {
    it(row.name, () => {
      for (const shape of ['RECTANGLE', 'ELLIPSE'] as const) {
        for (const inverted of [false, true]) {
          const [w, h] = row.size, [x, y] = row.pixel
          const mask = { ...defaultShape, shape, inverted, centerXMicros: row.center[0], centerYMicros: row.center[1],
            widthMicros: row.extent[0], heightMicros: row.extent[1], angleMicroDegrees: row.angle }
          const inside = shape === 'RECTANGLE' ? row.rectangle : row.ellipse
          expect(alpha(w, h, mask)(x, y)).toBe(inside !== inverted ? 255 : 0)
        }
      }
    })
  }

  for (const easing of ['LINEAR', 'SMOOTHSTEP', 'CUBIC_BEZIER'] as const) {
    it('keeps a fixed right edge with '+easing+' fractional geometry', () => {
      const keys = (start: number, end: number) => [
        { time: parseRational('0')!, value: start, easing, controls: { x1: 125000, y1: 400000, x2: 650000, y2: 975000 } },
        { time: parseRational('5/24')!, value: end }]
      const channels = { MASK_CENTER_X: keys(500000, 502501), MASK_WIDTH: keys(26250, 21248) }
      for (let f = 0; f < 6; f++) {
        const mask = maskAt({ ...defaultShape, centerYMicros: 501250 }, channels, parseRational(f+'/24')!)
        const at = alpha(800, 400, mask)
        expect([at(409, 200), at(410, 200)]).toEqual([255, 0])
      }
    })
  }
})
