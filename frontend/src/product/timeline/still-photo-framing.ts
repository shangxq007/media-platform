import type { CompositionAspectRatio } from '../../contracts/app/composition-aspect'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { scaleMultiplierBounds, videoTransformParameters, type ProjectedClip, type ProjectedVideoTransform, type PositionKey, type ScaleKey } from './timeline-projection'
import { add, formatRational, rational, subtract, type Rational } from './trim'

export interface PhotoFrame {
  x: string
  y: string
  zoom: string
}

/** Null is an untouched endpoint, not a request to centre the default focus. */
export type PhotoEndpoints = readonly [PhotoFrame | null, PhotoFrame | null]

export interface FramingMotion {
  revisionId: string
  clipId: string
  position: readonly PositionKey[]
  scale: readonly ScaleKey[]
}

const unit = 1_000_000
const plane = (aspect: CompositionAspectRatio) => aspect.numerator / aspect.denominator

function axes(t: ProjectedVideoTransform, aspect: CompositionAspectRatio, zoom: number) {
  const w = plane(aspect)
  const a = t.rotationDegrees * Math.PI / 180, c = Math.cos(a), s = Math.sin(a)
  const dw = w * t.scaleX * zoom, dh = t.scaleY * zoom
  const rw = Math.abs(dw * c) + Math.abs(dh * s), rh = Math.abs(dw * s) + Math.abs(dh * c)
  return { w, c, s, dw, dh, rw, rh }
}

export function photoFrames(clip: ProjectedClip, fps: number): [Rational, Rational] | null {
  const duration = subtract(clip.end, clip.start)
  const n = duration.numerator * BigInt(fps), d = duration.denominator
  const last = (n + d - 1n) / d - 1n
  return last > 0n ? [clip.start, add(clip.start, rational(last, BigInt(fps)))] : null
}

export function initialPhotoFrame(t: ProjectedVideoTransform, aspect: CompositionAspectRatio): PhotoFrame {
  // Seed the controls for an explicit edit. If the canvas centre falls outside
  // the crop, this clamped focus cannot describe the authored placement.
  const { w, c, s, dw, dh, rw, rh } = axes(t, aspect, 1)
  const dx = w / 2 - (t.positionX * w + rw / 2), dy = 0.5 - (t.positionY + rh / 2)
  const u = (dx * c + dy * s) / dw + 0.5, v = (dy * c - dx * s) / dh + 0.5
  const point = (start: number, end: number, position: number) =>
    String(Number(((start + (end - start) * Math.max(0, Math.min(1, position))) * 100).toFixed(6)))
  return { x: point(t.cropLeft, t.cropRight, u), y: point(t.cropTop, t.cropBottom, v), zoom: '1' }
}

export function solvePhotoFrame(t: ProjectedVideoTransform, aspect: CompositionAspectRatio, frame: PhotoFrame) {
  if (![frame.x, frame.y, frame.zoom].every(value => /^\d+(?:\.\d{1,6})?$/.test(value.trim()))) return null
  const x = Number(frame.x) / 100, y = Number(frame.y) / 100
  const scale = Math.round(Number(frame.zoom) * unit)
  const allowed = scaleMultiplierBounds(t)
  if (scale < allowed.min || scale > allowed.max || x < t.cropLeft || x > t.cropRight || y < t.cropTop || y > t.cropBottom) return null
  const { w, c, s, dw, dh, rw, rh } = axes(t, aspect, scale / unit)
  const dx = ((x - t.cropLeft) / (t.cropRight - t.cropLeft) - 0.5) * dw
  const dy = ((y - t.cropTop) / (t.cropBottom - t.cropTop) - 0.5) * dh
  const posX = Math.round(unit * (w / 2 - rw / 2 - (dx * c - dy * s)) / w)
  const posY = Math.round(unit * (0.5 - rh / 2 - (dx * s + dy * c)))
  if (Math.max(Math.abs(posX), Math.abs(posY)) > 16 * unit) return null
  return { xMicros: posX, yMicros: posY, multiplierMicros: scale }
}

export function photoMotion(
  clip: ProjectedClip, aspect: CompositionAspectRatio, head: string,
  frames: [Rational, Rational], poses: PhotoEndpoints,
): { draw: FramingMotion; steps: [SemanticStep, SemanticStep] } | null {
  const { positionXMicros: xMicros, positionYMicros: yMicros } = videoTransformParameters(clip.transform)
  const authored = { xMicros, yMicros, multiplierMicros: unit }
  const [start, end] = poses.map(pose => pose === null ? authored : solvePhotoFrame(clip.transform, aspect, pose))
  if (!start || !end) return null
  const target = { clipId: clip.clipId }
  const position = [start, end].map(({ xMicros, yMicros }, i) => ({ time: frames[i], xMicros, yMicros }))
  const scale = [start, end].map(({ multiplierMicros }, i) => ({ time: frames[i], multiplierMicros }))
  return { draw: { revisionId: head, clipId: clip.clipId, position, scale }, steps: [
    { definitionId: 'timeline.clip.position.keyframes.set', target,
      parameters: { keys: position.map(k => ({ ...k, time: formatRational(k.time) })) } },
    { definitionId: 'timeline.clip.scale.keyframes.set', target,
      parameters: { keys: scale.map(k => ({ ...k, time: formatRational(k.time) })) } },
  ] }
}

type PhotoPlacement = Extract<SemanticStep, { definitionId: 'timeline.media-clip.add' }>['parameters']

/** Initial fit is a normal authored transform, not a new renderer or clip type. */
export function photoPlacement(parameters: PhotoPlacement, sourceAspect: string, canvas: CompositionAspectRatio):
  [SemanticStep, SemanticStep] {
  const [width, height] = sourceAspect.split(':').map(Number)
  const relative = width / height / plane(canvas)
  const scaleXMicros = Math.max(1, Math.round(unit * Math.min(1, relative)))
  const scaleYMicros = Math.max(1, Math.round(unit * Math.min(1, 1 / relative)))
  return [{ definitionId: 'timeline.media-clip.add', parameters },
    { definitionId: 'timeline.clip.transform.set', target: { clipId: parameters.clipId },
      parameters: { format: 'composition-transform-micro-v1',
        positionXMicros: Math.floor((unit - scaleXMicros) / 2), positionYMicros: Math.floor((unit - scaleYMicros) / 2),
        scaleXMicros, scaleYMicros, rotationMicroDegrees: 0, cropLeftMicros: 0, cropRightMicros: unit,
        cropTopMicros: 0, cropBottomMicros: unit, opacityMicros: unit } }]
}
