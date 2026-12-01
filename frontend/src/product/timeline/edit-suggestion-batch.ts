import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { CutFramePair } from '../../api/source-cut-candidates'
import type { SemanticBatchPreview } from '../../api/formal-render'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import type { CutDecision } from './cut-suggestion-generation'
import type { CutSuggestion } from './cut-suggestions'
import type { DecisionLabelInput } from './CutDecisionEvidence'
import type { GardenExpoRecapPlan, RecapBasis } from './garden-expo-recap'
import type { ProjectedClip, TimelineProjection } from './timeline-projection'
import { planVideoTransitionBatch } from './transition-paste-plan'
import { splitDraft } from './split-suggestion'

export interface GeneratedBatchCuts {
  suggestions: readonly CutSuggestion[]
  decisions: readonly CutDecision[]
  timeline: TimelineProjection
  labelInput: DecisionLabelInput
}

interface TransitionRow {
  kind: 'transition'
  id: string
  suggestion: CutSuggestion
  decision: CutDecision
  timeline: TimelineProjection
  labelInput: DecisionLabelInput
  steps: readonly SemanticStep[]
  issue?: string
  recapBasis?: RecapBasis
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

function holdsBoundary(row: TransitionRow | SplitRow, pair: CutFramePair) {
  return row.kind === 'split' && sameSplitTarget(row.pair, pair) && row.pair.boundaryPts === pair.boundaryPts
}

export type EditSuggestion = TransitionRow | SplitRow

type Visit = { scope: string }
interface Draft {
  visit: Visit
  version: number
  rows: EditSuggestion[]
  included: string[]
  recap?: { key: string; basis: RecapBasis; roleChanged: boolean; labelChanged?: number }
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
    return [{ id, kind: 'transition', suggestion, decision, timeline: report.timeline, labelInput: report.labelInput, steps, issue }]
  }) ?? []
}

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
        const retained = old.rows.filter(row => row.kind === 'split' || row.recapBasis)
        if (!rows.length && retained.length === old.rows.length) return old
        const ids = new Set(retained.map(row => row.id))
        return { ...old, rows: [...rows.filter(row => !ids.has(row.id)), ...retained],
          included: old.included.filter(id => ids.has(id)), version: old.version + 1 }
      })
    },
    observeRecap(plan: GardenExpoRecapPlan) {
      update(old => {
        const staged = old.recap
        if (!staged) return old
        const roleChanged = plan.key !== staged.key
        const labelChanged = plan.basis.labelVersion !== staged.basis.labelVersion ? plan.basis.labelVersion : staged.labelChanged
        if (roleChanged === staged.roleChanged && labelChanged === staged.labelChanged) return old
        return { ...old, recap: { ...staged, roleChanged, labelChanged }, version: old.version + 1 }
      })
    },
    staleRecap(basis: RecapBasis, observed: number) {
      update(old => {
        const staged = old.recap
        if (!staged || staged.basis !== basis || staged.labelChanged === observed) return old
        return { ...old, recap: { ...staged, labelChanged: observed }, version: old.version + 1 }
      })
    },
    stageRecap(plan: GardenExpoRecapPlan, timeline: TimelineProjection) {
      const prepared = prepareTransitions({ suggestions: plan.suggestions, decisions: plan.decisions, timeline,
        labelInput: { kind: 'saved', version: plan.basis.labelVersion } })
      update(old => {
        const staged = old.recap
        if (staged?.labelChanged !== undefined && staged.labelChanged !== plan.basis.labelVersion) return old
        if (staged?.key === plan.key && staged.labelChanged === undefined && !staged.roleChanged) return old
        const replacements = new Map(prepared.map(row => {
          const earlier = old.rows.find(item => item.id === row.id && item.kind === 'transition')
          const same = earlier?.kind === 'transition' && !earlier.issue && !row.issue
            && JSON.stringify(earlier.suggestion.transition) === JSON.stringify(row.suggestion.transition)
          return [row.id, { ...row, steps: same ? earlier.steps : row.steps, recapBasis: plan.basis }] as const
        }))
        const rows = old.rows.flatMap(row => {
          const replacement = replacements.get(row.id)
          if (replacement) { replacements.delete(row.id); return [replacement] }
          return row.kind === 'transition' && row.recapBasis ? [] : [row]
        }).concat([...replacements.values()])
        const ids = new Set(rows.map(row => row.id))
        return { ...old, rows, included: old.included.filter(id => ids.has(id)), version: old.version + 1,
          recap: { key: plan.key, basis: plan.basis, roleChanged: false } }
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
  const s = row.suggestion
  return 'Transition · ' + s.trackId + ' · ' + s.outgoingClipId + ' → ' + s.incomingClipId + ' at ' + s.cutTime + ' s'
}

function targets(row: EditSuggestion) {
  return row.kind === 'split' ? [row.clip.clipId] : [row.suggestion.outgoingClipId, row.suggestion.incomingClipId]
}

export function batchConflicts(rows: readonly EditSuggestion[]) {
  return rows.flatMap((row, offset) => rows.slice(offset + 1).flatMap(other => {
    if (row.kind !== 'split' && other.kind !== 'split') return []
    const shared = targets(row).find(clip => targets(other).includes(clip))
    return shared ? [{ rows: [row, other], clip: shared }] : []
  }))
}

export function batchPlan(rows: readonly EditSuggestion[]) {
  const steps: SemanticStep[] = []
  const owners: EditSuggestion[] = []
  const ranges: string[] = []
  for (const row of rows) {
    if (row.kind === 'split') {
      const draft = splitDraft(row.pair, row.clip, row.rightClipId)
      steps.push(draft.step)
      owners.push(row)
      ranges.push(steps.length + '. ' + rowTitle(row) + ' · right clip ' + row.rightClipId, ...draft.ranges)
    } else {
      const recipe = row.suggestion.transition
      const parameters = [recipe.definitionId, 'duration ' + recipe.duration + ' s',
        'direction' in recipe && 'direction ' + recipe.direction,
        'curve' in recipe && 'curve ' + recipe.curve].filter(Boolean).join(' · ')
      for (const step of row.steps) {
        steps.push(step)
        owners.push(row)
        const identity = 'parameters' in step && step.parameters && 'transitionId' in step.parameters
          ? step.parameters.transitionId : ('target' in step && step.target && 'transitionId' in step.target ? step.target.transitionId : '')
        ranges.push(steps.length + '. ' + rowTitle(row) + ' · ' + step.definitionId
          + (identity ? ' · transition ' + identity : '') + (step.definitionId.endsWith('.create') ? ' · ' + parameters : ''))
      }
    }
  }
  return { steps, owners, ranges }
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
