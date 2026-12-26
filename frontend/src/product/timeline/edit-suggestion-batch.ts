import { audioRouteFor } from './timeline-projection'
import { decimalCursor, sourceTimeAt } from './timeline-preview'
import { compare, formatRational, MIN_VISIBLE_DURATION, parseRational, subtract, ZERO, type Rational } from './trim'
import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { CutFramePair } from '../../api/source-cut-candidates'
import type { SemanticBatchPreview } from '../../api/formal-render'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import type { CutDecision } from './cut-suggestion-generation'
import type { CutSuggestion } from './cut-suggestions'
import type { DecisionLabelInput } from './CutDecisionEvidence'
import type { ProjectedClip, TimelineProjection } from './timeline-projection'
import { planVideoTransitionBatch, type TransitionCutBinding, type VideoTransitionRecipe } from './transition-paste-plan'
import type { ProposalBasis, StepProposalBasis } from './proposal-basis'
import { splitDraft } from './split-suggestion'

export interface GeneratedBatchCuts {
  suggestions: readonly CutSuggestion[]
  decisions: readonly CutDecision[]
  timeline: TimelineProjection
  labelInput: DecisionLabelInput
  basis: ProposalBasis
}

interface TransitionRow {
  kind: 'transition'
  id: string
  suggestion: CutSuggestion
  decision: CutDecision
  timeline: TimelineProjection
  labelInput: DecisionLabelInput
  basis: ProposalBasis
  steps: readonly SemanticStep[]
  issue?: string
}

export interface StagedCutProposal extends TransitionCutBinding {
  transition: VideoTransitionRecipe
  reason: string
  evidenceSource: string
  basis: ProposalBasis
  step: SemanticStep
}

interface ProposedCutRow {
  kind: 'proposed-cut'
  id: string
  proposal: StagedCutProposal
}

interface SplitRow {
  kind: 'split'
  id: string
  clip: ProjectedClip
  rightClipId: string
  pair: CutFramePair
  pendingNudge?: { pts: string; signal: AbortSignal }
  issue?: string
}

function sameSplitTarget(left: CutFramePair, right: CutFramePair) {
  const a = left.evidence.pin
  const b = right.evidence.pin
  return a.projectId === b.projectId && a.revisionId === b.revisionId && a.contentHash === b.contentHash
    && a.trackId === b.trackId && a.clipId === b.clipId
}

function holdsBoundary(row: EditSuggestion, pair: CutFramePair) {
  return row.kind === 'split' && sameSplitTarget(row.pair, pair) && row.pair.boundaryPts === pair.boundaryPts
}

export type EditSuggestion = TransitionRow | ProposedCutRow | SplitRow

type Visit = { scope: string }
interface Draft {
  visit: Visit
  version: number
  rows: EditSuggestion[]
  included: string[]
}

const empty = (visit: Visit): Draft => ({ visit, version: 0, rows: [], included: [] })

function prepareTransitions(report: GeneratedBatchCuts | null): TransitionRow[] {
  return report?.suggestions.flatMap(suggestion => {
    const decision = report.decisions.find(item => item.suggestionId === suggestion.id)
    if (!decision) return []
    const id = JSON.stringify(['transition', suggestion.projectId, suggestion.baseRevisionId, suggestion.baseContentHash,
      suggestion.trackId, suggestion.outgoingClipId, suggestion.incomingClipId, suggestion.cutTime, suggestion.id])
    let steps: SemanticStep[] = []
    let issue: string | undefined
    try {
      steps = planVideoTransitionBatch(report.timeline.tracks, report.timeline.transitions,
        suggestion.transition, [suggestion], () => crypto.randomUUID())
    } catch (error) { issue = error instanceof Error ? error.message : 'This transition could not be bound.' }
    return [{ id, kind: 'transition', suggestion, decision, timeline: report.timeline, labelInput: report.labelInput, basis: report.basis, steps, issue }]
  }) ?? []
}

const cutKey = ({ trackId, outgoingClipId, incomingClipId, cutTime }: TransitionCutBinding) =>
  JSON.stringify([trackId, outgoingClipId, incomingClipId, cutTime])

