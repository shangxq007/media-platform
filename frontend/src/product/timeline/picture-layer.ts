import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { channelSegment, curveProgress, sampleChannel, type PictureChannels } from './picture-channels'
import { rational, subtract, toSeconds, type Rational } from './trim'

export type LayerStep = Extract<SemanticStep, { definitionId: 'timeline.clip.picture-layer.set' }>
export type LayerEdit = NonNullable<LayerStep['parameters']>
export type ShapeMask = Exclude<NonNullable<LayerEdit['mask']>, { shape: 'NONE' }>
export interface Layer { mask?: ShapeMask; blend: NonNullable<LayerEdit['blend']> }
export const normalLayer: Layer = { blend: 'NORMAL' }
export const maskFields = {
  MASK_CENTER_X: 'centerXMicros', MASK_CENTER_Y: 'centerYMicros', MASK_WIDTH: 'widthMicros',
  MASK_HEIGHT: 'heightMicros', MASK_ANGLE: 'angleMicroDegrees', MASK_FEATHER: 'featherMicros',
} as const
export const defaultShape: ShapeMask = { shape: 'ELLIPSE', centerXMicros: 500000, centerYMicros: 500000,
  widthMicros: 600000, heightMicros: 600000, angleMicroDegrees: 0, featherMicros: 0, inverted: false }

export function applyLayer(layer: Layer, edit: LayerEdit): Layer {
  return { blend: edit.blend ?? layer.blend, mask: edit.mask?.shape === 'NONE' ? undefined : edit.mask ?? layer.mask }
}

type Dimension = 'centerXMicros' | 'centerYMicros' | 'widthMicros' | 'heightMicros'
type SampledMask = ShapeMask & { exact?: Partial<Record<Dimension, Rational>> }

export function maskAt(mask: ShapeMask, channels: PictureChannels, local: Rational): SampledMask {
  const result: SampledMask = { ...mask }
  result.featherMicros = sampleChannel(channels.MASK_FEATHER, local, mask.featherMicros)
  for (const property of ['MASK_CENTER_X', 'MASK_CENTER_Y', 'MASK_WIDTH', 'MASK_HEIGHT', 'MASK_ANGLE'] as const) {
    const field = maskFields[property], keys = channels[property]
    if (!keys?.length) continue
    if (result.featherMicros) {
      result[field] = sampleChannel(keys, local, mask[field])
      continue
    }
    const { left, right } = channelSegment(keys, local)
    if (!right || left.easing === 'HOLD') {
      result[field] = left.value
      continue
    }
    const elapsed = subtract(local, left.time), span = subtract(right.time, left.time)
    const phase = rational(elapsed.numerator * span.denominator, elapsed.denominator * span.numerator)
    let { numerator: n, denominator: d } = phase
    if (left.easing === 'SMOOTHSTEP') {
      n = n * n * (3n * d - 2n * n)
      d = d ** 3n
    } else if (left.easing === 'CUBIC_BEZIER') {
      const progress = binaryFraction(curveProgress(toSeconds(phase), left.easing, left.controls))
      n = progress.numerator
      d = progress.denominator
    }
    const value = rational(BigInt(left.value) * d + BigInt(right.value - left.value) * n, d)
    result[field] = toSeconds(value)
    if (field !== 'angleMicroDegrees') {
      result.exact ??= {}
      result.exact[field] = value
    }
  }
  return result
}

export function applyShape(data: Uint8ClampedArray, width: number, height: number, mask: SampledMask) {
  if (!mask.featherMicros) {
    const span = hardMaskRows(mask, width, height)
    for (let y = 0; y < height; y++) {
      const [first, end] = span(y)
      const clear = (start: number, stop: number) => {
        for (let i = (y * width + start) * 4 + 3; i < (y * width + stop) * 4; i += 4) data[i] = 0
      }
      if (mask.inverted) clear(first, end)
      else { clear(0, first); clear(end, width) }
    }
    return
  }
  const cx = mask.centerXMicros * width / 1e6, cy = mask.centerYMicros * height / 1e6
  const rx = mask.widthMicros * width / 2e6, ry = mask.heightMicros * height / 2e6
  const theta = mask.angleMicroDegrees / 1e6 * Math.PI / 180
  const quarter = mask.angleMicroDegrees / 90e6
  const c = Number.isInteger(quarter) ? Math.round(Math.cos(theta)) : Math.cos(theta)
  const s = Number.isInteger(quarter) ? Math.round(Math.sin(theta)) : Math.sin(theta)
  const feather = mask.featherMicros * Math.min(width, height) / 1e6
  for (let y = 0, i = 3; y < height; y++) {
    const dy = y + .5 - cy
    for (let x = 0; x < width; x++, i += 4) {
      const dx = x + .5 - cx
      const u = c * dx + s * dy, v = c * dy - s * dx
      const distance = mask.shape === 'RECTANGLE' ? Math.min(rx - Math.abs(u), ry - Math.abs(v))
        : (1 - Math.sqrt((u / rx) ** 2 + (v / ry) ** 2)) * Math.min(rx, ry)
      const coverage = Math.max(0, Math.min(1, .5 + distance / feather))
      data[i] = Math.round(data[i] * (mask.inverted ? 1 - coverage : coverage))
    }
  }
}

