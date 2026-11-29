import { readVideoTransitionRecipe, type TransitionCutBinding, type VideoTransitionRecipe } from './transition-paste-plan'
import { formatRational, parseRational } from './trim'

interface ProjectPin {
  tenantId: string
  projectId: string
  baseRevisionId: string
  baseContentHash: string
}

export interface CutRoleBinding {
  scope: ProjectPin
  recipe: VideoTransitionRecipe
  resolvedRole: TransitionCutBinding & { role: string; projectId: string }
}

const record = (value: unknown): Record<string, unknown> | undefined =>
  value !== null && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : undefined
const text = (value: unknown): value is string => typeof value === 'string' && value.trim().length > 0
const only = (value: Record<string, unknown>, keys: readonly string[]) => Object.keys(value).every(key => keys.includes(key))

/** Parse one role claim against its project pin. The N46 planner still resolves the eligible cut. */
export function readCutRoleBinding(template: unknown, input: unknown): CutRoleBinding {
  const data = record(template)
  const role = data?.role
  if (!text(role)) throw new Error('The reusable template must name a cut role')
  const fail = (reason: string): never => { throw new Error('Role "' + role + '": ' + reason) }
  const transition = record(data?.transition)
  if (!data || !only(data, ['role', 'transition']) || !transition
      || !only(transition, ['definitionId', 'duration', 'direction', 'curve'])) {
    return fail('the reusable template may contain only the role and typed transition settings')
  }
  let recipe
  try { recipe = readVideoTransitionRecipe(transition) }
  catch (error) { return fail(error instanceof Error ? error.message : 'invalid transition settings') }
  const bindings = record(input)
  const { tenantId, projectId, baseRevisionId, baseContentHash } = bindings ?? {}
  if (!text(tenantId) || !text(projectId) || !text(baseRevisionId) || !text(baseContentHash)) {
    return fail('the binding needs a tenant, project, pinned revision and content hash')
  }
  const candidates = (Array.isArray(bindings?.bindings) ? bindings.bindings : []).flatMap(value => {
    const candidate = record(value)
    return candidate?.role === role ? [candidate] : []
  })
  if (candidates.length === 0) return fail('missing cut binding')
  if (candidates.length !== 1) return fail('ambiguous cut binding')
  const match = candidates[0]
  if (match.projectId !== projectId) return fail('cut binding belongs to another project')
  const { trackId, outgoingClipId, incomingClipId, cutTime } = match
  const time = parseRational(typeof cutTime === 'string' ? cutTime : null)
  if (!text(trackId) || !text(outgoingClipId) || !text(incomingClipId) || !time || time.numerator < 0n) {
    return fail('cut binding needs a track, outgoing clip, incoming clip and exact cut time')
  }
  return {
    scope: { tenantId, projectId, baseRevisionId, baseContentHash }, recipe,
    resolvedRole: { role, projectId, trackId, outgoingClipId, incomingClipId, cutTime: formatRational(time) },
  }
}