export function useEditSuggestionDraft(scope: string) {
  const visit = useMemo(() => ({ scope }), [scope])
  const active = useRef(visit)
  const [draft, setDraft] = useState(() => empty(visit))
  useLayoutEffect(() => { active.current = visit }, [visit])
  const current = draft.visit === visit ? draft : empty(visit)
  function update(action: (old: Draft) => Draft) {
    if (active.current !== visit) return
    setDraft(old => action(old.visit === visit ? old : empty(visit)))
  }
  return {
    ...current,
    setTransitions(report: GeneratedBatchCuts | null) {
      const rows = prepareTransitions(report)
      update(old => {
        const retained = old.rows.filter(row => row.kind !== 'transition')
        if (!rows.length && retained.length === old.rows.length) return old
        const ids = new Set(retained.map(row => row.id))
        return { ...old, rows: [...rows.filter(row => !ids.has(row.id)), ...retained],
          included: old.included.filter(id => ids.has(id)), version: old.version + 1 }
      })
    },
    stageCutProposals(proposals: readonly StagedCutProposal[]) {
      update(old => {
        const staged = Array.from(new Map(proposals.map(proposal => ['proposed-cut/' + cutKey(proposal), proposal])).entries())
        const changed = new Set<string>()
        const ids = new Set(old.rows.map(row => row.id))
        const rows = old.rows.map(row => {
          if (row.kind !== 'proposed-cut') return row
          const proposal = staged.find(([id]) => id === row.id)?.[1]
          if (!proposal || JSON.stringify(row.proposal) === JSON.stringify(proposal)) return row
          changed.add(row.id)
          return { ...row, proposal }
        })
        const added = staged.filter(([id]) => !ids.has(id))
        if (!changed.size && !added.length) return old
        for (const [id, proposal] of added) rows.push({ id, kind: 'proposed-cut', proposal })
        return { ...old, rows, included: old.included.filter(id => !changed.has(id)), version: old.version + 1 }
      })
    },
    stageSplit(clip: ProjectedClip, pair: CutFramePair) {
      // Membership and the future right clip belong to a row, not to its frame.
      const row: SplitRow = { id: 'split/' + crypto.randomUUID(), kind: 'split', clip, pair, rightClipId: crypto.randomUUID() }
      update(old => old.rows.some(item => holdsBoundary(item, pair)) ? old : { ...old, rows: [...old.rows, row] })
    },
    include(id: string, include: boolean) {
      update(old => {
        if (!old.rows.some(row => row.id === id) || old.included.includes(id) === include) return old
        return { ...old, included: include ? [...old.included, id] : old.included.filter(key => key !== id),
          version: old.version + 1 }
      })
    },
    nudgeStarted(id: string, pts: string, signal: AbortSignal) {
      update(old => ({
        ...old,
        rows: old.rows.map(row => row.id === id && row.kind === 'split'
          ? { ...row, pendingNudge: { pts, signal }, issue: undefined } : row),
        version: old.version + 1,
      }))
    },
    nudgeFinished(id: string, pts: string, pair: CutFramePair | undefined, issue: string | undefined, signal: AbortSignal) {
      update(old => {
        const row = old.rows.find(item => item.id === id)
        if (row?.kind !== 'split' || signal.aborted || row.pendingNudge?.signal !== signal
            || row.pendingNudge.pts !== pts) return old
        let next = row.pair
        if (pair) {
          if (!sameSplitTarget(row.pair, pair) || pair.boundaryPts !== pts) {
            issue = 'The adjusted boundary does not match this split.'
          } else if (old.rows.some(item => item.id !== id && holdsBoundary(item, pair))) {
            // Check against the current rows after decode, including any split
            // staged while this read was pending. Neither row moves on conflict.
            issue = 'Split at ' + pair.splitTimelineTime + ' s (native PTS ' + pair.boundaryPts
              + ') is already staged for ' + row.clip.clipId + ' on ' + row.clip.trackId + '.'
          } else {
            next = pair
          }
        }
        return { ...old, rows: old.rows.map(item => item === row
          ? { ...row, pair: next, pendingNudge: undefined, issue } : item), version: old.version + 1 }
      })
    },
  }
}

export type EditSuggestionDraft = ReturnType<typeof useEditSuggestionDraft>

export function rowTitle(row: EditSuggestion) {
  if (row.kind === 'split') return 'Split · ' + row.clip.trackId + ' · ' + row.clip.clipId + ' at ' + row.pair.splitTimelineTime + ' s'
  const s = row.kind === 'transition' ? row.suggestion : row.proposal
  return 'Transition · ' + s.trackId + ' · ' + s.outgoingClipId + ' → ' + s.incomingClipId + ' at ' + s.cutTime + ' s'
}

function cutTarget(row: TransitionRow | ProposedCutRow) {
  return row.kind === 'transition' ? row.suggestion : row.proposal
}

