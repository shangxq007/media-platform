import { describe, expect, it } from 'vitest'
import { baseScaleBounds, IDENTITY_VIDEO_TRANSFORM as identity, projectTransform, videoTransformParameters } from './timeline-projection'
import { cropPixels, lockedScale, manipulate, reanchor, spatialFrame } from './spatial-geometry'
import crops from '../../../../contracts/media/spatial-crop-vectors.json'
import vectors from '../../../../contracts/media/spatial-reference-vectors.json'

describe('platform spatial reference vectors', () => {
  for (const v of vectors) it(v.name, () => {
    const t = projectTransform(v.transform)
    expect(videoTransformParameters(t)).toEqual(v.transform)
    const frame = spatialFrame(t, v.width, v.height, v.zoom)
    const out = frame.forward(v.u, v.v)
    expect(out.x).toBeCloseTo(v.x, 7)
    expect(out.y).toBeCloseTo(v.y, 7)
    expect(frame.inverse(v.x, v.y).x).toBeCloseTo(v.u, 8)
    expect(frame.inverse(v.x, v.y).y).toBeCloseTo(v.v, 8)
    const shifted = reanchor(t, { x: 0.35, y: 0.8 }, v.width, v.height, v.zoom)
    const after = spatialFrame(shifted, v.width, v.height, v.zoom).forward(v.u, v.v)
    expect(Math.hypot(after.x - out.x, after.y - out.y)).toBeLessThan(0.001)
  })
  for (const v of crops) it('samples ' + v.name, () => {
    expect(cropPixels(v.leftMicros / 1e6, v.rightMicros / 1e6, v.size)).toEqual({ start: v.start, length: v.length })
  })
  it('limits a locked corner drag with a single common multiplier', () => {
    const t = { ...identity, positionX: 0.5, positionY: 0.5, scaleX: 2, scaleY: 1,
      pivot: { x: 0.99, y: 0.99, mirrorX: false, mirrorY: false } }
    const result = manipulate(t, 'se', { x: 0.52, y: 0.51 }, { x: 0.62, y: 0.56 }, 1, 1, 1, true)
    expect([result.scaleX, result.scaleY]).toEqual([10, 5])
  })
  it('enlarges a quantized gesture start along its captured aspect', () => {
    const reference = { scaleX: 1, scaleY: 0.75 }
    const tiny = { ...identity, positionX: 0.5, positionY: 0.5, scaleX: 0.000002, scaleY: 0.000002,
      pivot: { x: 0.5, y: 0.5, mirrorX: false, mirrorY: false } }
    const frame = spatialFrame(tiny, 1e6, 1e6)
    const from = frame.forward(1, 1), to = { x: from.x + 499999, y: from.y + 499999 }
    const result = manipulate(tiny, 'se', from, to, 1e6, 1e6, 1, true, baseScaleBounds(), reference)
    expect(result).toEqual({ ...tiny, ...reference })
  })
  it('constrains the common factor to every authored scale key and preserves the pivot', () => {
    const pose = { ...identity, scaleX: 1, scaleY: 2, rotationDegrees: 37,
      pivot: { x: 0, y: 1, mirrorX: true, mirrorY: true } }
    const keys = [500_000, 2_000_000].map(multiplierMicros => ({
      time: { numerator: 0n, denominator: 1n }, multiplierMicros,
    }))
    const limits = baseScaleBounds(keys)
    expect(limits).toEqual({ min: 2, max: 5_000_000 })
    expect(lockedScale(pose, 12, limits)).toEqual({ ...pose, scaleX: 2.5, scaleY: 5 })
    expect(lockedScale(pose, -2, limits)).toEqual({ ...pose, scaleX: 0.000002, scaleY: 0.000004 })
    const fixed = spatialFrame(pose, 320, 240, 1.25).pivot
    expect(manipulate(pose, 'sw', fixed, { x: 200, y: 180 }, 320, 240, 1.25, true, limits)).toEqual(pose)
  })
  it('keeps canvas rotation at exact microdegree precision across a turn', () => {
    const offset = 7.320301 * Math.PI / 180
    for (const [initial, expected] of [[37, 44.320301], [179, -173.679699]]) {
      const t = { ...reanchor(identity, { x: 0.5, y: 0.5 }, 400, 200), rotationDegrees: initial }
      const next = manipulate(t, 'rotate', { x: 210, y: 100 },
        { x: 200 + 10 * Math.cos(offset), y: 100 + 10 * Math.sin(offset) }, 400, 200, 1, false)
      expect(next.rotationDegrees).toBe(expected)
    }
  })
  it('uses exact half-open center ties and keeps the opposite crop edge stationary during drag', () => {
    expect(cropPixels(0.125, 0.625, 4)).toEqual({ start: 0, length: 2 })
    const t = reanchor(identity, { x: 0.5, y: 0.5 }, 400, 200)
    const crop = manipulate(t, 'left', { x: 0, y: 100 }, { x: 100, y: 100 }, 400, 200, 1, false)
    expect(crop.cropLeft).toBe(0.25)
    expect(spatialFrame(crop, 400, 200).forward(1, 0.5)).toEqual({ x: 400, y: 100 })
  })
})
