import { clampTimelineTime } from './timeline-preview'
import { compare, parseRational, rational, subtract, type Rational } from './trim'

export const sourceMaskEffect = 'video.mask.source-x.v1'

export function sourceMask(parameters: Record<string, unknown>) {
  const { firstTime, firstEdgeMicros, lastTime, lastEdgeMicros } = parameters
  const start = typeof firstTime === 'string' && parseRational(firstTime)
  const end = typeof lastTime === 'string' && parseRational(lastTime)
  const isEdge = (v: unknown): v is number => typeof v === 'number' && Number.isInteger(v) && v >= 0 && v <= 1_000_000
  if (Object.keys(parameters).length !== 4 || !start || !end || start.numerator < 0n || compare(start, end) >= 0
      || !isEdge(firstEdgeMicros) || !isEdge(lastEdgeMicros)) throw new Error('Invalid source mask keys.')
  return { start, end, firstEdgeMicros, lastEdgeMicros }
}

export type SourceMask = ReturnType<typeof sourceMask>

export function retainedSourceColumns(mask: SourceMask, clipTime: Rational, width: number): number {
  const span = subtract(mask.end, mask.start)
  const elapsed = clampTimelineTime(subtract(clipTime, mask.start), span)
  const progress = rational(elapsed.numerator * span.denominator, elapsed.denominator * span.numerator)
  const edgeMicros = BigInt(mask.firstEdgeMicros) * progress.denominator
    + BigInt(mask.lastEdgeMicros - mask.firstEdgeMicros) * progress.numerator
  const numerator = BigInt(width) * edgeMicros
  const denominator = 1_000_000n * progress.denominator
  // Whole columns are inside. Include the next column only when its center is strictly inside.
  const wholeColumns = numerator / denominator
  const pastCenter = 2n * (numerator % denominator) > denominator
  return Number(wholeColumns) + Number(pastCenter)
}
