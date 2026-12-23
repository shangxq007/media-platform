import type { TranslationAPI } from '../../localization'
import type { ProposalChange, ProposalDraft } from '../../api/creative-proposals'
import type { ProjectedClip } from './timeline-projection'
import { compare, formatRational, parseRational } from './trim'

type Binding = NonNullable<ProposalDraft['split']>['placement']
type Choice = 'local' | 'latest'
export type ConflictChoices = Readonly<Record<string, Choice>>
export interface ProposalConflict { key: string; label: string; local: string; latest: string }

export function matchesSource(binding: Binding, clip?: ProjectedClip) {
  return !!clip && binding.clipId === clip.clipId && binding.artifactId === clip.artifactId
    && binding.contentDigest === clip.contentDigest && binding.streamId === clip.mediaStreamId
}

export function splitTimeError(clip: ProjectedClip | undefined, text: string, t?: TranslationAPI['t']) {
  if (!clip) return t?.('timeline.proposal.missing') ?? 'Choose the picture to split.'
  if (!text.trim()) return t?.('timeline.proposal.enter') ?? 'Enter the split time in ticks/scale.'
  const point = parseRational(text)
  if (!point || point.denominator > 9223372036854775807n || point.numerator > 9223372036854775807n)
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
    if (JSON.stringify(d.recipe ?? null) !== JSON.stringify(base.recipe ?? null) || !!d.split !== !!base.split || !!d.storyboard !== !!base.storyboard)
      return invalid(t?.('timeline.proposal.conflict1') ?? 'The recipe version, slot bindings or edit type changed. Inspect the local edit and select its source again.')
    if (d.storyboard) {
      if (JSON.stringify(d.storyboard.board)!==JSON.stringify(base.storyboard?.board)) return invalid(t?.('timeline.proposal.conflict2') ?? 'Pinned storyboard version changed. Select the intended version again.')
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
  function pick<T>(key: string, label: string, before: T, mine: T, theirs: T): T {
    const same = (a: T,b: T) => JSON.stringify(a) === JSON.stringify(b)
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
  if (base.split) merged.split = pick('split',t?.('timeline.proposal.conflict8') ?? 'Split picture and time',base.split,local.split!,latest.split!)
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
