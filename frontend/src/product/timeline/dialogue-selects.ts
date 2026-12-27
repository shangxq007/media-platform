import { z } from 'zod'
import { rangeTime, span, supportsRange, type RangeCue } from './edit-suggestion-batch'
import { sourceTimeAt } from './timeline-preview'
import { audioRouteFor, type ProjectedClip, type TimelineProjection } from './timeline-projection'
import { add, compare, formatRational, subtract, ZERO, type Rational } from './trim'

// Persist only versioned references. Text, media and permission come from each fresh visit.
const entry = z.object({
  id: z.string(), original: z.string(), start: z.string(), end: z.string(),
}).strict()
export const selects = z.object({
  version: z.literal(1), base: z.string(), pair: z.string(), rows: z.array(entry),
}).strict()
export type Entry = z.infer<typeof entry>
export type Selects = z.infer<typeof selects>

// Only editable boundaries have value semantics. Never use this for storage CAS.
export function sameBoundary(left: string, right: string): boolean {
  const a = rangeTime(left), b = rangeTime(right)
  return !!a && !!b && compare(a,b) === 0
}

export function sameSelection(left: Entry[], right: Entry[]) {
  return left.length === right.length && left.every((row,i) => {
    const other = right[i]
    return row.id === other.id && row.original === other.original
      && sameBoundary(row.start,other.start) && sameBoundary(row.end,other.end)
  })
}

export function pick(cue: RangeCue): Entry {
  return { id: cue.cueId, original: span(cue.from, cue.until), start: formatRational(cue.from), end: formatRational(cue.until) }
}

const ordinary = (clip: ProjectedClip) => clip.direction === 'FORWARD' && !clip.freezePosition
  && !clip.rangeProtected && clip.rate.numerator === clip.rate.denominator
export function interview(p: TimelineProjection, locks: readonly string[]) {
  // One placement and exactly one matching original stream. Never guess a track.
  const clips = (type: 'VIDEO' | 'AUDIO') => p.tracks.filter(t => t.type === type).flatMap(t => t.clips)
  const pictures = clips('VIDEO'), sounds = clips('AUDIO')
  const picture = pictures[0]
  if (pictures.length !== 1 || !ordinary(picture) || !supportsRange(p, picture, locks)) return null
  const matches = sounds.filter(c => c.artifactId === picture.artifactId && c.contentDigest === picture.contentDigest)
  const voice = matches[0]
  if (matches.length !== 1 || !ordinary(voice) || locks.includes(voice.trackId) || voice.audioFades || voice.gainKeys
    || voice.mediaStreamId === picture.mediaStreamId || p.transitions.some(t => [t.incomingClipId,t.outgoingClipId].includes(voice.clipId))
    || compare(voice.start,picture.start) || compare(voice.end,picture.end)
    || compare(voice.sourceStart,picture.sourceStart) || compare(voice.sourceEnd,picture.sourceEnd)) return null
  const route = audioRouteFor(p, voice.trackId, voice.clipId)
  if (!route || route.mute || route.gain !== 1 || route.pan !== 0) return null
  return { picture, voice, pin: JSON.stringify([picture.artifactId, picture.contentDigest,
    ...[picture,voice].map(c => [c.trackId,c.clipId,c.mediaStreamId]),span(picture.start,picture.end),span(picture.sourceStart,picture.sourceEnd)]) }
}

export interface Segment {
  cue: RangeCue
  start: Rational
  end: Rational
  source: Rational
  until: Rational
  at: Rational
  next: Rational
}

export function arrange(rows: Entry[], cues: RangeCue[], clip: ProjectedClip) {
  const segments: Segment[] = []
  let at = ZERO
  for (const row of rows) {
    const cue = cues.find(c => c.cueId === row.id)
    const start = rangeTime(row.start), end = rangeTime(row.end)
    if (!cue || !start || !end || row.original !== span(cue.from,cue.until)
      || compare(cue.from,clip.start) < 0 || compare(cue.until,clip.end) > 0
      || compare(start,clip.start) < 0 || compare(end,clip.end) > 0 || compare(start,end) >= 0
      || compare(start,cue.until) >= 0 || compare(end,cue.from) <= 0) return null
    const source = sourceTimeAt(clip,start), until = sourceTimeAt(clip,end)
    if (compare(source,clip.sourceStart) < 0 || compare(until,clip.sourceEnd) > 0 ||
      segments.some(s => s.cue.cueId === row.id || (compare(source,s.until) < 0 && compare(s.source,until) < 0))) return null
    const next = add(at,subtract(end,start))
    segments.push({ cue, start, end, source, until, at, next })
    at = next
  }
  return { segments, total: at }
}

// As in saved audio playback, take the first sample at or after a boundary.
// Output offsets use the cumulative rational clock, including fractional frame rates.
export function sampleAt(t: Rational, rate: number) {
  // BigInt division already rounds negative values towards positive infinity.
  const scaled = t.numerator * BigInt(rate)
  return Number(scaled / t.denominator + (scaled % t.denominator > 0n ? 1n : 0n))
}

export function slices(segments: Segment[], origin: Rational, rate: number) {
  const base = segments[0].at
  return segments.map(s => {
    // Unlike ordinary preview, a selection promises continuous original audio.
    if (compare(s.source,origin) < 0) throw RangeError()
    const out = sampleAt(subtract(s.at,base),rate)
    return { out, first: sampleAt(subtract(s.source,origin),rate), limit: sampleAt(subtract(s.until,origin),rate),
      length: sampleAt(subtract(s.next,base),rate) - out }
  })
}

// Two half-open clocks can differ by one sample. Interpolate only inside this
// source window, preserving the exact first and last samples of each range.
export function samples(input: Float32Array<ArrayBuffer>, {first,limit,length}: ReturnType<typeof slices>[number]) {
  if (first < 0 || limit > input.length || first >= limit || length <= 0 || Math.abs(limit-first-length) > 1) throw RangeError()
  const source = input.subarray(first,limit)
  if (source.length === length) return source
  const pcm = new Float32Array(length)
  for (let i=0; i<length; i++) {
    const at = i * (source.length - 1) / Math.max(1,length - 1)
    const left = Math.floor(at)
    pcm[i] = source[left] + (source[Math.ceil(at)] - source[left]) * (at - left)
  }
  return pcm
}
