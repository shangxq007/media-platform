import { easedKeyframeProgress, type PhotoKeyframeEasing } from './photo-keyframe-easing'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { scaleMultiplierBounds, type ProjectedClip } from './timeline-projection'
import { add, compare, formatRational, rational, subtract, toSeconds, type Rational } from './trim'

export type KeyProperty = 'position' | 'scale' | 'opacity'
export const keyProperties: readonly KeyProperty[] = ['position', 'scale', 'opacity']
export const keyPropertyLabel = { position: 'Position', scale: 'Scale', opacity: 'Opacity' } as const
export type KeyRow = { time: Rational; value: string; y?: string; easing?: PhotoKeyframeEasing; savedTime?: string }
export const keyId = (row: KeyRow) => formatRational(row.time)
export const keyLimit = 16
const LONG_MAX = 9223372036854775807n

export function clipContainsKey(clip: Pick<ProjectedClip, 'start' | 'end'>, time: Rational) {
  return compare(clip.start, time) <= 0 && compare(time, clip.end) < 0
}

export function localFrame(clip: ProjectedClip, time: Rational, fps: number) {
  const local = subtract(time, clip.start)
  return rational(local.numerator * BigInt(fps), local.denominator)
}

export function atLocalFrame(clip: ProjectedClip, frame: string, fps: number) {
  if (!/^\d{1,19}$/.test(frame.trim())) return null
  const absolute = add(clip.start, rational(BigInt(frame.trim()), BigInt(fps)))
  return absolute.numerator <= LONG_MAX && absolute.denominator <= LONG_MAX ? absolute : null
}

export function savedKeyRows(clip: ProjectedClip, property: KeyProperty): KeyRow[] {
  if (property === 'position') return clip.positionKeys?.map(k => ({
    time: k.time, savedTime: formatRational(k.time), value: String(k.xMicros / 10000), y: String(k.yMicros / 10000), easing: k.easing,
  })) ?? []
  if (property === 'scale') return clip.scaleKeys?.map(k => ({
    time: k.time, savedTime: formatRational(k.time), value: String(k.multiplierMicros / 1_000_000), easing: k.easing,
  })) ?? []
  const k = clip.opacityKeys
  return k ? [{ time: k.firstTime, value: String(k.firstValue) }, ...(k.interiorKeys ?? []).map(key => ({ time: key.time, value: String(key.value) })), { time: k.lastTime, value: String(k.lastValue) }] : []
}

const easingLabels = { LINEAR: 'Linear', SMOOTHSTEP: 'Smoothstep' } as const
const interval = (start: string, end: string) => start + ' → ' + end

/** Describe the pinned base and wire operation. Draft identity can prove one move, never its mode. */
export function keyframeChangeSummary(clip: ProjectedClip, step: SemanticStep, rows: readonly KeyRow[] = []) {
  if (step.definitionId !== 'timeline.clip.position.keyframes.set'
      && step.definitionId !== 'timeline.clip.scale.keyframes.set') return { lines: [], affectsEasing: false }
  const channel = step.definitionId === 'timeline.clip.position.keyframes.set' ? 'position' : 'scale'
  const property = keyPropertyLabel[channel]
  const saved = savedKeyRows(clip, channel)
  const proposed = step.parameters.keys
  const savedTimes = new Set(saved.map(keyId))
  const proposedTimes = new Set(proposed.map(key => key.time))
  const removed = [...savedTimes].filter(time => !proposedTimes.has(time))
  const added = [...proposedTimes].filter(time => !savedTimes.has(time))
  const moved = rows.filter(row => row.savedTime !== undefined && row.savedTime !== keyId(row))
  // A lone explicit move with exactly these two unmatched times is unambiguous.
  // A delete/insert of the same values is not a move.
  const move = removed.length === 1 && added.length === 1 && moved.length === 1
      && moved[0].savedTime === removed[0] && keyId(moved[0]) === added[0]
    ? { from: removed[0], to: added[0] } : undefined
  const oldTime = (time: string) => move && time === move.to ? move.from : time
  // With several moves, even a reused timestamp may now belong to another key.
  const ambiguousTimes = new Set(move ? [] : moved.flatMap(row => [row.savedTime, keyId(row)]))
  const oldModes = new Map(saved.slice(0, -1).map((key, i) =>
    [interval(keyId(key), keyId(saved[i + 1])), key.easing ?? 'LINEAR']))
  let affectsEasing = false
  const changes = proposed.slice(0, -1).flatMap((key, i) => {
    const end = proposed[i + 1].time
    const times = interval(key.time, end)
    const oldTimes = interval(oldTime(key.time), oldTime(end))
    const previous = ambiguousTimes.has(key.time) || ambiguousTimes.has(end) ? undefined : oldModes.get(oldTimes)
    const next = key.easing ?? 'LINEAR'
    if (previous === undefined) {
      affectsEasing ||= next === 'SMOOTHSTEP'
      return [property + ' · Proposed interval ' + times + ' · ' + easingLabels[next]]
    }
    oldModes.delete(oldTimes)
    if (oldTimes === times && previous === next) return []
    affectsEasing ||= previous === 'SMOOTHSTEP' || next === 'SMOOTHSTEP'
    const mode = previous === next ? easingLabels[next] + ' (unchanged)' : easingLabels[previous] + ' → ' + easingLabels[next]
    return [property + ' · ' + (oldTimes === times ? times : oldTimes + ' becomes ' + times) + ' · ' + mode]
  })
  const savedOnly = [...oldModes].map(([times, mode]) => {
    affectsEasing ||= mode === 'SMOOTHSTEP'
    return property + ' · Saved interval ' + times + ' · ' + easingLabels[mode]
  })
  return { lines: [...(move ? [property + ' · Key moved · ' + move.from + ' → ' + move.to + ' s'] : []), ...savedOnly, ...changes],
    affectsEasing }
}