function targets(row: EditSuggestion) {
  if (row.kind === 'split') return [row.clip.clipId]
  const cut = cutTarget(row)
  return [cut.outgoingClipId, cut.incomingClipId]
}

export function batchConflicts(rows: readonly EditSuggestion[]) {
  return rows.flatMap((row, offset) => rows.slice(offset + 1).flatMap<{ rows: [EditSuggestion, EditSuggestion]; clip?: string }>(other => {
    if (row.kind !== 'split' && other.kind !== 'split') {
      return cutKey(cutTarget(row)) === cutKey(cutTarget(other)) ? [{ rows: [row, other] }] : []
    }
    const shared = targets(row).find(clip => targets(other).includes(clip))
    return shared ? [{ rows: [row, other], clip: shared }] : []
  }))
}

export function savedLabelVersions(rows: readonly EditSuggestion[]) {
  return new Set(rows.flatMap(row => {
    const version = row.kind === 'proposed-cut' ? row.proposal.basis.savedLabelVersion
      : row.kind === 'transition' ? row.basis.savedLabelVersion : undefined
    if (version !== undefined) return [version]
    return []
  }))
}

export function batchPlan(rows: readonly EditSuggestion[]) {
  const steps: SemanticStep[] = []
  const owners: EditSuggestion[] = []
  const proposalBasis: StepProposalBasis[] = []
  const ranges: string[] = []
  for (const row of rows) {
    if (row.kind === 'split') {
      const draft = splitDraft(row.pair, row.clip, row.rightClipId)
      proposalBasis.push({ ...draft.proposalBasis[0], stepIndex: steps.length })
      steps.push(draft.step)
      owners.push(row)
      ranges.push(steps.length + '. ' + rowTitle(row) + ' · right clip ' + row.rightClipId, ...draft.ranges)
    } else {
      const recipe = cutTarget(row).transition
      const parameters = [recipe.definitionId, 'duration ' + recipe.duration + ' s',
        'direction' in recipe && 'direction ' + recipe.direction,
        'curve' in recipe && 'curve ' + recipe.curve].filter(Boolean).join(' · ')
      for (const step of row.kind === 'transition' ? row.steps : [row.proposal.step]) {
        proposalBasis.push({ ...(row.kind === 'transition' ? row.basis : row.proposal.basis), stepIndex: steps.length })
        steps.push(step)
        owners.push(row)
        const identity = 'parameters' in step && step.parameters && 'transitionId' in step.parameters
          ? step.parameters.transitionId : ('target' in step && step.target && 'transitionId' in step.target ? step.target.transitionId : '')
        ranges.push(steps.length + '. ' + rowTitle(row) + ' · ' + step.definitionId
          + (identity ? ' · transition ' + identity : '') + (step.definitionId.endsWith('.create') ? ' · ' + parameters : ''))
      }
    }
  }
  return { steps, owners, ranges, proposalBasis }
}

export function incompletePreview(body: SemanticBatch, result: SemanticBatchPreview, owners: readonly EditSuggestion[]) {
  if (body.batchId !== result.batchId || body.baseRevisionId !== result.baseRevisionId
      || body.baseContentHash !== result.baseContentHash || result.noOp !== false) {
    return 'The Preview does not describe this exact effective suggestion batch. Confirm is unavailable.'
  }
  if (result.steps.length !== body.operations.length || result.outcomes?.length !== body.operations.length) {
    return 'The Preview did not cover every selected operation. Confirm is unavailable.'
  }
  const bad = body.operations.findIndex((operation, index) =>
    result.steps[index].index !== index || result.steps[index].definitionId !== operation.definitionId
    || result.outcomes?.[index].index !== index || result.outcomes?.[index].status !== 'APPLIED')
  if (bad !== -1) return 'The Preview did not apply ' + rowTitle(owners[bad]) + '. Revise the selection.'
}


export type RangeIntent = 'keep' | 'gap' | 'isolate'
export type RangeCue = { cueId: string; from: Rational; until: Rational; text: string }

export function rangeTime(raw: string) {
  if (raw.length > 48) return null
  const value = parseRational(raw) ?? decimalCursor(raw.trim())
  return value && value.numerator >= 0n && value.numerator <= 9223372036854775807n
    && value.denominator <= 9223372036854775807n ? value : null
}

