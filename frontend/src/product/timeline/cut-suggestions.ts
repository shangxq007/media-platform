import type { ProposalBasis } from './proposal-basis'
import type { CanonicalHeadReference } from './gateways'
import { readCutRoleBinding, type CutRoleBinding } from './template-cut-binding'
import { readVideoTransitionRecipe, resolveVideoTransitionCut, savedVideoTransitionAt,
  type TransitionCutBinding, type VideoTransitionRecipe } from './transition-paste-plan'
import type { ProjectedTransition, SharedTransitionCut } from './timeline-projection'
import { formatRational, parseRational } from './trim'

export const CUT_SUGGESTIONS_SCHEMA = 'platform.cut-suggestions.v1'

export interface CutSuggestion extends TransitionCutBinding {
  id: string
  projectId: string
  baseRevisionId: string
  baseContentHash: string
  transition: VideoTransitionRecipe
  reason: string
}

export interface LocatedCutSuggestion {
  suggestion: CutSuggestion
  claim: CutRoleBinding
  cutKey: string
  visit: number
  basis: ProposalBasis
}

const object = (v: unknown): Record<string, unknown> | undefined =>
  v !== null && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : undefined

function field(v: unknown, label: string): string {
  if (typeof v !== 'string' || !v.trim()) throw new Error(label + ' is required.')
  return v.trim()
}

export function readCutSuggestions(value: unknown): CutSuggestion[] {
  const file = object(value)
  if (file?.schemaVersion !== CUT_SUGGESTIONS_SCHEMA || !Array.isArray(file.suggestions)) {
    throw new Error('Use the ' + CUT_SUGGESTIONS_SCHEMA + ' suggestion format.')
  }
  const seen = new Set<string>()
  return file.suggestions.map((value, index) => {
    const row = object(value)
    const id = field(row?.id, 'Suggestion ' + (index + 1) + ' ID')
    if (seen.has(id)) throw new Error('Ambiguous suggestion ID "' + id + '". Use one entry per ID.')
    seen.add(id)
    try {
      const trackId = field(row?.trackId, 'Track ID for an unambiguous cut')
      const cutTime = parseRational(field(row?.cutTime, 'Exact cut time'))
      if (!cutTime || cutTime.numerator < 0n) throw new Error('Use an exact nonnegative rational cut time.')
      const reason = field(row?.reason, 'Reason')
      if (reason.length > 240) throw new Error('Keep the reason to 240 characters or fewer.')
      return { id, trackId, cutTime: formatRational(cutTime), reason,
        projectId: field(row?.projectId, 'Project ID'),
        baseRevisionId: field(row?.baseRevisionId, 'Base revision ID'),
        baseContentHash: field(row?.baseContentHash, 'Base content hash'),
        outgoingClipId: field(row?.outgoingClipId, 'Outgoing clip ID'),
        incomingClipId: field(row?.incomingClipId, 'Incoming clip ID'), transition: readVideoTransitionRecipe(row?.transition) }
    } catch (error) {
      throw new Error('Suggestion "' + id + '": ' + (error instanceof Error ? error.message : 'Invalid suggestion.'))
    }
  })
}

export function suggestionPinIssue(suggestion: Pick<CutSuggestion, 'projectId' | 'baseRevisionId' | 'baseContentHash'>, head: Pick<CanonicalHeadReference, 'projectId' | 'revisionId' | 'contentHash'> | null): string | null {
  if (!head) return 'Load the current editing revision to locate this suggestion.'
  if (suggestion.projectId !== head.projectId) return 'Suggestion belongs to another project.'
  if (suggestion.baseRevisionId !== head.revisionId || suggestion.baseContentHash !== head.contentHash) {
    return 'Suggestion is pinned to a different revision. Load a suggestion for the current revision.'
  }
  return null
}

export function locateCutSuggestion(
  suggestion: CutSuggestion, head: CanonicalHeadReference, tenantId: string,
  cuts: readonly SharedTransitionCut[], transitions: readonly ProjectedTransition[],
): Omit<LocatedCutSuggestion, 'visit' | 'basis'> {
  const issue = suggestionPinIssue(suggestion, head)
  if (issue) throw new Error(issue)
  try {
    const claim = readCutRoleBinding({ role: suggestion.id, transition: suggestion.transition }, {
      tenantId, projectId: suggestion.projectId, baseRevisionId: suggestion.baseRevisionId,
      baseContentHash: suggestion.baseContentHash, bindings: [{ ...suggestion, role: suggestion.id }],
    })
    const cut = resolveVideoTransitionCut(cuts, claim.resolvedRole)
    savedVideoTransitionAt(transitions, cut)
    return { suggestion, claim, cutKey: cut.key }
  } catch (error) {
    throw new Error('Suggestion "' + suggestion.id + '": ' + (error instanceof Error ? error.message : 'Cut unavailable.'))
  }
}
