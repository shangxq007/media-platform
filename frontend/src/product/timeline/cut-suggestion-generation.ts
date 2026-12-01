import { CUT_SUGGESTIONS_SCHEMA, type CutSuggestion } from './cut-suggestions'
import { sharedTransitionCuts, type TimelineProjection } from './timeline-projection'
import { bindTransitionCut, readVideoTransitionRecipe, savedVideoTransitionAt,
  type TransitionCutBinding, type VideoTransitionRecipe } from './transition-paste-plan'
import { compare, parseRational, subtract } from './trim'

import { z } from 'zod'
import sample from '../../../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json'
import { defaultVocabulary, editorialSymbol, sameVocabulary } from './editorial-vocabulary'
import { readShotLabels, readShotVocabulary, shotLabelKey, type ShotLabel, type ShotLabelsPin } from './shot-labels'
export { SHOT_LABELS_SCHEMA } from './shot-labels'

type Code = string
const rule = z.strictObject({ from: editorialSymbol.optional(), to: editorialSymbol, code: editorialSymbol,
  reason: z.string().min(1).max(280), transition: z.unknown().transform(readVideoTransitionRecipe) })
export const transitionPolicySchema = z.strictObject({ id: editorialSymbol, version: z.number().int().positive(), rules: z.array(rule).max(200) })
export type TransitionPolicy = z.infer<typeof transitionPolicySchema>
const examplePolicy = transitionPolicySchema.parse(sample.transitionPolicy)

export interface CutDecision extends TransitionCutBinding {
  labels: { outgoing: ShotLabel | null; incoming: ShotLabel | null }
  outcome: 'KEEP_HARD_CUT' | 'KEEP_TRANSITION' | 'SUGGEST'
  code: Code
  reason: string
  crossingCues?: { cueId: string; start: string; end: string }[]
  transitionId?: string
  suggestionId?: string
  transition?: VideoTransitionRecipe
}

const lexical = (a: string, b: string) => a < b ? -1 : a > b ? 1 : 0

/** Read-only editorial policy. Preview remains the authority on operation and source-handle validity. */
export function generateCutSuggestions(pin: ShotLabelsPin, timeline: TimelineProjection, observations: unknown, selectedPolicy?: TransitionPolicy) {
  const labels = readShotLabels(observations, pin, timeline)
  const vocabulary = readShotVocabulary(observations)
  const policy = selectedPolicy ?? (sameVocabulary(vocabulary, defaultVocabulary) ? examplePolicy : undefined)
  if (policy?.rules.some(rule => !vocabulary.roles.some(role => role.id === rule.to)
      || (rule.from !== undefined && !vocabulary.roles.some(role => role.id === rule.from)))) {
    throw new Error('Transition rules must reference the selected vocabulary.')
  }
  const suggestions: CutSuggestion[] = []
  const cues = (timeline.subtitles ?? []).map(({ cueId, start, end }) => ({
    cueId, start, end, from: parseRational(start)!, until: parseRational(end)!,
  })).sort((a, b) => compare(a.from, b.from) || compare(a.until, b.until) || lexical(a.cueId, b.cueId))
  const cuts = sharedTransitionCuts(timeline.tracks, 'VIDEO').sort((a, b) => compare(a.time, b.time)
    || lexical(a.trackId, b.trackId) || lexical(a.left.clipId, b.left.clipId) || lexical(a.right.clipId, b.right.clipId))
  const decisions: CutDecision[] = cuts.map(cut => {
    const target = bindTransitionCut(cut)
    const outgoing = labels.get(shotLabelKey(cut.trackId, cut.left.clipId)) ?? null
    const incoming = labels.get(shotLabelKey(cut.trackId, cut.right.clipId)) ?? null
    const base = { ...target, labels: { outgoing, incoming } }
    const saved = savedVideoTransitionAt(timeline.transitions, cut)
    if (saved) return { ...base, outcome: 'KEEP_TRANSITION', code: 'EXISTING_TRANSITION',
      reason: 'Keep the transition already authored at this cut.', transitionId: saved.transitionId }
    const keep = (code: Code, reason: string) => ({ ...base, outcome: 'KEEP_HARD_CUT' as const, code, reason })
    if (!outgoing || !incoming) return keep('MISSING_SHOT_LABEL', 'Keep the hard cut because one or both shots are unlabeled.')
    const proposal = policy?.rules.find(rule => rule.to === incoming && (rule.from ?? outgoing) === outgoing && outgoing !== incoming)
    if (!proposal) return keep('NO_TRANSITION_RULE', 'Keep the hard cut because ' + outgoing + ' → ' + incoming + ' does not call for a transition.')

    const crossingCues = cues.filter(cue => compare(cue.from, cut.time) < 0 && compare(cut.time, cue.until) < 0)
      .map(({ cueId, start, end }) => ({ cueId, start, end }))
    if (crossingCues.length) return {
      ...keep('SUBTITLE_SPANS_CUT', 'Keep the hard cut because an active subtitle continues across this boundary.'), crossingCues,
    }
    if (compare(subtract(cut.right.end, cut.right.start), parseRational(proposal.transition.duration)!) < 0) {
      return keep('INCOMING_SHOT_TOO_SHORT', 'Keep the hard cut because the labeled incoming shot is shorter than the proposed transition.')
    }

    const id = 'cut/' + [target.trackId, target.outgoingClipId, target.incomingClipId].map(encodeURIComponent).join('/')
    const { code, reason, transition } = proposal
    suggestions.push({ id, ...pin, ...target, transition, reason })
    return { ...base, outcome: 'SUGGEST', code, reason, suggestionId: id, transition }
  })
  return {
    suggestions: { schemaVersion: CUT_SUGGESTIONS_SCHEMA, suggestions },
    report: { schemaVersion: 'platform.cut-suggestion-generation.v1', policy: policy ? { id: policy.id, version: policy.version } : null, ...pin, decisions },
  }
}
