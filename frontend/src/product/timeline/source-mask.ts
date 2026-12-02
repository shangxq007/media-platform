import { compare, parseRational, subtract, toSeconds, type Rational } from './trim'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'

export const sourceMaskEffect = 'video.mask.source-x.v1'
export type MaskParameters = Extract<SemanticStep, { definitionId: 'timeline.clip.mask.set' }>['parameters']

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

export function sourceMaskEdge(mask: SourceMask, clipTime: Rational) {
  if (compare(clipTime, mask.start) <= 0) return mask.firstEdgeMicros / 1_000_000
  if (compare(clipTime, mask.end) >= 0) return mask.lastEdgeMicros / 1_000_000
  const progress = toSeconds(subtract(clipTime, mask.start)) / toSeconds(subtract(mask.end, mask.start))
  return (mask.firstEdgeMicros + progress * (mask.lastEdgeMicros - mask.firstEdgeMicros)) / 1_000_000
}
