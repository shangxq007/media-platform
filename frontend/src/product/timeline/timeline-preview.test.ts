import { describe, expect, it } from 'vitest'
import { activeClipAt, audioCrossfadePlacement, audioFadeEnvelope, clampTimelineTime, sourceTimeAt, timelineDuration, clockCursor, decimalCursor, scaleAt, wipeEdge, wipeRegionsAt, pushOffsetsAt, applySourceBoxBlur } from './timeline-preview'
import { decorationVisible, type SubtitleCue } from './subtitle-cues'
import { projectTimeline } from './timeline-projection'
import { compare, formatRational, parseRational } from './trim'

const projection = projectTimeline({ schemaVersion: 'timeline-1.0', tracks: [{ trackId: 't', type: 'video', clips: [
  { clipId: 'a', sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64), startTime: '0', endTime: '2', trimStart: '4', trimEnd: '6', temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' } },
  { clipId: 'b', sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64), startTime: '3', endTime: '5', trimStart: '0', trimEnd: '4', temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 2, denominator: 1 }, direction: 'FORWARD' } },
  { clipId: 'r', sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64), startTime: '6', endTime: '7', trimStart: '0', trimEnd: '2', temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'REVERSE' } },
] }] })
const t = (v: string) => parseRational(v)!

