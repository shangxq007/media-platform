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
