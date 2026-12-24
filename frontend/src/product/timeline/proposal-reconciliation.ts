import type { TranslationAPI } from '../../localization'
import type { ProposalChange, ProposalDraft } from '../../api/creative-proposals'
import type { ProjectedClip, TimelineProjection } from './timeline-projection'
import { compare, formatRational, parseRational, subtract, type Rational } from './trim'

type Binding = NonNullable<ProposalDraft['split']>['placement']
type Choice = 'local' | 'latest'
export type ConflictChoices = Readonly<Record<string, Choice>>
export interface ProposalConflict { key: string; label: string; local: string; latest: string }

export function matchesSource(binding: Binding, clip?: ProjectedClip) {
  return !!clip && binding.clipId === clip.clipId && binding.artifactId === clip.artifactId
    && binding.contentDigest === clip.contentDigest && binding.streamId === clip.mediaStreamId
}

// Check the submitted integers before trim reduces them. Oversized wire values
// must not acquire the identity of a smaller fraction by cancellation.
function cutPosition(text: string) {
  const pair = /^\+?(\d+)(?:\/([1-9]\d*))?$/.exec(text.trim())
  if (!pair || BigInt(pair[1]) > limit || BigInt(pair[2] ?? '1') > limit) return null
  return parseRational(text)
}

export function sameCutTime(left: string, right: string) {
  const a = cutPosition(left), b = cutPosition(right)
  return !!a && !!b && a.numerator > 0n && compare(a,b) === 0
}

// Compare only decoded proposal fields. Object key order and omitted optional
// fields are transport details. Explicit nulls, array order and provenance matter.
function equalFields(a: unknown,b: unknown): boolean {
  if (a === b) return true
  if (Array.isArray(a)) return Array.isArray(b) && a.length === b.length && a.every((v,i) => equalFields(v,b[i]))
  if (!a || !b || typeof a !== 'object' || typeof b !== 'object' || Array.isArray(b)) return false
  const left = a as Record<string,unknown>, right = b as Record<string,unknown>
  return [...new Set([...Object.keys(left), ...Object.keys(right)])].every(key =>
    equalFields(Object.prototype.hasOwnProperty.call(left,key) ? left[key] : undefined, Object.prototype.hasOwnProperty.call(right,key) ? right[key] : undefined))
}

type Split = NonNullable<ProposalDraft['split']>
function sameSplit(a: Split,b: Split) {
  const { timelineTime:left,...mine } = a
  const { timelineTime:right,...theirs } = b
  return sameCutTime(left,right) && equalFields(mine,theirs)
}

export function sameDraft(a?: ProposalDraft,b?: ProposalDraft) {
  if (!a?.split || !b?.split) return equalFields(a,b)
  const { split:left,...mine } = a
  const { split:right,...theirs } = b
  return sameSplit(left,right) && equalFields(mine,theirs)
}

export function splitTimeError(clip: ProjectedClip | undefined, text: string, t?: TranslationAPI['t']) {
  if (!clip) return t?.('timeline.proposal.missing') ?? 'Choose the picture to split.'
  if (!text.trim()) return t?.('timeline.proposal.enter') ?? 'Enter the split time in ticks/scale.'
  const point = cutPosition(text)
  if (!point)
    return t?.('timeline.proposal.invalid') ?? 'Enter an exact timeline time in ticks/scale.'
  if (compare(point,clip.start) <= 0 || compare(point,clip.end) >= 0)
    return t?.('timeline.proposal.inside', {clip:clip.clipId, start:formatRational(clip.start), end:formatRational(clip.end)}) ?? 'Choose a time inside ' + clip.clipId + ' (' + formatRational(clip.start) + ' to ' + formatRational(clip.end) + ').'
  return ''
}

function adjustmentKey(a: ProposalChange) {
  const time = a.keyTime && parseRational(a.keyTime)
  return JSON.stringify([a.clipId,a.field,time ? formatRational(time) : a.keyTime ?? null])
}

function describe(value: unknown) {
  return value === undefined ? 'No override' : typeof value === 'string' ? value : JSON.stringify(value)
}

