import { CUT_SUGGESTIONS_SCHEMA, type CutSuggestion } from './cut-suggestions'
import { sharedTransitionCuts, type TimelineProjection } from './timeline-projection'
import { bindTransitionCut, readVideoTransitionRecipe, savedVideoTransitionAt,
  type TransitionCutBinding, type VideoTransitionRecipe } from './transition-paste-plan'
import { compare, parseRational, subtract } from './trim'

export const SHOT_LABELS_SCHEMA = 'platform.shot-labels.v1'
const LABELS = ['INTERVIEW', 'GARDEN_WIDE', 'CHAPTER_OPENING', 'OTHER'] as const
type ShotLabel = typeof LABELS[number]

interface RevisionPin {
  projectId: string
  baseRevisionId: string
  baseContentHash: string
}

type Code = 'EXISTING_TRANSITION' | 'MISSING_SHOT_LABEL' | 'NO_TRANSITION_RULE'
  | 'SUBTITLE_SPANS_CUT' | 'INCOMING_SHOT_TOO_SHORT' | 'CHAPTER_OPENING' | 'INTERVIEW_TO_GARDEN_WIDE'

interface Decision extends TransitionCutBinding {
  labels: { outgoing: ShotLabel | null; incoming: ShotLabel | null }
  outcome: 'KEEP_HARD_CUT' | 'KEEP_TRANSITION' | 'SUGGEST'
  code: Code
  reason: string
  crossingCues?: { cueId: string; start: string; end: string }[]
  transitionId?: string
  suggestionId?: string
  transition?: VideoTransitionRecipe
}

const record = (v: unknown): Record<string, unknown> | null =>
  v !== null && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : null
const key = (trackId: string, clipId: string) => JSON.stringify([trackId, clipId])
const lexical = (a: string, b: string) => a < b ? -1 : a > b ? 1 : 0

function readLabels(input: unknown, pin: RevisionPin, timeline: TimelineProjection) {
  const data = record(input)
  if (data?.schemaVersion !== SHOT_LABELS_SCHEMA || !Array.isArray(data.shots)) {
    throw new Error('Expected ' + SHOT_LABELS_SCHEMA + ' with an explicit shots array')
  }
  if (data.projectId !== pin.projectId) throw new Error('Shot labels belong to a different project')
  if (data.baseRevisionId !== pin.baseRevisionId || data.baseContentHash !== pin.baseContentHash) {
    throw new Error('Shot labels do not match the pinned revision and content hash')
  }
  const known = new Set(timeline.tracks.filter(t => t.type === 'VIDEO')
    .flatMap(t => t.clips.map(c => key(t.trackId, c.clipId))))
  const labels = new Map<string, ShotLabel>()
  for (const raw of data.shots) {
    const row = record(raw)
    const { trackId, clipId, label } = row ?? {}
    if (typeof trackId !== 'string' || !trackId || typeof clipId !== 'string' || !clipId
      || !LABELS.some(value => label === value)) throw new Error('Each shot label requires a track ID, clip ID and known label')
    const id = key(trackId, clipId)
    if (!known.has(id)) throw new Error('Shot label references a video clip not in the pinned revision: ' + id)
    if (labels.has(id)) throw new Error('Duplicate shot label for ' + id)
    labels.set(id, label as ShotLabel)
  }
  return labels
}

function candidate(outgoing: ShotLabel, incoming: ShotLabel) {
  if (incoming === 'CHAPTER_OPENING' && outgoing !== 'CHAPTER_OPENING') {
    return {
      code: 'CHAPTER_OPENING' as const,
      reason: 'The incoming shot is labeled CHAPTER_OPENING. A smooth downward push marks the chapter change.',
      recipe: readVideoTransitionRecipe({ definitionId: 'video.vertical-push', duration: '25/24', direction: 'DOWN', curve: 'SMOOTHSTEP' }),
    }
  }
  if (outgoing === 'INTERVIEW' && incoming === 'GARDEN_WIDE') {
    return {
      code: 'INTERVIEW_TO_GARDEN_WIDE' as const,
      reason: 'The shot labels change from INTERVIEW to GARDEN_WIDE. A short dissolve eases the change of scale.',
      recipe: readVideoTransitionRecipe({ definitionId: 'video.cross-dissolve', duration: '1/2' }),
    }
  }
  return null
}

/** Read-only editorial policy. Preview remains the authority on operation and source-handle validity. */
export function generateCutSuggestions(pin: RevisionPin, timeline: TimelineProjection, observations: unknown) {
  const labels = readLabels(observations, pin, timeline)
  const suggestions: CutSuggestion[] = []
  const cues = (timeline.subtitles ?? []).map(({ cueId, start, end }) => ({
    cueId, start, end, from: parseRational(start)!, until: parseRational(end)!,
  })).sort((a, b) => compare(a.from, b.from) || compare(a.until, b.until) || lexical(a.cueId, b.cueId))
  const cuts = sharedTransitionCuts(timeline.tracks, 'VIDEO').sort((a, b) => compare(a.time, b.time)
    || lexical(a.trackId, b.trackId) || lexical(a.left.clipId, b.left.clipId) || lexical(a.right.clipId, b.right.clipId))
  const decisions: Decision[] = cuts.map(cut => {
    const target = bindTransitionCut(cut)
    const outgoing = labels.get(key(cut.trackId, cut.left.clipId)) ?? null
    const incoming = labels.get(key(cut.trackId, cut.right.clipId)) ?? null
    const base = { ...target, labels: { outgoing, incoming } }
    const saved = savedVideoTransitionAt(timeline.transitions, cut)
    if (saved) return { ...base, outcome: 'KEEP_TRANSITION', code: 'EXISTING_TRANSITION',
      reason: 'Keep the transition already authored at this cut.', transitionId: saved.transitionId }
    const keep = (code: Code, reason: string) => ({ ...base, outcome: 'KEEP_HARD_CUT' as const, code, reason })
    if (!outgoing || !incoming) return keep('MISSING_SHOT_LABEL', 'Keep the hard cut because one or both shots are unlabeled.')
    const proposal = candidate(outgoing, incoming)
    if (!proposal) return keep('NO_TRANSITION_RULE', 'Keep the hard cut because ' + outgoing + ' → ' + incoming + ' does not call for a transition.')

    const crossingCues = cues.filter(cue => compare(cue.from, cut.time) < 0 && compare(cut.time, cue.until) < 0)
      .map(({ cueId, start, end }) => ({ cueId, start, end }))
    if (crossingCues.length) return {
      ...keep('SUBTITLE_SPANS_CUT', 'Keep the hard cut because an active subtitle continues across this boundary.'), crossingCues,
    }
    if (compare(subtract(cut.right.end, cut.right.start), parseRational(proposal.recipe.duration)!) < 0) {
      return keep('INCOMING_SHOT_TOO_SHORT', 'Keep the hard cut because the labeled incoming shot is shorter than the proposed transition.')
    }

    const id = 'cut/' + [target.trackId, target.outgoingClipId, target.incomingClipId].map(encodeURIComponent).join('/')
    const { code, reason, recipe: transition } = proposal
    suggestions.push({ id, ...pin, ...target, transition, reason })
    return { ...base, outcome: 'SUGGEST', code, reason, suggestionId: id, transition }
  })
  return {
    suggestions: { schemaVersion: CUT_SUGGESTIONS_SCHEMA, suggestions },
    report: { schemaVersion: 'platform.cut-suggestion-generation.v1', policy: 'shot-label-and-subtitle-v1', ...pin, decisions },
  }
}