export function supportsRange(p: TimelineProjection, c: ProjectedClip, locks: readonly string[]) {
  return !locks.includes(c.trackId) && !p.rangeProtected && !c.rangeProtected &&
    c.direction === 'FORWARD' && !c.freezePosition && compare(c.rate, ZERO) > 0 &&
    !audioRouteFor(p, c.trackId, c.clipId) && !c.audioFades && !c.layer && !c.mask &&
    !c.pictureChannels && !c.gainKeys && !c.opacityKeys && !c.positionKeys && !c.scaleKeys &&
    !p.transitions.some(t => [t.incomingClipId, t.outgoingClipId].includes(c.clipId))
}

export const span = (a: Rational, b: Rational) => '[' + formatRational(a) + ', ' + formatRational(b) + ')'

export function rangePlan(c: ProjectedClip, a: Rational, b: Rational, action: RangeIntent, id: string) {
  const left = subtract(a, c.start), right = subtract(c.end, b)
  const length = subtract(b, a)
  if ([left, right].some(d => compare(d, ZERO) < 0) || compare(length, MIN_VISIBLE_DURATION) < 0
      || [left, right].some(d => d.numerator && compare(d, MIN_VISIBLE_DURATION) < 0)) return null
  const lo = sourceTimeAt(c, a), hi = sourceTimeAt(c, b)
  if (compare(lo, c.sourceStart) < 0 || compare(hi, c.sourceEnd) > 0 || compare(lo, hi) >= 0) return null
  if (!left.numerator && !right.numerator) return null
  const steps: SemanticStep[] = []
  const target = { clipId: c.clipId }
  const trim = (edge: 'START' | 'END', delta: Rational) => {
    if (delta.numerator) steps.push({ definitionId: 'timeline.trim', target, parameters: { edge, delta: formatRational(delta) } })
  }
  const split = (at: Rational, rightClipId: string) => steps.push({ definitionId: 'timeline.clip.split', target,
    parameters: { rightClipId, splitTimelineTime: formatRational(at) } })
  const middle = left.numerator && action !== 'keep' ? 'mid-' + id : c.clipId
  if (action === 'keep') {
    trim('START', left)
    trim('END', right)
  } else if (action === 'gap' && (!left.numerator || !right.numerator)) {
    trim(left.numerator ? 'END' : 'START', length)
  } else {
    if (right.numerator) split(b, 'tail-' + id)
    if (left.numerator) split(a, middle)
    if (action === 'gap') steps.push({ definitionId: 'timeline.delete', target: { clipId: middle }, parameters: {} })
  }
  const after = [
    ...(action !== 'keep' && left.numerator ? [span(c.start, a)] : []),
    ...(action !== 'gap' ? [span(a, b)] : []),
    ...(action !== 'keep' && right.numerator ? [span(b, c.end)] : []),
  ]
  return { steps: steps as [SemanticStep, ...SemanticStep[]], after, middle, source: span(lo, hi) }
}

export function coversPlan(body: SemanticBatch, result: SemanticBatchPreview, clip: ProjectedClip) {
  if (body.batchId !== result.batchId || body.baseRevisionId !== result.baseRevisionId ||
      body.baseContentHash !== result.baseContentHash || !result.finalCandidateHash ||
      result.finalCandidateHash === body.baseContentHash || result.noOp !== false ||
      result.steps.length !== body.operations.length || result.outcomes?.length !== body.operations.length ||
      result.steps[result.steps.length - 1]?.candidateHash !== result.finalCandidateHash) return false
  let end = clip.end
  return body.operations.every((op, i) => {
    const step = result.steps[i]
    if (step.index !== i || step.definitionId !== op.definitionId || !step.candidateHash ||
        result.outcomes?.[i].index !== i || result.outcomes[i].status !== 'APPLIED' ||
        !('target' in op) || !op.target || !('clipId' in op.target)) return false
    const id = op.target.clipId
    let expected: string[]
    if (op.definitionId === 'timeline.delete') expected = ['remove(' + id + ')']
    else {
      if (op.definitionId === 'timeline.trim') {
        if (op.parameters.edge === 'END') end = subtract(end, parseRational(op.parameters.delta)!)
      } else if (op.definitionId === 'timeline.clip.split') end = parseRational(op.parameters.splitTimelineTime)!
      else return false
      expected = ['replace(' + id + ',' + formatRational(end) + ')']
      if (op.definitionId === 'timeline.clip.split') expected.push('add(' + clip.trackId + ',' + op.parameters.rightClipId + ')')
    }
    return step.changes.length === expected.length && step.changes.every((c, j) => c.primary && c.identity === expected[j])
  })
}