// Apply only the differences from the original immutable version. A split's placement and
// exact time form one edit. An animation field is addressed by placement, channel and key time.
export function reconcileProposal(base: ProposalDraft, local: ProposalDraft, latest: ProposalDraft,
    head: { revisionId: string; contentHash: string }, clips: readonly ProjectedClip[], choices: ConflictChoices, t?: TranslationAPI['t']) {
  const conflicts: ProposalConflict[] = []
  const invalid = (reason: string) => ({ reason, conflicts, draft: undefined })
  for (const d of [base,local,latest]) {
    if (d.refId !== base.refId || d.baseRevisionId !== head.revisionId || d.baseContentHash !== head.contentHash)
      return invalid(t?.('timeline.proposal.conflict0') ?? 'The timeline basis changed. Keep the local details and select the intended edit on the current revision.')
    if (!equalFields(d.recipe,base.recipe) || !!d.split !== !!base.split || !!d.storyboard !== !!base.storyboard)
      return invalid(t?.('timeline.proposal.conflict1') ?? 'The recipe version, slot bindings or edit type changed. Inspect the local edit and select its source again.')
    if (d.storyboard) {
      if (!equalFields(d.storyboard.board,base.storyboard?.board)) return invalid(t?.('timeline.proposal.conflict2') ?? 'Pinned storyboard version changed. Select the intended version again.')
      if (d.storyboard.selections.some(s=>s.replace && !matchesSource(s.replace,clips.find(c=>c.clipId===s.replace?.clipId)))) return invalid(t?.('timeline.proposal.conflict3') ?? 'A replacement target changed. Locate the current placement.')
      continue
    }
    const pins = d.recipe?.bindings ?? (d.split ? [d.split.placement] : [])
    if (!pins.length || pins.some(pin => !matchesSource(pin,clips.find(clip => clip.clipId === pin.clipId))))
      return invalid(t?.('timeline.proposal.conflict4') ?? 'A source binding changed. Select the intended picture and stream again.')
    if (d.adjustments.some(a => !pins.some(pin => pin.clipId === a.clipId)
        || (a.field === 'MASK_FEATHER_KEY_MICROS' ? !a.keyTime || !parseRational(a.keyTime) : a.keyTime != null)))
      return invalid(t?.('timeline.proposal.conflict5') ?? 'An adjustment has an incompatible picture or key time. Inspect its original value and select the intended key again.')
    if (d.split) {
      const err = splitTimeError(clips.find(c => c.clipId === d.split?.placement.clipId),d.split.timelineTime,t)
      if (err) return invalid(err)
    }
  }
  function pick<T>(key: string, label: string, before: T, mine: T, theirs: T,
      same: (a: T,b: T) => boolean = equalFields) {
    if (same(mine,before)) return theirs
    if (same(theirs,before) || same(theirs,mine)) return mine
    conflicts.push({ key,label,local:describe(mine),latest:describe(theirs) })
    return choices[key] === 'local' ? mine : theirs
  }
  if (base.storyboard && local.storyboard && latest.storyboard) {
    const storyboard=pick('storyboard',t?.('timeline.proposal.conflict6') ?? 'Ordered storyboard selection',base.storyboard,local.storyboard,latest.storyboard)
    return {reason:undefined,conflicts,draft:conflicts.some(c=>!choices[c.key])?undefined:{...latest,storyboard}}
  }
  const merged = { ...latest, title: pick('title',t?.('timeline.proposal.conflict7') ?? 'Title',base.title,local.title,latest.title) }
  if (base.split) merged.split = pick('split',t?.('timeline.proposal.conflict8') ?? 'Split picture and time',base.split,local.split!,latest.split!,sameSplit)
  else {
    const changes = (d: ProposalDraft) => new Map(d.adjustments.map(a => [adjustmentKey(a),a]))
    const before = changes(base), mine = changes(local), theirs = changes(latest)
    merged.adjustments = []
    for (const key of new Set([...theirs.keys(), ...mine.keys(), ...before.keys()])) {
      const original = before.get(key), pending = mine.get(key), winner = theirs.get(key)
      const field = winner ?? pending ?? original!
      const value = pick(key,[field.clipId,field.field,field.keyTime].filter(Boolean).join(' · '),
        original?.value,pending?.value,winner?.value)
      if (value !== undefined) merged.adjustments.push(value === winner?.value ? winner : { ...field, value })
    }
  }
  return { conflicts, reason:'', draft: conflicts.every(c => choices[c.key]) ? merged : undefined }
}

const limit = 9223372036854775807n
export function cutText(point?: Rational | null) {
  if (!point || typeof point.numerator !== 'bigint' || typeof point.denominator !== 'bigint'
      || point.numerator <= 0n || point.numerator > limit || point.denominator <= 0n || point.denominator > limit) return
  return formatRational(point)
}

// Display only. Fractions that do not fit six places stay exact, including clock samples.
export function cutSeconds(text?: string) {
  const value = parseRational(text)
  if (!value || value.numerator < 0n || value.numerator > limit || value.denominator > limit) return '—'
  const scaled = value.numerator * 1000000n
  if (scaled % value.denominator) return formatRational(value)
  const micros = scaled / value.denominator
  return (micros / 1000000n).toString() + ('.' + (micros % 1000000n).toString().padStart(6,'0')).replace(/\.?0+$/, '')
}

// Only the transport knows whether the placement is backed by moving video.
// The clock is already in project space. A source in-point is never added to it.
export function simplePicture(timeline: TimelineProjection, clip: ProjectedClip, point: Rational) {
  const pictures = timeline.tracks.filter(track => track.type === 'VIDEO').flatMap(track => track.clips)
  return pictures.includes(clip) && !!clip.clipId && !!clip.contentDigest && !!clip.artifactId && !!clip.mediaStreamId
    && clip.direction === 'FORWARD' && !clip.freezePosition && clip.rate.numerator > 0n
    && clip.rate.numerator === clip.rate.denominator
    && compare(subtract(clip.end,clip.start),subtract(clip.sourceEnd,clip.sourceStart)) === 0
    && !pictures.some(other => other !== clip && (other.clipId === clip.clipId ||
      (compare(other.start,point) <= 0 && compare(point,other.end) < 0)))
    && !timeline.transitions.some(t => t.incomingClipId === clip.clipId || t.outgoingClipId === clip.clipId)
}
