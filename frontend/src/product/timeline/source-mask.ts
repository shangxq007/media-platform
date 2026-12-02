import { clampTimelineTime } from './timeline-preview'
import { compare, parseRational, rational, subtract, type Rational } from './trim'

export const sourceMaskEffect = 'video.mask.source-x.v1'

export function sourceMask(parameters: Record<string, unknown>) {
  const { firstTime, firstEdgeMicros, lastTime, lastEdgeMicros, featherWidthMicros = 0 } = parameters
  const featherPresent = Object.prototype.hasOwnProperty.call(parameters, "featherWidthMicros")
  const start = typeof firstTime === 'string' && parseRational(firstTime)
  const end = typeof lastTime === 'string' && parseRational(lastTime)
  const isEdge = (v: unknown): v is number => typeof v === 'number' && Number.isInteger(v) && v >= 0 && v <= 1_000_000
  if (Object.keys(parameters).length !== (featherPresent ? 5 : 4) || !start || !end || start.numerator < 0n || compare(start, end) >= 0
      || !isEdge(firstEdgeMicros) || !isEdge(lastEdgeMicros) || !isEdge(featherWidthMicros) || featherWidthMicros > 500_000)
    throw new Error('Invalid source mask keys or feather width.')
  return { start, end, firstEdgeMicros, lastEdgeMicros, featherWidthMicros }
}

export type SourceMask = ReturnType<typeof sourceMask>

function edgeAt(mask: SourceMask, clipTime: Rational) {
  const span = subtract(mask.end, mask.start)
  const elapsed = clampTimelineTime(subtract(clipTime, mask.start), span)
  const progress = rational(elapsed.numerator * span.denominator, elapsed.denominator * span.numerator)
  const edgeMicros = BigInt(mask.firstEdgeMicros) * progress.denominator
    + BigInt(mask.lastEdgeMicros - mask.firstEdgeMicros) * progress.numerator
  return rational(edgeMicros, 1_000_000n * progress.denominator)
}

export function retainedSourceColumns(mask: SourceMask, clipTime: Rational, width: number): number {
  const edge = edgeAt(mask, clipTime)
  const numerator = BigInt(width) * edge.numerator
  const denominator = edge.denominator
  // Whole columns are inside. Include the next column only when its center is strictly inside.
  const wholeColumns = numerator / denominator
  const pastCenter = 2n * (numerator % denominator) > denominator
  return Number(wholeColumns) + Number(pastCenter)
}


/** Byte coverage at the centers of the original picture pixels. Null is the hard-edge fast path. */
export function sourceFeatherColumns(mask: SourceMask, clipTime: Rational, width: number): Uint8ClampedArray | null {
  if (!mask.featherWidthMicros) return null
  const edge = edgeAt(mask, clipTime)
  const size = BigInt(width)
  const base = edge.denominator * 2_000_000n
  const center = edge.numerator * 2_000_000n
  const requested = BigInt(mask.featherWidthMicros) * edge.denominator
  const half = [requested, center, base - center].reduce((a, b) => a < b ? a : b)
  if (half === 0n) return null
  const denominator = 4n * size * half
  let numerator = 2n * size * (center + half) - base
  const columns = new Uint8ClampedArray(width)
  for (let x = 0; x < width; x++, numerator -= 2n * base) {
    columns[x] = numerator <= 0n ? 0 : numerator >= denominator ? 255
      : Number((255n * numerator + denominator / 2n) / denominator)
  }
  return columns
}
