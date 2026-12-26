import { SUBTITLE_ANIMATION_SLIDE_Y_MICROS, type SemanticStep } from '../../contracts/semantic-batch.generated'
import { ZERO, add, compare, parseRational, subtract, toSeconds, type Rational } from './trim'

export type SubtitleCue = Extract<SemanticStep, { definitionId: 'timeline.subtitle.cue.set' }>['parameters'] & {
  /** Read-only canonical information for the named editor, never submitted. */
  canonicalStyleRuns?: readonly { start: number; end: number; styleIdentity: string }[] | null
  hasPinnedTextRanges?: boolean
}

export type SubtitleDecoration = NonNullable<SubtitleCue['decoration']>
export type SubtitleAnimation = NonNullable<SubtitleCue['animation']>
export const NO_SUBTITLE_ANIMATION: SubtitleAnimation = { format: 'subtitle-cue-animation-v1', entrance: 'NONE', exit: 'NONE' }
export type SelectedTextFade = NonNullable<SubtitleCue['selectedTextFade']>

const LEGACY_SUBTITLE_FONT = 'noto-sc-color-emoji-v1'

/** Saved snapshots may omit the legacy pin. Whether an ID is installed is decided by the backend. */
export function savedSubtitleFont(value: unknown): string {
  if (value == null) return LEGACY_SUBTITLE_FONT
  if (typeof value === 'string' && /^[a-z0-9-]{1,40}$/.test(value)) return value
  throw new Error('Invalid saved subtitle font identity')
}

export type SubtitleAnimationDurations = { entrance: Rational; exit: Rational }

export function subtitleAnimationDurations(value: SubtitleAnimation): SubtitleAnimationDurations | null {
  const length = (input: string | undefined, active: boolean) => {
    if (!active) return input === undefined ? { numerator: 0n, denominator: 1n } : null
    const time = input !== undefined && /^[1-9][0-9]{0,18}\/[1-9][0-9]{0,18}$/.test(input) ? parseRational(input) : null
    if (!time || time.numerator > BigInt(Number.MAX_SAFE_INTEGER) || time.denominator > BigInt(Number.MAX_SAFE_INTEGER)) return null
    return time
  }
  const entrance = length(value.entranceDuration, value.entrance !== 'NONE')
  const exit = length(value.exitDuration, value.exit !== 'NONE')
  return entrance && exit ? { entrance, exit } : null
}

export function readSubtitleAnimation(raw: unknown, cueDuration: Rational): SubtitleAnimation | undefined {
  if (raw === undefined) return undefined
  const animation = raw as SubtitleAnimation
  if (!animation || typeof animation !== 'object' || Object.keys(animation).some(key =>
      !['format', 'entrance', 'entranceDuration', 'exit', 'exitDuration'].includes(key))
      || animation.format !== NO_SUBTITLE_ANIMATION.format
      || !['NONE', 'FADE_IN', 'SLIDE_UP'].includes(animation.entrance) || !['NONE', 'FADE_OUT'].includes(animation.exit)
      || (animation.entranceDuration !== undefined && typeof animation.entranceDuration !== 'string')
      || (animation.exitDuration !== undefined && typeof animation.exitDuration !== 'string')) {
    throw new Error('Invalid subtitle animation')
  }
  const durations = subtitleAnimationDurations(animation)
  if (!durations || compare(add(durations.entrance, durations.exit), cueDuration) > 0) {
    throw new Error('Subtitle entrance and exit durations together exceed the cue interval or are invalid')
  }
  return animation
}

export function subtitleAnimationActive(animation: SubtitleAnimation | undefined) {
  return !!animation && (animation.entrance !== 'NONE' || animation.exit !== 'NONE')
}

/** Sample the v1 half-open cue envelope at an exact timeline timestamp, never a rounded frame. */
export function subtitlePose(cue: SubtitleCue, time: Rational) {
  const start = parseRational(cue.start)!, end = parseRational(cue.end)!
  if (compare(time, start) < 0 || compare(time, end) >= 0) return null
  const local = subtract(time, start)
  let x = 0.1, y = 0.55, alpha = 1
  if (cue.keys.length) {
    const index = cue.keys.findIndex(k => compare(local, parseRational(k.time)!) <= 0)
    const right = index < 0 ? cue.keys[cue.keys.length - 1] : cue.keys[index]
    const left = index <= 0 ? right : cue.keys[index - 1]
    const t = parseRational(left.time)!
    const u = left === right ? 0 : toSeconds(subtract(local, t)) / toSeconds(subtract(parseRational(right.time)!, t))
    const value = (field: 'xMicros'|'yMicros'|'opacityMicros') => (left[field] + u * (right[field] - left[field])) / 1_000_000
    x = value('xMicros'); y = value('yMicros'); alpha = value('opacityMicros')
  }
  const animation = cue.animation
  if (animation) {
    const progress = (elapsed: Rational, length: Rational) => elapsed.numerator <= 0n ? 0
      : compare(elapsed, length) >= 0 ? 1 : toSeconds(elapsed) / toSeconds(length)
    const durations = subtitleAnimationDurations(animation)
    if (durations) {
      if (animation.entrance !== 'NONE') {
        const phase = progress(local, durations.entrance)
        if (animation.entrance === 'SLIDE_UP') y += SUBTITLE_ANIMATION_SLIDE_Y_MICROS / 1_000_000 * (1 - phase)
        else alpha *= phase
      }
      if (animation.exit === 'FADE_OUT') alpha *= 1 - progress(subtract(time, subtract(end, durations.exit)), durations.exit)
    }
  }
  return { x, y, alpha }
}

export function selectedTextAlpha(cue: SubtitleCue, time: Rational) {
  const fade = cue.selectedTextFade
  if (!fade) return 1
  const start = add(parseRational(cue.start)!, parseRational(fade.time)!)
  const length = parseRational(fade.duration)!
  if (compare(time, start) <= 0) return 0
  if (compare(time, add(start, length)) >= 0) return 1
  return toSeconds(subtract(time, start)) / toSeconds(length)
}

export function decorationVisible(cue: SubtitleCue, time: Rational) {
  const decoration = cue.decoration
  if (!decoration?.enabled) return false
  const local = subtract(time, parseRational(cue.start)!)
  return compare(local, parseRational(decoration.start)!) >= 0 && compare(local, parseRational(decoration.end)!) < 0
}

export function queryText(text: string) {
  return text.normalize('NFKC').trim().replace(/\s+/gu, ' ').toLowerCase()
}

// One immutable, verified projection per index. Never merge adjacent cues or identical lines.
export function subtitleIndex(cues: readonly Pick<SubtitleCue, 'cueId' | 'start' | 'end' | 'text'>[], duration: Rational) {
  const seen = new Set<string>()
  return cues.flatMap(({ cueId, start, end, text }) => {
    const from = parseRational(start), until = parseRational(end)
    if (!from || !until || compare(from, ZERO) < 0 || compare(from, until) >= 0 || compare(until, duration) > 0
        || seen.has(cueId)) return []
    seen.add(cueId)
    return [{ cueId, from, until, text, normalized: queryText(text) }]
  }).sort((a, b) => compare(a.from, b.from) || compare(a.until, b.until) || (a.cueId < b.cueId ? -1 : 1))
}
