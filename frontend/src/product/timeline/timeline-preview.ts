import { easedKeyframeProgress } from './photo-keyframe-easing'
/**
 * Read-only Timeline media-preview helpers. Preview is a derived view of the canonical snapshot;
 * this module never mutates the Timeline or performs a write.
 */
import { add, compare, multiply, rational, subtract, toSeconds, ZERO, type Rational } from './trim'
import type { PositionKey, ProjectedAudioFades, ProjectedClip, ProjectedTransition, ProjectedVideoTransform, ScaleKey, TimelineProjection } from './timeline-projection'

export function timelineDuration(projection: TimelineProjection): Rational {
  let end: Rational = { numerator: 0n, denominator: 1n }
  for (const clip of projection.clips) if (compare(clip.end, end) > 0) end = clip.end
  return end
}

/** All video clips covering a Timeline time, bottom-to-top in canonical layer order. */
export function activeClipsAt(projection: TimelineProjection, timelineTime: Rational): ProjectedClip[] {
  const active: ProjectedClip[] = []
  for (const track of projection.tracks) {
    if (track.type !== 'VIDEO') continue
    const clip = track.clips.find(item =>
      compare(timelineTime, item.start) >= 0 && compare(timelineTime, item.end) < 0)
    if (clip) {
      const blend = transitionForIncoming(projection, clip.clipId)
      if (blend?.outgoingHandle && compare(timelineTime, add(clip.start, blend.duration)) < 0) {
        const outgoing = track.clips.find(c => c.clipId === blend.outgoingClipId)
        if (outgoing) active.push(outgoing)
      }
      active.push(clip)
    }
  }
  return active
}

/** The canonical video transition whose incoming clip is this clip, if any. */
export function transitionForIncoming(projection: TimelineProjection, clipId: string): ProjectedTransition | null {
  const matches = projection.transitions.filter(transition => !transition.audioCrossfade && transition.incomingClipId === clipId)
  if (matches.length > 1) throw new Error('Conflicting incoming Timeline transitions')
  return matches[0] ?? null
}

/** Number of output pixel centers strictly inside the reveal measured from its starting edge. */
export function wipeEdge(width: number, time: Rational, cut: Rational, duration: Rational,
  curve: import('./timeline-projection').WipeCurve = 'LINEAR'): number {
  const { numerator, denominator } = pictureProgress(time, cut, duration, curve)
  const pixels = BigInt(width) * numerator
  return Number((2n * pixels + denominator - 1n) / (2n * denominator))
}

/** Apply the curve to the exact elapsed fraction. Source time is independent of this progress. */
function pictureProgress(time: Rational, cut: Rational, duration: Rational,
  curve: import('./timeline-projection').WipeCurve): Rational {
  const elapsed = subtract(time, cut)
  if (elapsed.numerator <= 0n) return ZERO
  if (compare(elapsed, duration) >= 0) return { numerator: 1n, denominator: 1n }
  const n = elapsed.numerator * duration.denominator
  const d = elapsed.denominator * duration.numerator
  return curve === 'SMOOTHSTEP'
    ? { numerator: n * n * (3n * d - 2n * n), denominator: d * d * d }
    : { numerator: n, denominator: d }
}

/** Output-space displacements of the two participants during the half-open push. */
export function pushOffsetsAt(projection: TimelineProjection, time: Rational, width: number, height: number) {
  const offsets: Partial<Record<string, { x: number; y: number }>> = Object.create(null)
  for (const transition of projection.transitions) {
    if (!transition.pushDirection) continue
    const incoming = projection.clips.find(clip => clip.clipId === transition.incomingClipId)
    if (!incoming || compare(time, incoming.start) < 0 || compare(time, add(incoming.start, transition.duration)) >= 0) continue
    const progress = toSeconds(pictureProgress(time, incoming.start, transition.duration, transition.wipeCurve ?? 'LINEAR'))
    const direction = transition.pushDirection
    const axis = direction === 'UP' || direction === 'DOWN' ? 'y' : 'x'
    const signedExtent = (axis === 'y' ? height : width) * (direction === 'LEFT' || direction === 'UP' ? -1 : 1)
    const move = (id: string, displacement: number) => {
      const offset = offsets[id] ??= { x: 0, y: 0 }
      offset[axis] += displacement
    }
    move(transition.outgoingClipId, signedExtent * progress)
    move(transition.incomingClipId, signedExtent * (progress - 1))
  }
  return offsets
}