// Recover every bit of the finite binary64 value, including a nextafter neighbour.
function binaryFraction(value: number): Rational {
  if (Number.isInteger(value)) return { numerator: BigInt(value), denominator: 1n }
  const [whole, fraction] = Math.abs(value).toString(2).split('.')
  const magnitude = BigInt('0b' + whole + fraction)
  return { numerator: value < 0 ? -magnitude : magnitude, denominator: 1n << BigInt(fraction.length) }
}

function floorDiv(n: bigint, d: bigint) {
  return n < 0n ? -((-n + d - 1n) / d) : n / d
}

function integerRoot(n: bigint) {
  if (n < 2n) return n
  let r = 1n << BigInt(Math.ceil(n.toString(2).length / 2))
  for (;;) {
    const next = (r + n / r) / 2n
    if (next >= r) return r
    r = next
  }
}

// Reduce to an octant. Identical binary64 operations in BMF avoid platform libm
// differences. Only the direction matters: the predicates normalize its length exactly.
function hardDirection(angle: number) {
  const quarter = Math.floor(angle / 90e6 + .5)
  const offset = angle - quarter * 90e6
  const radians = offset * (Math.PI / 180e6)
  const squared = -radians * radians
  let c = 1, s = radians, ct = 1, st = radians
  for (let k = 2; k <= 20; k += 2) {
    ct *= squared / ((k - 1) * k)
    st *= squared / (k * (k + 1))
    c += ct
    s += st
  }
  if (Math.abs(offset) === 45e6) s = Math.sign(offset) * c
  return [[c, s], [-s, c], [-c, -s], [s, -c]][((quarter % 4) + 4) % 4]
}

// Project a source row onto the two mask axes. After clearing denominators both
// strict inequalities have integer operands. Each convex shape retains one span.
function hardMaskRows(mask: SampledMask, width: number, height: number) {
  const dimensions = (['centerXMicros', 'centerYMicros', 'widthMicros', 'heightMicros'] as const)
    .map(key => mask.exact?.[key] ?? binaryFraction(mask[key]))
  const scale = dimensions.reduce((d, value) => d * value.denominator, 1n)
  const [cx, cy, w, h] = dimensions.map(v => v.numerator * (scale / v.denominator))
  const [cosine, sine] = hardDirection(mask.angleMicroDegrees).map(binaryFraction)
  const c = cosine.numerator * sine.denominator, s = sine.numerator * cosine.denominator
  const step = 2000000n * scale, dx = step / 2n - 2n * BigInt(width) * cx
  const dy = step / 2n - 2n * BigInt(height) * cy
  const rx = BigInt(width) * w, ry = BigInt(height) * h, norm = c * c + s * s
  const u0 = c * dx + s * dy, v0 = c * dy - s * dx
  const ux = c * step, vx = -s * step
  const clamp = (x: bigint) => Math.max(0, Math.min(width, Number(x)))
  const empty = [0, 0]
  // Integer interval satisfying |a*x + b| <= limit.
  const interval = (a: bigint, b: bigint, limit: bigint) => {
    if (a === 0n) return b >= -limit && b <= limit ? [0, width] : empty
    if (a < 0n) { a = -a; b = -b }
    return [clamp(-floorDiv(limit + b, a)), clamp(floorDiv(limit - b, a) + 1n)]
  }
  if (mask.shape === 'RECTANGLE') {
    const ru = integerRoot(rx * rx * norm - 1n), rv = integerRoot(ry * ry * norm - 1n)
    return (row: number) => {
      const y = BigInt(row)
      const u = interval(ux, u0 - vx * y, ru), v = interval(vx, v0 + ux * y, rv)
      const first = Math.max(u[0], v[0]), end = Math.min(u[1], v[1])
      return first < end ? [first, end] : empty
    }
  }
  const a = ux * ry, b = vx * rx, length = a * a + b * b
  const bound = length * rx * rx * ry * ry * norm
  return (row: number) => {
    const y = BigInt(row)
    const u = (u0 - vx * y) * ry, v = (v0 + ux * y) * rx
    const cross = a * v - b * u, remaining = bound - cross * cross
    if (remaining <= 0n) return empty
    return interval(length, a * u + b * v, integerRoot(remaining - 1n))
  }
}
