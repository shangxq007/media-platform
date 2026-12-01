import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'

const id = z.string().min(1)
const time = z.string().regex(/^-?\d+\/[1-9]\d*$/)
const pts = z.string().regex(/^-?\d{1,19}$/)
const pin = z.object({ projectId: id, revisionId: id, contentHash: id, trackId: id, clipId: id })
const evidence = z.object({
  pin, mediaAssetId: id, artifactId: id, sourceDigest: z.string().regex(/^[0-9a-f]{64}$/), streamId: id,
  sourceStart: time, sourceEnd: time, playbackOrigin: time, timeBase: time,
})
const candidate = z.object({ boundaryPts: pts, splitTimelineTime: time, differenceSum: z.number().int().min(0).max(146880) })
const scan = z.object({ evidence, candidates: z.array(candidate).max(8) })
const image = z.object({
  nativePts: pts, presentationTimestamp: time, png: z.string().min(12).max(5_600_000).pipe(z.base64()),
})
const pair = z.object({ evidence, boundaryPts: pts, splitTimelineTime: time, before: image, after: image,
  earlierBoundaryPts: pts.nullable(), laterBoundaryPts: pts.nullable() })

export type CutPin = z.infer<typeof pin>
export type CutEvidence = z.infer<typeof evidence>
export type DetectedCut = z.infer<typeof candidate>
export type CutFramePair = z.infer<typeof pair>

function read({ projectId, revisionId, contentHash, trackId, clipId }: CutPin, signal: AbortSignal, boundaryPts?: string) {
  const path = '/render/projects/' + encodeURIComponent(projectId) + '/timeline/revisions/'
    + encodeURIComponent(revisionId) + '/clip-cut-candidates'
  return sessionBoundRequest(c => versionlessApi.get(path, { ...c, params: { contentHash, trackId, clipId, boundaryPts } }), signal)
}

export async function scanSourceCuts(pin: CutPin, signal: AbortSignal) {
  return scan.parse(await read(pin, signal))
}

export async function readCutFramePair(pin: CutPin, boundaryPts: string, signal: AbortSignal) {
  const result = pair.parse(await read(pin, signal, boundaryPts))
  if (result.boundaryPts !== boundaryPts) throw new Error('The frame pair does not match the requested boundary.')
  return result
}

export function sourceCutFailure(error: unknown) {
  const detail = (error as { response?: { data?: { detail?: string } } } | null)?.response?.data?.detail
  return typeof detail === 'string' ? detail : error instanceof Error && !('response' in error) && !(error instanceof z.ZodError)
    ? error.message : 'Could not inspect cuts in the saved source interval.'
}