/** Complementary canvas regions. The authored alpha of each clip is composited over the lower tracks. */
export function wipeRegionsAt(projection: TimelineProjection, time: Rational, width: number, height: number) {
  const regions: Partial<Record<string, { x: number; y: number; width: number; height: number }>> = Object.create(null)
  for (const transition of projection.transitions) {
    if (!transition.wipeDirection) continue
    const incoming = projection.clips.find(clip => clip.clipId === transition.incomingClipId)
    if (!incoming || compare(time, incoming.start) < 0 || compare(time, add(incoming.start, transition.duration)) >= 0) continue
    const { wipeDirection } = transition
    const vertical = wipeDirection === 'TOP_TO_BOTTOM' || wipeDirection === 'BOTTOM_TO_TOP'
    const reverse = wipeDirection === 'RIGHT_TO_LEFT' || wipeDirection === 'BOTTOM_TO_TOP'
    const extent = vertical ? height : width
    const revealed = wipeEdge(extent, time, incoming.start, transition.duration, transition.wipeCurve)
    const rectangle = (offset: number, length: number) => vertical
      ? { x: 0, y: offset, width, height: length }
      : { x: offset, y: 0, width: length, height }
    regions[transition.incomingClipId] = rectangle(reverse ? extent - revealed : 0, revealed)
    regions[transition.outgoingClipId] = rectangle(reverse ? 0 : revealed, extent - revealed)
  }
  return regions
}

/** The topmost video clip covering a Timeline time, or null for a video gap. */
export function activeClipAt(projection: TimelineProjection, timelineTime: Rational): ProjectedClip | null {
  return activeClipsAt(projection, timelineTime).length ? activeClipsAt(projection, timelineTime)[activeClipsAt(projection, timelineTime).length - 1] : null
}

/**
 * Source-media time for a Timeline time. Mirrors the canonical constant-rate mapping:
 * FORWARD trimStart + offset*rate; REVERSE trimEnd - offset*rate.
 */
export function sourceTimeAt(clip: ProjectedClip, timelineTime: Rational): Rational {
  if (clip.freezePosition) return clip.freezePosition
  const offset = subtract(timelineTime, clip.start)
  const delta = multiply(offset, clip.rate)
  return clip.direction === 'REVERSE' ? subtract(clip.sourceEnd, delta) : add(clip.sourceStart, delta)
}

/** Clamp a requested Timeline time into [0, duration]. */
export function clampTimelineTime(time: Rational, duration: Rational): Rational {
  if (compare(time, { numerator: 0n, denominator: 1n }) < 0) return { numerator: 0n, denominator: 1n }
  return compare(time, duration) > 0 ? duration : time
}

/** Use the native control's actual decimal serialization rather than flooring a Number. */
export function decimalCursor(value: string): Rational | null {
  const match = /^(\d+)(?:\.(\d+))?(?:e([+-]?\d+))?$/i.exec(value)
  if (!match || value.length > 64 || Math.abs(Number(match[3] ?? 0)) > 324) return null
  const fraction = match[2] ?? ''
  const exponent = Number(match[3] ?? 0) - fraction.length
  const digits = BigInt(match[1] + fraction)
  return exponent < 0 ? rational(digits, 10n ** BigInt(-exponent))
    : { numerator: digits * 10n ** BigInt(exponent), denominator: 1n }
}

const binary = new DataView(new ArrayBuffer(8))

/** A continuous hardware clock produces doubles, not frame identities. Preserve its exact side of a cut. */
export function clockCursor(seconds: number): Rational {
  if (seconds <= 0) return ZERO
  binary.setFloat64(0, seconds)
  const bits = binary.getBigUint64(0)
  const encodedExponent = Number(bits >> 52n) & 0x7ff
  const fraction = bits & ((1n << 52n) - 1n)
  const significand = encodedExponent ? (1n << 52n) + fraction : fraction
  const exponent = (encodedExponent || 1) - 1075
  return exponent < 0 ? rational(significand, 1n << BigInt(-exponent))
    : { numerator: significand << BigInt(exponent), denominator: 1n }
}

