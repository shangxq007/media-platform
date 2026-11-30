import type { TransitionOperation, VideoTransitionDefinition } from '../../api/app/transition-catalog'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import type { ProjectedTransition, SharedTransitionCut } from './timeline-projection'
import { compare, formatRational, subtract, type Rational } from './trim'

// Stable control values for existing editor shortcuts; eligibility and operation IDs are registry data.
const controlIds: Readonly<Record<string, string>> = {
  'video.cross-dissolve': 'dissolve', 'video.horizontal-wipe': 'wipe',
  'video.vertical-wipe': 'vertical-wipe', 'video.horizontal-push': 'push', 'video.vertical-push': 'vertical-push',
}
export const controlId = (id: string) => controlIds[id] ?? id

export const transitionValueLabel: Readonly<Record<string, string>> = {
  LEFT_TO_RIGHT: 'Left to right', RIGHT_TO_LEFT: 'Right to left', TOP_TO_BOTTOM: 'Top to bottom',
  BOTTOM_TO_TOP: 'Bottom to top', LEFT: 'Push left', RIGHT: 'Push right', UP: 'Push up', DOWN: 'Push down',
  LINEAR: 'Linear', SMOOTHSTEP: 'Ease in/out',
}

export const isWipe = (definition: VideoTransitionDefinition | undefined) => !!definition?.definitionId.includes('wipe')
export const isPush = (definition: VideoTransitionDefinition | undefined) => !!definition?.definitionId.endsWith('-push')

export function savedVideoDefinition(definitions: readonly VideoTransitionDefinition[], saved: ProjectedTransition) {
  return definitions.find(row => row.definitionId === saved.definitionId && row.format === saved.definitionVersion)
}

export function describeIncomingHandle(cut: SharedTransitionCut, duration: Rational) {
  const available = subtract(cut.right.end, cut.right.start)
  const common = 'Incoming ' + cut.right.clipId + ' · required ' + formatRational(duration)
    + ' s · authored span ' + formatRational(available) + ' s'
  return compare(duration, available) > 0
    ? common + ' · short by ' + formatRational(subtract(duration, available)) + ' s'
    : common
}

function registeredStep(operation: TransitionOperation, target: { clipId: string } | { transitionId: string },
  values: Readonly<Record<string, string | undefined>>): SemanticStep {
  const parameters: Record<string, string> = {}
  for (const [key, field] of Object.entries(operation.parameters)) {
    const value = values[key]
    if (value === undefined) {
      if (field.required) throw new Error('The registered operation requires ' + key)
    } else {
      if (field.allowedValues?.length && !field.allowedValues.includes(value)) throw new Error('Unsupported ' + key + ' for this transition')
      parameters[key] = value
    }
  }
  // The authorized catalog provides the same V3 IDs, versions and wire fields as the generated batch union.
  return { definitionId: operation.id, version: operation.version, target,
    ...(Object.keys(parameters).length ? { parameters } : {}) } as SemanticStep
}

/** Compose the existing typed transition operations. Preview owns all feasibility and validation. */
export function planCatalogTransition(
  definition: VideoTransitionDefinition, cut: SharedTransitionCut,
  values: { duration: string; direction?: string; curve?: string },
  existing: { saved: ProjectedTransition; definition: VideoTransitionDefinition } | undefined,
  remove: boolean, allocate: () => string,
): [SemanticStep, ...SemanticStep[]] {
  const t = definition.transition
  const id = existing?.saved.transitionId ?? allocate()
  if (remove && existing) return [registeredStep(existing.definition.transition.delete, { transitionId: id }, {})]
  if (existing?.definition === definition) {
    const wants: Partial<typeof values> = { ...values }
    if (!t.update.parameters.duration?.required && values.duration === formatRational(existing.saved.duration)) delete wants.duration
    if (!t.update.parameters.direction?.required && values.direction === (existing.saved.pushDirection ?? existing.saved.wipeDirection)) delete wants.direction
    return [registeredStep(t.update, { transitionId: id }, wants)]
  }
  const create = registeredStep(t.create, { clipId: cut.left.clipId },
    { ...values, transitionId: id, incomingClipId: cut.right.clipId })
  return existing
    ? [registeredStep(existing.definition.transition.delete, { transitionId: id }, {}), create]
    : [create]
}
