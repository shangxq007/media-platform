import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import type { ShotLabelsPin } from '../product/timeline/shot-labels'

const id = z.string().min(1)
const time = z.string().regex(/^(?:0|\d+\/[1-9]\d*)$/)
const role = z.enum(['CHAPTER_OPENING', 'INTERVIEW', 'GARDEN_WIDE'])
const candidate = z.object({ clipId: id, trackId: id, mediaAssetId: id, artifactId: id, contentDigest: id,
  mediaStreamId: id, usableIn: time, usableOut: time, usableDuration: time })
const roughCut = z.object({
  planner: z.literal('garden-expo-rough-cut/rules-v1'),
  basis: z.object({ projectId: id, baseRevisionId: id, baseContentHash: id, savedLabelVersion: z.number().int().nonnegative() }),
  constraints: z.object({ title: id, targetDuration: time, timelineFps: z.literal(24),
    interviewAudioPolicy: z.literal('PRESERVE_CONTIGUOUS_SOURCE_AUDIO') }).nullable(),
  roles: z.array(z.object({ label: role, candidates: z.array(candidate), selectedClipId: id.nullable() })),
  shots: z.array(z.object({ label: role, source: candidate, sourceIn: time, sourceOut: time, timelineIn: time,
    timelineOut: time, duration: time, entry: z.enum(['START', 'HARD_CUT']),
    audio: z.enum(['SOURCE_AUDIO_AT_UNITY', 'NO_SOURCE_AUDIO_ROUTE']), reason: id })),
  duration: time, shortfall: time, unresolved: z.array(id), stageable: z.boolean(), replaceClipIds: z.array(id), exclusions: z.array(id),
})

const range = z.object({ sourceIn: time, sourceOut: time })
const preflight = z.object({
  projectId: id, baseRevisionId: id, baseContentHash: id, trackId: id, clipId: id, role,
  savedRange: range.nullable(), requestedRange: range, videoStreamId: id.nullable(), audioStreamId: id.nullable(),
  eligible: z.boolean(), issue: z.object({ streamKind: z.enum(['VIDEO', 'AUDIO', 'SOURCE']), reason: id,
    missing: range.nullable() }).nullable(), usableIntervals: z.array(range),
}).refine(result => result.eligible === (result.issue === null), 'Preflight eligibility does not match the returned issue')

export type RoughCutRole = z.infer<typeof role>
export type SourcePreflight = z.infer<typeof preflight>
export interface SourcePreflightSelection {
  trackId: string
  clipId: string
  role: RoughCutRole
  sourceIn: string
  sourceOut: string
}

const roughCutPath = (pin: ShotLabelsPin) => '/render/projects/' + encodeURIComponent(pin.projectId)
  + '/timeline/revisions/' + encodeURIComponent(pin.baseRevisionId) + '/garden-expo-rough-cut'

export type RoughCutPlan = z.infer<typeof roughCut>
export type RoughCutChoices = Partial<Record<z.infer<typeof role>, string>>

export const gardenExpoRoughCut = {
  async preflight(pin: ShotLabelsPin, selection: SourcePreflightSelection, signal: AbortSignal): Promise<SourcePreflight> {
    const result = preflight.parse(await sessionBoundRequest(c => versionlessApi.post(roughCutPath(pin) + '/preflight',
      { baseContentHash: pin.baseContentHash, ...selection }, c), signal))
    if (result.projectId !== pin.projectId || result.baseRevisionId !== pin.baseRevisionId
        || result.baseContentHash !== pin.baseContentHash || result.trackId !== selection.trackId
        || result.clipId !== selection.clipId || result.role !== selection.role
        || result.requestedRange.sourceIn !== selection.sourceIn || result.requestedRange.sourceOut !== selection.sourceOut) {
      throw new Error('Preflight does not match the current clip, revision, role and source range.')
    }
    return result
  },
  async plan(pin: ShotLabelsPin, brief: string, choices: RoughCutChoices, signal: AbortSignal): Promise<RoughCutPlan> {
    const path = roughCutPath(pin)
    const result = roughCut.parse(await sessionBoundRequest(c => versionlessApi.post(path,
      { baseContentHash: pin.baseContentHash, brief, choices }, c), signal))
    if (result.basis.projectId !== pin.projectId || result.basis.baseRevisionId !== pin.baseRevisionId
        || result.basis.baseContentHash !== pin.baseContentHash) throw new Error('Rough cut does not match the current saved revision.')
    return result
  },
}
