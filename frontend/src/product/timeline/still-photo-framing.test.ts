import { describe, expect, it } from 'vitest'
import { DEFAULT_COMPOSITION_ASPECT as canvas } from '../../contracts/app/composition-aspect'
import { initialPhotoFrame, photoFrames, photoMotion, photoPlacement, solvePhotoFrame } from './still-photo-framing'
import { formatRational, parseRational } from './trim'
import { IDENTITY_VIDEO_TRANSFORM, type ProjectedClip } from './timeline-projection'

const t = { ...IDENTITY_VIDEO_TRANSFORM, scaleY: 0.889583, positionY: 0.055208, opacity: 0.6 }
const clip = { clipId: 'photo', start: parseRational('2/1')!, end: parseRational('6/1')!, transform: t } as ProjectedClip

describe('still-photo framing', () => {
  it('uses the last visible clip-local editing frame and exact absolute times for both ordinary operations', () => {
    const frames = photoFrames(clip, 24)!
    expect(frames.map(formatRational)).toEqual(['2/1', '143/24'])
    const motion = photoMotion(clip, canvas, 'saved', frames, [
      { x: '50', y: '50', zoom: '1' }, { x: '37', y: '40', zoom: '1.75' },
    ])!
    expect(motion.steps).toEqual([
      { definitionId: 'timeline.clip.position.keyframes.set', target: { clipId: 'photo' }, parameters: { keys: [
        { time: '2/1', xMicros: 0, yMicros: 55208 }, { time: '143/24', xMicros: -147500, yMicros: -122708 },
      ] } },
      { definitionId: 'timeline.clip.scale.keyframes.set', target: { clipId: 'photo' }, parameters: { keys: [
        { time: '2/1', multiplierMicros: 1000000 }, { time: '143/24', multiplierMicros: 1750000 },
      ] } },
    ])
    expect(t.opacity).toBe(0.6)
    expect(photoFrames({ ...clip, end: parseRational('49/24')! }, 24)).toBeNull()
    expect(photoFrames({ ...clip, end: parseRational('97/24')! }, 24)?.map(formatRational)).toEqual(['2/1', '4/1'])
  })

  it('preserves the exact untouched off-center pose at either end of the motion', () => {
    const placed = { ...clip, transform: { ...IDENTITY_VIDEO_TRANSFORM, positionX: 0.70, positionY: 0.375,
      scaleX: 0.25, scaleY: 0.25 } }
    const frames = photoFrames(placed, 24)!
    const focused = { x: '37', y: '40', zoom: '1.75' }
    expect(initialPhotoFrame(placed.transform, canvas).x).toBe('0') // The input seed is clipped to the photo.
    const authored = { xMicros: 700000, yMicros: 375000 }
    const explicit = { xMicros: 338125, yMicros: 325000 }
    for (const [poses, values, zoom] of [
      [[null, focused], [authored, explicit], [1000000, 1750000]],
      [[focused, null], [explicit, authored], [1750000, 1000000]],
      [[null, null], [authored, authored], [1000000, 1000000]],
    ] as const) {
      const result = photoMotion(placed, canvas, 'saved', frames, poses)!
      const times = ['2/1', '143/24']
      expect(result.steps.map(step => step.parameters)).toEqual([
        { keys: times.map((time, i) => ({ time, ...values[i] })) },
        { keys: times.map((time, i) => ({ time, multiplierMicros: zoom[i] })) },
      ])
    }
  })

  it('fits the native aspect as an ordinary authored transform in the placement batch', () => {
    const [add, fit] = photoPlacement({ clipId: 'photo', trackId: 'video', artifactId: 'art', mediaAssetId: 'art',
      mediaStreamId: 'art:s0', contentDigest: 'a'.repeat(64), sourceStart: '0/1', sourceEnd: '4/1',
      timelineStart: '2/1', timelineEnd: '6/1', rateNumerator: 1, rateDenominator: 1 }, '640:427', canvas)
    expect(add.definitionId).toBe('timeline.media-clip.add')
    expect(fit).toMatchObject({ definitionId: 'timeline.clip.transform.set', target: { clipId: 'photo' },
      parameters: { scaleXMicros: 1000000, scaleYMicros: 889583, positionXMicros: 0, positionYMicros: 55208 } })
  })

  it('resolves a point in the authored crop and preserves the existing rotated wide placement', () => {
    const authored = { ...t, positionX: 0.12, positionY: 0.14, scaleX: .6, scaleY: .5,
      cropLeft: .2, cropRight: .8, cropTop: .1, cropBottom: .9, rotationDegrees: 30 }
    const wide = initialPhotoFrame(authored, canvas)
    expect(solvePhotoFrame(authored, canvas, wide)).toEqual({ xMicros: 120000, yMicros: 140000, multiplierMicros: 1000000 })
    expect(solvePhotoFrame(authored, canvas, { x: '15', y: '50', zoom: '1' })).toBeNull()
    expect(solvePhotoFrame(authored, canvas, { x: '50', y: '50', zoom: '0' })).toBeNull()
  })
})