describe('timeline media preview time mapping', () => {
  it('reveals pixel centers from left to right using the exact half-open wipe interval', () => {
    expect(['71/24', '3', '13/4', '7/2', '15/4', '4'].map(time => wipeEdge(320, t(time), t('3'), t('1'))))
      .toEqual([0, 0, 80, 160, 240, 320])
    expect(wipeEdge(3, t('1/2'), t('0'), t('1'))).toBe(1)
    expect(wipeEdge(3, t('36028797018963969/72057594037927936'), t('0'), t('1'))).toBe(2)
  })
  it('uses exact clamped smoothstep and the existing strict pixel-center rule', () => {
    const phases = ['71/24','3','13/4','7/2','15/4','95/24','4','97/24']
    expect(phases.map(time => wipeEdge(320, t(time), t('3'), t('1'), 'SMOOTHSTEP')))
      .toEqual([0,0,50,160,270,318,320,320])
    expect(phases.map(time => wipeEdge(240, t(time), t('3'), t('1'), 'SMOOTHSTEP')))
      .toEqual([0,0,37,120,202,239,240,240])
    expect(wipeEdge(3, t('1/2'), t('0'), t('1'), 'SMOOTHSTEP')).toBe(1)
    expect(wipeEdge(3, t('36028797018963969/72057594037927936'), t('0'),t('1'), 'SMOOTHSTEP')).toBe(2)
  })
  it('clips both participants at the same edge throughout the half-open wipe', () => {
    const wiping = { ...projection, transitions: [{ transitionId: 'wipe', outgoingClipId: 'a',
      incomingClipId: 'b', duration: t('1/1'), outgoingHandle: true, wipeDirection: 'LEFT_TO_RIGHT' as const }] }
    for (const [time, edge] of [['3/1', 0], ['7/2', 160], ['95/24', 307]] as const) {
      const regions = wipeRegionsAt(wiping, t(time), 320, 240)
      expect(regions.a).toEqual({ x: edge, y: 0, width: 320 - edge, height: 240 })
      expect(regions.b).toEqual({ x: 0, y: 0, width: edge, height: 240 })
    }
    expect(Object.keys(wipeRegionsAt(wiping, t('71/24'), 320, 240))).toHaveLength(0)
    expect(Object.keys(wipeRegionsAt(wiping, t('4/1'), 320, 240))).toHaveLength(0)
    const rightToLeft = { ...wiping, transitions: wiping.transitions.map(transition => ({
      ...transition, wipeDirection: 'RIGHT_TO_LEFT' as const,
    })) }
    expect(wipeRegionsAt(rightToLeft, t('13/4'), 320, 240)).toEqual({ a: { x: 0, y: 0, width: 240, height: 240 }, b: { x: 240, y: 0, width: 80, height: 240 } })
    expect(wipeRegionsAt(rightToLeft, t('7/2'), 320, 240)).toEqual({ a: { x: 0, y: 0, width: 160, height: 240 }, b: { x: 160, y: 0, width: 160, height: 240 } })
    expect(wipeRegionsAt(rightToLeft, t('7/2'), 3, 240)).toEqual({ a: { x: 0, y: 0, width: 2, height: 240 }, b: { x: 2, y: 0, width: 1, height: 240 } })
    expect(wipeRegionsAt(rightToLeft, t('4/1'), 320, 240)).toEqual({})
    for (const direction of ['TOP_TO_BOTTOM', 'BOTTOM_TO_TOP'] as const) {
      const vertical = { ...wiping, transitions: wiping.transitions.map(transition => ({ ...transition, wipeDirection: direction })) }
      for (const [time, rows] of [['3/1', 0], ['13/4', 60], ['7/2', 120], ['15/4', 180], ['95/24', 230]] as const) {
        const regions = wipeRegionsAt(vertical, t(time), 320, 240)
        const reverse = direction === 'BOTTOM_TO_TOP'
        expect(regions.a).toEqual({ x: 0, y: reverse ? 0 : rows, width: 320, height: 240 - rows })
        expect(regions.b).toEqual({ x: 0, y: reverse ? 240 - rows : 0, width: 320, height: rows })
      }
      expect(wipeRegionsAt(vertical, t('4/1'), 320, 240)).toEqual({})
    }
  })
  it('moves just the push participants by the curved output-width displacement', () => {
    for (const direction of ['LEFT', 'RIGHT', 'UP', 'DOWN'] as const) {
      for (const curve of ['LINEAR', 'SMOOTHSTEP'] as const) {
        const pushed = { ...projection, transitions: [{ transitionId: 'push', outgoingClipId: 'a',
          incomingClipId: 'b', duration: t('1'), outgoingHandle: true, pushDirection: direction, wipeCurve: curve }] }
        const vertical = direction === 'UP' || direction === 'DOWN'
        const sign = direction === 'LEFT' || direction === 'UP' ? -1 : 1
        const extent = vertical ? 240 : 320
        const quarter = curve === 'LINEAR' ? extent / 4 : extent * 5 / 32
        const displacement = (n: number) => vertical ? { x: 0, y: n } : { x: n, y: 0 }
        const point = (time: string) => ({ ...pushOffsetsAt(pushed, t(time), 320, 240) })
        expect(point('71/24')).toEqual({})
        expect(point('3')).toEqual({ a: displacement(0), b: displacement(-extent * sign) })
        expect(point('13/4')).toEqual({ a: displacement(quarter * sign), b: displacement((quarter - extent) * sign) })
        expect(point('7/2')).toEqual({ a: displacement(extent / 2 * sign), b: displacement(-extent / 2 * sign) })
        expect(point('15/4')).toEqual({ a: displacement((extent - quarter) * sign), b: displacement(-quarter * sign) })
        expect(point('4')).toEqual({})
        expect(wipeRegionsAt(pushed, t('13/4'), 320, 240)).toEqual({})
      }
    }
  })
  it('selects clips and gaps by Timeline time', () => {
    expect(activeClipAt(projection, t('1/2'))?.clipId).toBe('a')
    expect(activeClipAt(projection, t('2'))).toBeNull()
    expect(activeClipAt(projection, t('5/2'))).toBeNull()
    expect(activeClipAt(projection, t('7/2'))?.clipId).toBe('b')
  })

  it('uses canonical layer order and falls back at the upper clip end, ignoring audio for pixels', () => {
    const clip = (clipId: string, startTime: string, endTime: string) => ({
      clipId, startTime, endTime, trimStart: '0', trimEnd: '2',
      sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream', contentDigest: 'a'.repeat(64),
      temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
    })
    const tracks = projectTimeline({ schemaVersion: 'timeline-1.0', tracks: [
      { trackId: 'lower', type: 'video', clips: [clip('under', '0', '3')] },
      { trackId: 'upper', type: 'video', clips: [clip('over', '1', '2')] },
      { trackId: 'music', type: 'audio', clips: [clip('sound', '0', '4')] },
    ] })
    expect(activeClipAt(tracks, t('0'))?.clipId).toBe('under')
    expect(activeClipAt(tracks, t('1'))?.clipId).toBe('over')
    expect(activeClipAt(tracks, t('2'))?.clipId).toBe('under')
    expect(activeClipAt(tracks, t('3'))).toBeNull()
  })

  it('maps forward source time with rate and trim', () => {
    expect(formatRational(sourceTimeAt(projection.clips[0], t('1/2')))).toBe('9/2')
    expect(formatRational(sourceTimeAt(projection.clips[1], t('7/2')))).toBe('1/1')
  })

  it('maps reverse source time backwards from trim end', () => {
    expect(formatRational(sourceTimeAt(projection.clips[2], t('13/2')))).toBe('3/2')
  })

  it('keeps the exact pinned source position through an interior hold', () => {
    const hold = { ...projection.clips[2], start: t('5/2'), end: t('4'), freezePosition: t('137/24') }
    expect(['5/2', '3', '95/24'].map(time => formatRational(sourceTimeAt(hold, t(time)))))
      .toEqual(['137/24', '137/24', '137/24'])
  })

  it('reports duration and clamps seek time', () => {
    expect(formatRational(timelineDuration(projection))).toBe('7/1')
    expect(formatRational(clampTimelineTime(t('99'), t('7')))).toBe('7/1')
    expect(formatRational(clampTimelineTime(t('-1'), t('7')))).toBe('0/1')
  })
})

