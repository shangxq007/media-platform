import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import {
  isVerticalPushDirection, isVerticalWipeDirection, sharedTransitionCuts,
  type ProjectedTrack, type ProjectedTransition, type SharedTransitionCut,
} from './timeline-projection'
import { compare, formatRational, parseRational } from './trim'

type ParametersOf<Id extends SemanticStep['definitionId']> =
  Extract<SemanticStep, { definitionId: Id }> extends { parameters: infer P }
    ? Omit<P, 'transitionId' | 'incomingClipId'> : never

export type VideoTransitionRecipe =
  | ({ definitionId: 'video.cross-dissolve' } & ParametersOf<'timeline.transition.cross-dissolve.create'>)
  | ({ definitionId: 'video.wipe-left-to-right' } & ParametersOf<'timeline.transition.wipe-left-to-right.create'>)
  | ({ definitionId: 'video.horizontal-wipe' } & ParametersOf<'timeline.transition.horizontal-wipe.create'>)
  | ({ definitionId: 'video.vertical-wipe' } & ParametersOf<'timeline.transition.vertical-wipe.create'>)
  | ({ definitionId: 'video.wipe-easing' } & ParametersOf<'timeline.transition.wipe-easing.create'>)
  | ({ definitionId: 'video.horizontal-push' } & ParametersOf<'timeline.transition.horizontal-push.create'>)
  | ({ definitionId: 'video.vertical-push' } & ParametersOf<'timeline.transition.vertical-push.create'>)

export interface TransitionCutBinding {
  trackId: string
  outgoingClipId: string
  incomingClipId: string
  cutTime: string
}

export function bindTransitionCut(cut: SharedTransitionCut): TransitionCutBinding {
  return { trackId: cut.trackId, outgoingClipId: cut.left.clipId, incomingClipId: cut.right.clipId,
    cutTime: formatRational(cut.time) }
}

export function readVideoTransitionRecipe(input: unknown): VideoTransitionRecipe {
  if (!input || typeof input !== 'object') throw new Error('Video transition parameters are required')
  const { definitionId, duration: rawDuration, direction, curve } = input as Record<string, unknown>
  const parsed = parseRational(typeof rawDuration === 'string' ? rawDuration : null)
  if (!parsed || parsed.numerator <= 0n) throw new Error('Transition duration must be a positive exact rational')
  const duration = formatRational(parsed)
  const horizontalWipe = direction === 'LEFT_TO_RIGHT' || direction === 'RIGHT_TO_LEFT'
  const validCurve = curve === 'LINEAR' || curve === 'SMOOTHSTEP'
  switch (definitionId) {
    case 'video.cross-dissolve':
    case 'video.wipe-left-to-right':
      if (direction === undefined && curve === undefined) return { definitionId, duration }
      break
    case 'video.horizontal-wipe':
      if (horizontalWipe && curve === undefined) return { definitionId, duration, direction }
      break
    case 'video.vertical-wipe':
      if (isVerticalWipeDirection(direction) && curve === undefined) return { definitionId, duration, direction }
      break
    case 'video.wipe-easing':
      if ((horizontalWipe || isVerticalWipeDirection(direction)) && validCurve) return { definitionId, duration, direction, curve }
      break
    case 'video.horizontal-push':
      if ((direction === 'LEFT' || direction === 'RIGHT') && validCurve) return { definitionId, duration, direction, curve }
      break
    case 'video.vertical-push':
      if (isVerticalPushDirection(direction) && validCurve) return { definitionId, duration, direction, curve }
      break
  }
  throw new Error('Unsupported video transition definition, direction or curve')
}

export function recipeFromSaved(saved: ProjectedTransition): VideoTransitionRecipe | null {
  try {
    return readVideoTransitionRecipe({
      definitionId: saved.definitionId, duration: formatRational(saved.duration),
      direction: saved.definitionId === 'video.wipe-left-to-right' ? undefined : saved.pushDirection ?? saved.wipeDirection,
      curve: saved.wipeCurve,
    })
  } catch {
    return null
  }
}

export function deleteSavedTransition(saved: ProjectedTransition): SemanticStep {
  const target = { transitionId: saved.transitionId }
  if (saved.audioCrossfade) return { definitionId: 'timeline.transition.audio-crossfade.delete', target }
  switch (saved.definitionId) {
    case 'video.wipe-left-to-right': return { definitionId: 'timeline.transition.wipe-left-to-right.delete', target }
    case 'video.horizontal-wipe': return { definitionId: 'timeline.transition.horizontal-wipe.delete', target }
    case 'video.vertical-wipe': return { definitionId: 'timeline.transition.vertical-wipe.delete', target }
    case 'video.wipe-easing': return { definitionId: 'timeline.transition.wipe-easing.delete', target }
    case 'video.horizontal-push': return { definitionId: 'timeline.transition.horizontal-push.delete', target }
    case 'video.vertical-push': return { definitionId: 'timeline.transition.vertical-push.delete', target }
    default: return { definitionId: 'timeline.transition.cross-dissolve.delete', target }
  }
}

