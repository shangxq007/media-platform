import { z } from 'zod'
import type { SemanticStep } from '../contracts/semantic-batch.generated'
import { editorialSymbol, vocabularySchema } from '../product/timeline/editorial-vocabulary'
import { transitionPolicySchema } from '../product/timeline/cut-suggestion-generation'
import type { TimelineRevisionPin } from '../product/timeline/timeline-video-clips'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'

export const sourceReelRecipe = 'timeline.source-reel-assembly.v1'
const existingCutRecipe = 'timeline.existing-cut-transitions.v1'
const recipe = z.enum([sourceReelRecipe, existingCutRecipe])
const time = z.string().regex(/^(?:0|\d+\/[1-9]\d*)$/)
const inputTime = z.string().regex(/^[0-9]{1,12}(?:\/[1-9][0-9]{0,11})?$/)
const pick = z.enum(['EARLIEST_ON_REEL', 'LONGEST_SAVED_RANGE', 'REQUIRE_CHOICE'])
const media = z.enum(['PICTURE_ONLY', 'PICTURE_AND_EMBEDDED_AUDIO'])
const audio = z.enum(['NO_SOURCE_AUDIO_ROUTE', 'SOURCE_AUDIO_AT_UNITY'])
const slot = z.strictObject({ role: editorialSymbol, pick, mediaRequirement: media.optional(), audio: audio.optional(),
  length: z.enum(['KEEP_FULL', 'FIT_TARGET']).optional() })
const cut = z.strictObject({ from: editorialSymbol, to: editorialSymbol })
export const templateSchema = z.strictObject({
  schema: z.literal('platform.editorial-template.v1'), recipe,
  id: editorialSymbol, version: z.number().int().positive().max(2147483647), title: z.string().min(1).max(120),
  vocabulary: vocabularySchema, slots: z.array(slot).min(1).max(195), cuts: z.array(cut).max(200).optional(),
  reel: z.strictObject({ defaultDuration: inputTime.optional(), minimumFitDuration: inputTime }).optional(),
  transitionPolicy: transitionPolicySchema.optional(),
})
export type EditorialTemplate = z.infer<typeof templateSchema>

const id = z.string().min(1)
const coordinates = z.object({ trackId: id, clipId: id })
const candidate = coordinates.extend({ sourceIn: time.nullable(), sourceOut: time.nullable() })
export type ClipRef = z.infer<typeof coordinates>
export type TemplatePlanInput = { template: EditorialTemplate; bindings?: (ClipRef & { role: string })[];
  choices?: Record<string, ClipRef>; targetDuration?: string; savedLabelVersion?: number }
const proposalId = /^timeline\.(?:delete|media-clip\.add|transition\.(?:cross-dissolve|wipe-left-to-right|horizontal-wipe|vertical-wipe|wipe-easing|horizontal-push|vertical-push)\.create)$/
const step = z.custom<SemanticStep>(value => {
  if (typeof value !== 'object' || value === null) return false
  const row = value as Record<string, unknown>
  return typeof row.definitionId === 'string' && (proposalId.test(row.definitionId) || row.definitionId === 'audio.gain.set')
    && row.version === '1.0' && row.parameters !== null && typeof row.parameters === 'object'
})
const planSchema = z.object({
  basis: z.object({ projectId: id, baseRevisionId: id, baseContentHash: id, templateId: editorialSymbol,
    templateVersion: z.number().int().positive(), templateDigest: z.string().regex(/^[a-f0-9]{64}$/), recipe,
    vocabularyId: editorialSymbol, vocabularyVersion: z.number().int().positive(), savedLabelVersion: z.number().int().positive().nullable() }),
  roles: z.array(z.object({ id: editorialSymbol, candidates: z.array(candidate), selected: coordinates.nullable() })),
  shots: z.array(coordinates.extend({ role: editorialSymbol, sourceIn: time, sourceOut: time,
    timelineIn: time, timelineOut: time, mediaRequirement: media, audio })),
  cuts: z.array(cut.extend({ trackId: id.nullable(), cutTime: time.nullable(), outgoingClipId: id.nullable(), incomingClipId: id.nullable(),
    outcome: z.enum(['UNBOUND', 'NOT_A_SHARED_CUT', 'KEEP_TRANSITION', 'KEEP_HARD_CUT', 'SUGGEST']), reason: id,
    transition: z.object({ definitionId: id, duration: inputTime }).nullable() })),
  targetDuration: time.nullable(), duration: time.nullable(), shortfall: time.nullable(),
  operations: z.array(step).max(200), issues: z.array(id), exclusions: z.array(id),
})
export type EditorialPlan = z.infer<typeof planSchema>

export async function planEditorialTemplate(pin: TimelineRevisionPin, input: TemplatePlanInput, signal: AbortSignal) {
  const path = '/render/projects/' + encodeURIComponent(pin.projectId)
    + '/timeline/revisions/' + encodeURIComponent(pin.baseRevisionId) + '/editorial-template-plan'
  const result = planSchema.parse(await sessionBoundRequest(config => versionlessApi.post(path,
    { ...input, baseContentHash: pin.baseContentHash }, config), signal))
  const b = result.basis
  const t = input.template
  if (b.projectId !== pin.projectId || b.baseRevisionId !== pin.baseRevisionId || b.baseContentHash !== pin.baseContentHash
      || b.templateId !== t.id || b.templateVersion !== t.version || b.recipe !== t.recipe
      || b.vocabularyId !== t.vocabulary.id || b.vocabularyVersion !== t.vocabulary.version
      || (input.savedLabelVersion !== undefined && b.savedLabelVersion !== input.savedLabelVersion)
      || (input.bindings !== undefined && b.savedLabelVersion !== null)) {
    throw new Error('Editorial plan does not match the saved revision, template and binding source.')
  }
  return result
}
