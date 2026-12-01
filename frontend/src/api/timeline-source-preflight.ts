import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import type { TimelineRevisionPin } from '../product/timeline/timeline-video-clips'

const id = z.string().min(1)
const time = z.string().regex(/^(?:0|\d+\/[1-9]\d*)$/)
const requirement = z.enum(['PICTURE_ONLY', 'PICTURE_AND_EMBEDDED_AUDIO'])
const range = z.object({ sourceIn: time, sourceOut: time })
const preflight = z.object({
  projectId: id, baseRevisionId: id, baseContentHash: id, trackId: id, clipId: id, requirement,
  savedRange: range.nullable(), requestedRange: range, videoStreamId: id.nullable(), audioStreamId: id.nullable(),
  eligible: z.boolean(), issue: z.object({ streamKind: z.enum(['VIDEO', 'AUDIO', 'SOURCE']), reason: id,
    missing: range.nullable() }).nullable(), usableIntervals: z.array(range),
}).refine(result => result.eligible === (result.issue === null), 'Preflight eligibility does not match the returned issue')

export type MediaRequirement = z.infer<typeof requirement>
export type SourcePreflight = z.infer<typeof preflight>
export interface SourcePreflightSelection {
  trackId: string
  clipId: string
  requirement: MediaRequirement
  sourceIn: string
  sourceOut: string
}

const path = (pin: TimelineRevisionPin) => '/render/projects/' + encodeURIComponent(pin.projectId)
  + '/timeline/revisions/' + encodeURIComponent(pin.baseRevisionId) + '/source-preflight'

export async function inspectTimelineSource(pin: TimelineRevisionPin, selection: SourcePreflightSelection, signal: AbortSignal): Promise<SourcePreflight> {
  const result = preflight.parse(await sessionBoundRequest(c => versionlessApi.post(path(pin),
    { baseContentHash: pin.baseContentHash, ...selection }, c), signal))
  if (result.projectId !== pin.projectId || result.baseRevisionId !== pin.baseRevisionId
      || result.baseContentHash !== pin.baseContentHash || result.trackId !== selection.trackId
      || result.clipId !== selection.clipId || result.requirement !== selection.requirement
      || result.requestedRange.sourceIn !== selection.sourceIn || result.requestedRange.sourceOut !== selection.sourceOut) {
    throw new Error('Preflight does not match the current clip, revision, media requirement and source range.')
  }
  return result
}
