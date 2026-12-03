import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import type { ProjectedClip, ProjectedVideoTransform } from './timeline-projection'
import { compare, formatRational, parseRational, subtract, toSeconds, type Rational } from './trim'

export type PictureStep = Extract<SemanticStep, { definitionId: 'timeline.clip.picture-channels.set' }>
export type Channel = PictureStep['parameters']['channels'][number]
export type Property = Channel['property']
export type WireKey = Channel['keys'][number]
export type Mode = NonNullable<WireKey['easing']>
export type Controls = NonNullable<WireKey['controls']>
export type PictureKey = Omit<WireKey, 'time'> & { time: Rational }
export type PictureChannels = Partial<Record<Property, PictureKey[]>>
export type PictureDraft = { revisionId: string; clipId: string; channels: PictureChannels }
export const paths: Record<Property, string> = {
  POSITION_X: 'transform.positionXMicros', POSITION_Y: 'transform.positionYMicros', ZOOM: 'transform.scaleMultiplierMicros',
  SCALE_X: 'transform.scaleXMicros', SCALE_Y: 'transform.scaleYMicros', ROTATION: 'transform.rotationMicroDegrees', OPACITY: 'opacity',
  MASK_CENTER_X: 'mask.v1.centerXMicros', MASK_CENTER_Y: 'mask.v1.centerYMicros', MASK_WIDTH: 'mask.v1.widthMicros',
  MASK_HEIGHT: 'mask.v1.heightMicros', MASK_ANGLE: 'mask.v1.angleMicroDegrees', MASK_FEATHER: 'mask.v1.featherMicros',
}
export const defaultControls: Controls = { x1: 250000, y1: 100000, x2: 250000, y2: 1000000 }
export const properties = Object.keys(paths) as Property[]

export function validControls(c: Controls) {
  return Object.values(c).every(n => Number.isInteger(n) && n >= 0 && n <= 1e6) && c.x1 <= c.x2
}

export function curveProgress(elapsed: number, mode: Mode = 'LINEAR', controls?: Controls) {
  if (elapsed <= 0) return 0
  if (elapsed >= 1) return 1
  if (mode === 'HOLD') return 0
  if (mode === 'LINEAR') return elapsed
  if (mode === 'SMOOTHSTEP') return elapsed * elapsed * (3 - 2 * elapsed)
  if (!controls || !validControls(controls)) throw new Error('Invalid Bézier controls')
  const cubic = (u: number, a: number, b: number) => {
    const v = 1 - u
    return u * (3 * v * (v * a + u * b) / 1e6 + u * u)
  }
  let low = 0, high = 1
  for (let i = 0; i < 56; i++) {
    const u = (low + high) / 2
    if (cubic(u, controls.x1, controls.x2) < elapsed) low = u
    else high = u
  }
  return cubic((low + high) / 2, controls.y1, controls.y2)
}

export function channelSegment(keys: readonly PictureKey[], local: Rational) {
  const i = keys.findIndex(k => compare(k.time, local) >= 0)
  if (i < 0) return { left: keys[keys.length - 1] }
  const right = keys[i]
  if (i === 0 || compare(local, right.time) === 0) return { left: right }
  return { left: keys[i - 1], right }
}

export function sampleChannel(keys: readonly PictureKey[] | undefined, local: Rational, fallback: number) {
  if (!keys?.length) return fallback
  const { left, right } = channelSegment(keys, local)
  if (!right) return left.value
  const elapsed = toSeconds(subtract(local, left.time)) / toSeconds(subtract(right.time, left.time))
  return left.value + (right.value - left.value) * curveProgress(elapsed, left.easing, left.controls)
}

export function poseAtLocal(t: ProjectedVideoTransform, channels: PictureChannels, time: Rational): ProjectedVideoTransform {
  const at = (p: Property, base: number) => sampleChannel(channels[p], time, base * 1e6) / 1e6
  const zoom = at('ZOOM', 1)
  return { ...t, positionX: at('POSITION_X', t.positionX), positionY: at('POSITION_Y', t.positionY),
    scaleX: at('SCALE_X', t.scaleX) * zoom, scaleY: at('SCALE_Y', t.scaleY) * zoom,
    rotationDegrees: at('ROTATION', t.rotationDegrees), opacity: sampleChannel(channels.OPACITY, time, t.opacity) }
}

export function readChannels(clip: ProjectedClip): PictureChannels {
  if (clip.pictureChannels) return clip.pictureChannels
  const local = (time: Rational) => subtract(time, clip.start)
  const result: PictureChannels = {}
  for (const axis of ['POSITION_X', 'POSITION_Y'] as const) if (clip.positionKeys) {
    result[axis] = clip.positionKeys.map(k => ({ time: local(k.time), value: axis === 'POSITION_X' ? k.xMicros : k.yMicros, easing: k.easing }))
  }
  if (clip.scaleKeys) result.ZOOM = clip.scaleKeys.map(k => ({ time: local(k.time), value: k.multiplierMicros, easing: k.easing }))
  const o = clip.opacityKeys
  if (o) result.OPACITY = [{ time: o.firstTime, value: o.firstValue }, ...o.interiorKeys ?? [],
    { time: o.lastTime, value: o.lastValue }].map(k => ({ ...k, time: local(k.time) }))
  return result
}