const cue: SubtitleCue = { cueId: 'c', text: 'Fractional', start: '0/1', end: '1/1', keys: [], width: 200, fontSize: 24,
  decoration: { assetId: 'sunflower-v1', placement: 'right-of-cue-v1', enabled: true, start: '1/24', end: '1/12' } }

describe('exact preview cursor for a fractional decoration interval', () => {
  it('uses the frame identity when a frame time is provided', () => {
    expect([0, 1, 2, 3].map(frame => decorationVisible(cue, parseRational(frame + '/24')!)))
      .toEqual([false, true, false, false])
  })

  it('keeps continuous range values on their actual side of either cut', () => {
    expect(['0.0416666', '0.0416668', '0.0833332', '0.0833334']
      .map(position => decorationVisible(cue, decimalCursor(position)!))).toEqual([false, true, true, false])
    expect(decimalCursor('4.16668e-2')).toEqual(decimalCursor('0.0416668'))
  })

  it('does not round the playback double to a frame or a microsecond', () => {
    expect(compare(clockCursor(1 / 24), parseRational('1/24')!)).toBeLessThan(0)
    expect(compare(clockCursor(1 / 12), parseRational('1/12')!)).toBeLessThan(0)
    expect([0.0416666, 0.0416668, 0.0833332, 0.0833334]
      .map(position => decorationVisible(cue, clockCursor(position)))).toEqual([false, true, true, false])
  })
})

it('interpolates a uniform scale curve exactly at its rational keys and holds its ends', () => {
  const keys = [['3/2', 1_000_000], ['73/24', 1_500_000], ['9/2', 1_000_000]] as const
  const scale = keys.map(([time, multiplierMicros]) => ({ time: parseRational(time)!, multiplierMicros }))
  expect(['1/1','3/2','109/48','73/24','9/2','11/2'].map(t => scaleAt(scale, parseRational(t)!)))
    .toEqual([1,1,1.25,1.5,1,1])
  expect(scaleAt([], parseRational('73/24')!)).toBe(1)
})

it('reopens the saved scale channel without replacing the authored transform', () => {
  const media = { clipId: 'markers', sourceKind: 'MEDIA_STREAM', artifactId: 'artifact', mediaStreamId: 'stream',
    contentDigest: 'a'.repeat(64), startTime: '1/1', endTime: '6/1', trimStart: '0/1', trimEnd: '5/1',
    temporalMapping: { kind: 'CONSTANT_RATE', rate: { numerator: 1, denominator: 1 }, direction: 'FORWARD' },
    transform: { format: 'composition-transform-micro-v1', positionXMicros: 62500, positionYMicros: 50000,
      scaleXMicros: 500000, scaleYMicros: 400000, rotationMicroDegrees: 0, cropLeftMicros: 0, cropRightMicros: 1000000,
      cropTopMicros: 0, cropBottomMicros: 1000000, opacityMicros: 1000000 } }
  const animation = { automationId: 'scale-markers', targetEntityId: 'markers', parameterPath: 'transform.scaleMultiplierMicros',
    valueType: 'float', extrapolation: 'HOLD', keyframes: [
      { keyframeId: 'p1', time: '3/2', value: 1000000, interpolation: 'LINEAR' },
      { keyframeId: 'p2', time: '73/24', value: 1500000, interpolation: 'LINEAR' },
    ] }
  const [clip] = projectTimeline({ schemaVersion: 'timeline-1.0', automations: [animation],
    tracks: [{ trackId: 'trace', type: 'video', clips: [media] }] }).clips
  expect(clip.transform.scaleX).toBe(.5)
  expect(clip.transform.scaleY).toBe(.4)
  expect(clip.scaleKeys?.map(k => [formatRational(k.time), k.multiplierMicros]))
    .toEqual([['3/2', 1000000], ['73/24', 1500000]])
})