export function positionAt(keys: readonly PositionKey[] | undefined, time: Rational, t: ProjectedVideoTransform) {
  if (!keys?.length) return { positionX: t.positionX, positionY: t.positionY }
  const index = keys.findIndex(k => compare(time, k.time) <= 0)
  const right = index < 0 ? keys[keys.length - 1] : keys[index]
  const left = index <= 0 ? right : keys[index - 1]
  const phase = left === right ? 0 : easedKeyframeProgress(
    toSeconds(subtract(time, left.time)) / toSeconds(subtract(right.time, left.time)), left.easing)
  return { positionX: (left.xMicros + (right.xMicros - left.xMicros) * phase) / 1e6,
    positionY: (left.yMicros + (right.yMicros - left.yMicros) * phase) / 1e6 }
}

/** Evaluate the uniform multiplier at the same exact cursor used by the clip. */
export function scaleAt(keys: readonly ScaleKey[] | undefined, time: Rational): number {
  if (!keys?.length) return 1
  const index = keys.findIndex(key => compare(time, key.time) <= 0)
  const right = index < 0 ? keys[keys.length - 1] : keys[index]
  const left = index <= 0 ? right : keys[index - 1]
  const fraction = left === right ? 0 : toSeconds(subtract(time, left.time)) / toSeconds(subtract(right.time, left.time))
  return (left.multiplierMicros + easedKeyframeProgress(fraction, left.easing) * (right.multiplierMicros - left.multiplierMicros)) / 1_000_000
}

/** Schedule the edge envelope separately from manual gain so their product is exact. */
export function audioFadeEnvelope(fades: ProjectedAudioFades, start: Rational, end: Rational, first: Rational) {
  const attackEnd = add(start, fades.fadeIn)
  const releaseStart = subtract(end, fades.fadeOut)
  const attacking = fades.fadeIn.numerator > 0n && compare(first, attackEnd) < 0
  const releasing = fades.fadeOut.numerator > 0n && compare(first, releaseStart) >= 0
  const value = attacking ? toSeconds(subtract(first, start)) / toSeconds(fades.fadeIn)
    : releasing ? toSeconds(subtract(end, first)) / toSeconds(fades.fadeOut) : 1
  return { value, attackEnd: attacking ? attackEnd : null,
    releaseStart: fades.fadeOut.numerator > 0n && compare(first, releaseStart) < 0 ? releaseStart : null,
    releaseEnd: fades.fadeOut.numerator > 0n ? end : null }
}

/** Playback-only projection. Shared-cut audio fades extend A's pinned source,
 * without modifying any canonical range, route or manual key.
 */
export function audioCrossfadePlacement(clip: ProjectedClip, transitions: readonly ProjectedTransition[]) {
  const incoming = transitions.find(t => t.audioCrossfade && t.incomingClipId === clip.clipId)
  const outgoing = transitions.find(t => t.audioCrossfade && t.outgoingClipId === clip.clipId)
  return {
    end: outgoing ? add(clip.end, outgoing.duration) : clip.end,
    transitionFades: { fadeIn: incoming?.duration ?? ZERO, fadeOut: outgoing?.duration ?? ZERO },
  }
}


/** Separable source-raster box blur. Replicate edges and round half-up per pass, as in BMF. */
export function applySourceBoxBlur(rgba: Uint8ClampedArray, width: number, height: number, radius: number) {
  if (!radius || width < 1 || height < 1) return
  const horizontal = new Uint8ClampedArray(rgba.length)
  const span = radius * 2 + 1
  function pass(src: Uint8ClampedArray, dst: Uint8ClampedArray, lines: number, length: number,
    lineStride: number, pixelStride: number) {
    for (let line = 0; line < lines; line++) {
      const start = line * lineStride
      const at = (index: number) => start + Math.min(length - 1, Math.max(0, index)) * pixelStride
      let red = 0, green = 0, blue = 0
      for (let i = -radius; i <= radius; i++) {
        const p = at(i)
        red += src[p]; green += src[p + 1]; blue += src[p + 2]
      }
      for (let i = 0, dstIndex = start; i < length; i++, dstIndex += pixelStride) {
        dst[dstIndex] = Math.floor((red + radius) / span)
        dst[dstIndex + 1] = Math.floor((green + radius) / span)
        dst[dstIndex + 2] = Math.floor((blue + radius) / span)
        const leave = at(i - radius), enter = at(i + radius + 1)
        red += src[enter] - src[leave]
        green += src[enter + 1] - src[leave + 1]
        blue += src[enter + 2] - src[leave + 2]
      }
    }
  }
  pass(rgba, horizontal, height, width, 4 * width, 4)
  pass(horizontal, rgba, width, height, 4, 4 * width)
}