function fixed(value: string, decimals: number) {
  const matched = /^([+-]?)(\d{1,9})(?:\.(\d+))?$/.exec(value.trim())
  if (!matched || (matched[3]?.length ?? 0) > decimals) return null
  return Number(matched[1] + matched[2] + (matched[3] ?? '').padEnd(decimals, '0'))
}

function opacityValue(raw: string) {
  if (!/^(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?$/i.test(raw.trim())) return null
  const value = Number(raw)
  return Number.isFinite(value) && value >= 0 && value <= 1 ? value : null
}

export const sortedKeys = (rows: readonly KeyRow[]) => [...rows].sort((a, b) => compare(a.time, b.time))

/** Initialize an added key from the current curve, quantized only to that property's existing wire precision. */
export function sampleKey(clip: ProjectedClip, property: KeyProperty, rows: readonly KeyRow[], time: Rational): KeyRow {
  const rightIndex = rows.findIndex(row => compare(time, row.time) <= 0)
  const right = rightIndex < 0 ? rows[rows.length - 1] : rows[rightIndex]
  const left = rightIndex > 0 ? rows[rightIndex - 1] : right
  const p = left && right && left !== right
    ? easedKeyframeProgress(toSeconds(subtract(time, left.time)) / toSeconds(subtract(right.time, left.time)), left.easing) : 0
  const valueAt = (axis: 'value' | 'y', fallback: number, decimals?: number) => {
    const x = Number(left?.[axis] ?? fallback), y = Number(right?.[axis] ?? fallback)
    const t = Number.isFinite(x) && Number.isFinite(y) ? x + p * (y - x) : fallback
    return String(decimals === undefined ? t : Number(t.toFixed(decimals)))
  }
  if (property === 'position') return { time, value: valueAt('value', clip.transform.positionX * 100, 4), y: valueAt('y', clip.transform.positionY * 100, 4) }
  if (property === 'scale') return { time, value: valueAt('value', 1, 6) }
  return { time, value: valueAt('value', clip.transform.opacity) }
}

export function keyframeStep(clip: ProjectedClip, property: KeyProperty, rows: readonly KeyRow[]):
  { step: SemanticStep; error?: never } | { step?: never; error: string } {
  if (property === 'opacity' && rows.length < 2) return { error: 'Opacity requires at least two keys. Add a replacement key to apply this draft. The saved opacity ramp cannot be cleared by this operation.' }
  if (rows.length === 1 || rows.length > keyLimit) return { error: 'Keep two to sixteen keys, or remove all keys to restore the static transform.' }
  const ordered = sortedKeys(rows)
  if (ordered.some(({ time }, i) => !clipContainsKey(clip, time) || time.numerator > LONG_MAX
      || time.denominator > LONG_MAX || i > 0 && compare(ordered[i - 1].time, time) === 0)) {
    return { error: 'Key times must be unique and within the clip, not including its end.' }
  }

  const target = { clipId: clip.clipId }
  // An authored mode only has meaning when there is a following key.
  // Omit the linear default to keep the original request for an untouched linear curve.
  const outgoing = (i: number) => i < ordered.length - 1 && ordered[i].easing === 'SMOOTHSTEP'
    ? { easing: 'SMOOTHSTEP' as const } : {}
  if (property === 'position') {
    const keys = ordered.map(row => ({ time: keyId(row), xMicros: fixed(row.value, 4), yMicros: fixed(row.y ?? '', 4) }))
    if (keys.some(k => k.xMicros === null || k.yMicros === null || Math.abs(k.xMicros) > 16_000_000 || Math.abs(k.yMicros) > 16_000_000)) {
      return { error: 'Use position offsets from −1600% to 1600% with up to four decimal places.' }
    }
    return { step: { definitionId: 'timeline.clip.position.keyframes.set', target,
      parameters: { keys: keys.map((k, i) => ({ time: k.time, xMicros: k.xMicros!, yMicros: k.yMicros!, ...outgoing(i) })) } } }
  }
  if (property === 'scale') {
    const allowed = scaleMultiplierBounds(clip.transform)
    const keys = ordered.map(row => ({ time: keyId(row), multiplierMicros: fixed(row.value, 6) }))
    if (keys.some(k => k.multiplierMicros === null || k.multiplierMicros < allowed.min || k.multiplierMicros > allowed.max)) {
      return { error: 'Keep both effective scale axes within 0.000001× to 10×. Use up to six decimal places.' }
    }
    return { step: { definitionId: 'timeline.clip.scale.keyframes.set', target,
      parameters: { keys: keys.map((k, i) => ({ time: k.time, multiplierMicros: k.multiplierMicros!, ...outgoing(i) })) } } }
  }
  const values = ordered.map(row => opacityValue(row.value))
  if (values.some(value => value === null)) return { error: 'Use opacity from 0 (transparent) to 1 (opaque).' }
  const keys = ordered.map((row, i) => ({ time: keyId(row), value: values[i]! }))
  const first = keys[0], last = keys[keys.length - 1]
  return { step: { definitionId: 'timeline.clip.opacity.keyframes.set', target,
    parameters: { firstTime: first.time, lastTime: last.time, firstValue: first.value, lastValue: last.value,
      ...(keys.length > 2 ? { interiorKeys: keys.slice(1, -1) } : {}) } } }
}