function createVideoTransition(recipe: VideoTransitionRecipe, cut: SharedTransitionCut, transitionId: string): SemanticStep {
  const target = { clipId: cut.left.clipId }
  const timing = { transitionId, incomingClipId: cut.right.clipId, duration: recipe.duration }
  switch (recipe.definitionId) {
    case 'video.cross-dissolve': return { definitionId: 'timeline.transition.cross-dissolve.create', target, parameters: timing }
    case 'video.wipe-left-to-right': return { definitionId: 'timeline.transition.wipe-left-to-right.create', target, parameters: timing }
    case 'video.horizontal-wipe': return { definitionId: 'timeline.transition.horizontal-wipe.create', target, parameters: { ...timing, direction: recipe.direction } }
    case 'video.vertical-wipe': return { definitionId: 'timeline.transition.vertical-wipe.create', target, parameters: { ...timing, direction: recipe.direction } }
    case 'video.wipe-easing': return { definitionId: 'timeline.transition.wipe-easing.create', target, parameters: { ...timing, direction: recipe.direction, curve: recipe.curve } }
    case 'video.horizontal-push': return { definitionId: 'timeline.transition.horizontal-push.create', target, parameters: { ...timing, direction: recipe.direction, curve: recipe.curve } }
    case 'video.vertical-push': return { definitionId: 'timeline.transition.vertical-push.create', target, parameters: { ...timing, direction: recipe.direction, curve: recipe.curve } }
  }
}

export function savedVideoTransitionAt(transitions: readonly ProjectedTransition[], cut: SharedTransitionCut) {
  const matches = transitions.filter(t => t.outgoingHandle && !t.audioCrossfade
    && t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId)
  if (matches.length > 1) throw new Error('Ambiguous saved transition at the bound cut')
  return matches[0]
}

export function resolveVideoTransitionCut(cuts: readonly SharedTransitionCut[], target: TransitionCutBinding): SharedTransitionCut {
  if (!target || ![target.trackId, target.outgoingClipId, target.incomingClipId]
    .every(id => typeof id === 'string' && id.trim())) {
    throw new Error('Every target must bind a track and both clip IDs')
  }
  const time = parseRational(target.cutTime)
  if (!time) throw new Error('Every target must bind an exact cut time')
  const matches = cuts.filter(c => c.trackId === target.trackId && c.left.clipId === target.outgoingClipId
    && c.right.clipId === target.incomingClipId && compare(c.time, time) === 0)
  if (matches.length !== 1) {
    throw new Error((matches.length === 0 ? 'Missing' : 'Ambiguous') + ' video cut on ' + target.trackId
      + ' for ' + target.outgoingClipId + ' → ' + target.incomingClipId + ' at ' + formatRational(time) + ' s')
  }
  return matches[0]
}

/** Prepare wire steps only. The server owns handle validation, persistence, and preview digests. */
export function planVideoTransitionBatch(
  tracks: readonly ProjectedTrack[], transitions: readonly ProjectedTransition[],
  recipe: VideoTransitionRecipe, targets: readonly TransitionCutBinding[],
  allocateTransitionId: () => string,
): [SemanticStep, ...SemanticStep[]] {
  if (!Array.isArray(targets) || targets.length === 0) throw new Error('Select at least one video cut')
  const cuts = sharedTransitionCuts(tracks, 'VIDEO')
  const seen = new Set<string>()
  const bound = targets.map(target => {
    const cut = resolveVideoTransitionCut(cuts, target)
    if (seen.has(cut.key)) throw new Error('Ambiguous selection: the same video cut was supplied twice')
    seen.add(cut.key)
    return { cut, saved: savedVideoTransitionAt(transitions, cut) }
  })
  const ids = new Set(transitions.map(t => t.transitionId))
  const operations = bound.flatMap(({ cut, saved }) => {
    if (saved) return [deleteSavedTransition(saved), createVideoTransition(recipe, cut, saved.transitionId)]
    const id = allocateTransitionId()
    if (!id || ids.has(id)) throw new Error('A new transition ID must be non-empty and unique')
    ids.add(id)
    return [createVideoTransition(recipe, cut, id)]
  })
  const [first, ...rest] = operations
  return [first, ...rest]
}