export function bounds(property: Property, t: ProjectedVideoTransform): [number, number] {
  switch (property) {
    case 'MASK_WIDTH': case 'MASK_HEIGHT': return [1, 16e6]
    case 'MASK_FEATHER': return [0, 500000]
    case 'MASK_ANGLE': return [-3600e6, 3600e6]
    case 'MASK_CENTER_X': case 'MASK_CENTER_Y':
    case 'POSITION_X': case 'POSITION_Y': return [-16e6, 16e6]
    case 'SCALE_X': case 'SCALE_Y': return [1, 10e6]
    case 'ROTATION': return [-3600e6, 3600e6]
    case 'OPACITY': return [0, 1]
    case 'ZOOM': return [Math.ceil(1e6 / Math.min(Math.round(t.scaleX * 1e6), Math.round(t.scaleY * 1e6))),
      Math.floor(10e12 / Math.max(Math.round(t.scaleX * 1e6), Math.round(t.scaleY * 1e6)))]
  }
}

export function validateChannels(channels: PictureChannels, clip: ProjectedClip) {
  if (channels.ZOOM?.length && (channels.SCALE_X?.length || channels.SCALE_Y?.length)) {
    throw new Error('Convert uniform zoom to axis keys, or explicitly clear the conflicting scale channels.')
  }
  for (const property of properties) {
    const keys = channels[property] ?? []
    const [min, max] = bounds(property, clip.transform)
    if (property.startsWith('MASK_') && keys.length && !clip.layer?.mask) throw new Error('Set a shape before editing mask keys.')
    if (keys.length > 16) throw new Error(property + ' exceeds sixteen keys.')
    keys.forEach((k, i) => {
      if (k.time.numerator < 0n || k.time.numerator > 9223372036854775807n || k.time.denominator > 9223372036854775807n
        || compare(k.time, subtract(clip.end, clip.start)) >= 0 || i && compare(keys[i-1].time, k.time) >= 0) {
        throw new Error(property + ' needs unique, increasing times inside the clip.')
      }
      if (!Number.isFinite(k.value) || k.value < min || k.value > max || property !== 'OPACITY' && !Number.isSafeInteger(k.value)) {
        throw new Error(property + ' value outside its precision or range.')
      }
      if (k.easing === 'CUBIC_BEZIER' ? !k.controls || !validControls(k.controls) : k.controls !== undefined) throw new Error(property + ' has invalid handles.')
      if (i === keys.length - 1 && k.easing && k.easing !== 'LINEAR') throw new Error(property + ' last key has no interval.')
    })
  }
}

type Saved = Record<string, unknown>
export function projectPictureChannels(clip: ProjectedClip, curves: Saved[], opacityId?: unknown) {
  const bound = curves.filter(c => properties.some(p => paths[p] === c.parameterPath
    && c.targetEntityId === (p.startsWith('MASK_') ? 'picture-layer-' + clip.clipId : p === 'OPACITY' ? opacityId : clip.clipId)))
  const independent = bound.some(c => c.valueType === 'picture-scalar-local-v1')
    || bound.filter(c => c.parameterPath === paths.POSITION_X || c.parameterPath === paths.POSITION_Y).length === 1
  if (!independent) return null
  const channels: PictureChannels = {}
  for (const c of bound) {
    const p = properties.find(k => paths[k] === c.parameterPath)!
    if (channels[p] || c.extrapolation !== 'HOLD' || !['float','picture-scalar-local-v1'].includes(String(c.valueType))
      || !Array.isArray(c.keyframes) || c.keyframes.length < 1) throw new Error('Invalid ' + p + ' channel.')
    channels[p] = c.keyframes.map((k: Saved) => {
      const time = typeof k.time === 'string' && parseRational(k.time)
      if (!time || typeof k.value !== 'number') throw new Error('Invalid ' + p + ' key.')
      const [mode, ...coords] = String(k.interpolation).split(':')
      if (!['LINEAR','HOLD','SMOOTHSTEP','CUBIC_BEZIER'].includes(mode)
        || coords.length !== (mode === 'CUBIC_BEZIER' ? 4 : 0) || coords.some(n => !/^(0|[1-9]\d{0,6})$/.test(n))) throw new Error('Invalid interval encoding.')
      const [x1, y1, x2, y2] = coords.map(Number)
      return { time: c.valueType === 'float' ? subtract(time, clip.start) : time, value: k.value, easing: mode as Mode,
        ...(coords.length ? { controls: { x1, y1, x2, y2 } } : {}) }
    })
  }
  validateChannels(channels, clip)
  return { channels, bound }
}

export function wireChannel(property: Property, keys: PictureKey[]): Channel {
  return { property, keys: keys.map(k => ({ time: formatRational(k.time), value: k.value,
    ...(k.easing && k.easing !== 'LINEAR' ? { easing: k.easing } : {}), ...(k.controls ? { controls: k.controls } : {}) })) }
}