describe('audio edge envelope', () => {
  const fades = { fadeIn: t('1'), fadeOut: t('1/2') }
  it('samples the same attack after a seek and releases at the exclusive clip end', () => {
    const at = (time: string) => audioFadeEnvelope(fades, t('1'), t('5'), t(time))
    expect(at('3/2')).toEqual({ value: 0.5, attackEnd: t('2'), releaseStart: t('9/2'), releaseEnd: t('5') })
    expect(at('3').value).toBe(1)
    expect(at('19/4')).toEqual({ value: 0.5, attackEnd: null, releaseStart: null, releaseEnd: t('5') })
    expect(at('239999/48000').value).toBeCloseTo(1/24000, 15)
    expect(at('5').value).toBe(0)
  })
  it('joins equal-duration bounds without a gap and leaves disabled edges at unity', () => {
    expect(audioFadeEnvelope({ fadeIn: t('1'), fadeOut: t('3') }, t('1'), t('5'), t('2')).value).toBe(1)
    expect(audioFadeEnvelope({ fadeIn: t('0'), fadeOut: t('0') }, t('1'), t('5'), t('3')))
      .toEqual({ value: 1, attackEnd: null, releaseStart: null, releaseEnd: null })
  })
})

it('previews independent audio weights on a shared cut and never moves either authored range', () => {
  const left = projection.clips[0]
  const right = { ...projection.clips[1], start: left.end }
  const blend = { transitionId: 'blend', outgoingClipId: left.clipId, incomingClipId: right.clipId,
    duration: t('1'), outgoingHandle: true, audioCrossfade: true as const }
  const a = audioCrossfadePlacement(left, [blend]), b = audioCrossfadePlacement(right, [blend])
  expect(formatRational(left.end)).toBe('2/1')
  expect(formatRational(a.end)).toBe('3/1')
  expect(b.end).toBe(right.end)
  const ratio = (c: typeof a, start: ReturnType<typeof t>, time: string) =>
    audioFadeEnvelope(c.transitionFades, start, c.end, t(time)).value
  expect(['2','9/4','5/2','11/4','3'].map(x => ratio(a,left.start,x))).toEqual([1,.75,.5,.25,0])
  expect(['2','9/4','5/2','11/4','3'].map(x => ratio(b,right.start,x))).toEqual([0,.25,.5,.75,1])
})


it('initializes each overlapping ramp on an exact seek without flattening their product', () => {
  const incoming = { ...projection.clips[1], start: t('4'), end: t('7'),
    audioFades: { fadeIn: t('0'), fadeOut: t('5/2') } }
  const placement = audioCrossfadePlacement(incoming, [{ transitionId: 'blend', outgoingClipId: 'previous',
    incomingClipId: incoming.clipId, duration: t('1'), outgoingHandle: true, audioCrossfade: true }])
  for (const [time, weight] of [['9/2', .5], ['19/4', .675], ['39/8', .74375], ['5', .8]] as const) {
    const cut = audioFadeEnvelope(placement.transitionFades, incoming.start, placement.end, t(time))
    const edge = audioFadeEnvelope(incoming.audioFades, incoming.start, incoming.end, t(time))
    expect(cut.value * edge.value).toBeCloseTo(weight, 14)
    if (time === '19/4') {
      expect(cut.attackEnd).toEqual(t('5'))
      expect(edge.releaseEnd).toEqual(t('7'))
      expect(edge.releaseStart).toBeNull()
    }
  }
})

describe('source box blur', () => {
  it('leaves zero radius byte-identical, clamps both axes and preserves alpha', () => {
    const pixels = new Uint8ClampedArray([0, 0, 0, 1, 90, 0, 0, 2, 180, 0, 0, 3, 255, 0, 0, 4])
    const original = pixels.slice()
    applySourceBoxBlur(pixels, 2, 2, 0)
    expect(pixels).toEqual(original)
    applySourceBoxBlur(pixels, 2, 2, 1)
    expect(Array.from(pixels)).toEqual([88, 0, 0, 1, 117, 0, 0, 2, 147, 0, 0, 3, 173, 0, 0, 4])
  })
})
