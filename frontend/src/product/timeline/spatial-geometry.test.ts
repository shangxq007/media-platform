import { describe, expect, it } from 'vitest'
import { IDENTITY_VIDEO_TRANSFORM as identity, projectTransform, videoTransformParameters } from './timeline-projection'
import { cropPixels, manipulate, reanchor, spatialFrame } from './spatial-geometry'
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
