import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import { defaultVocabulary, editorialSymbol, type EditorialVocabulary } from '../product/timeline/editorial-vocabulary'
import { isShotLabel, type ShotLabelsPin } from '../product/timeline/shot-labels'

const rational = z.string().regex(/^-?\d+\/[1-9]\d*$/)
const sha = z.string().regex(/^[0-9a-f]{64}$/)
const id = z.string().min(1)
const evidence = z.object({
  projectId: id, revisionId: id, contentHash: id, trackId: id, clipId: id,
  mediaAssetId: id, artifactId: id, sourceDigest: sha, streamId: id,
  sourceStart: rational, sourceEnd: rational, requestedSampleTime: rational,
  presentationTimestamp: rational, nativePts: z.string().regex(/^-?\d+$/),
  timeBase: rational, pngSha256: sha,
})
const frame = z.object({
  requestedSampleTime: z.string().regex(/^\d+\/[1-9]\d*$/),
  presentationTimestamp: z.string().regex(/^-?\d+\/[1-9]\d*$/),
  png: z.string().min(12).max(5_600_000).pipe(z.base64()),
  evidence: evidence.optional(),
})

export type ShotRepresentativeFrame = z.infer<typeof frame>

export type FrameEvidence = z.infer<typeof evidence>

const observation = z.object({
  requestId: z.uuid(), evidence, model: id, modelDigest: z.string().regex(/^sha256:[0-9a-f]{64}$/),
  outcome: z.enum(['SUGGESTED', 'INSUFFICIENT_EVIDENCE']),
  label: editorialSymbol.nullable(), reason: z.string().min(1).max(240),
}).refine(r => (r.outcome === 'SUGGESTED') === (r.label !== null))

export type ShotModelObservation = z.infer<typeof observation>

const shotPath = (pin: ShotLabelsPin) => '/render/projects/' + encodeURIComponent(pin.projectId)
  + '/timeline/revisions/' + encodeURIComponent(pin.baseRevisionId) + '/shot-frame'

export async function suggestForFrame(pin: ShotLabelsPin, shown: FrameEvidence, verifiedPngSha256: string,
  requestId: string, signal: AbortSignal, vocabulary: EditorialVocabulary = defaultVocabulary) {
  if (verifiedPngSha256 !== shown.pngSha256) throw new Error('Displayed PNG does not match frame evidence')
  const result = observation.parse(await sessionBoundRequest(config => versionlessApi.post(shotPath(pin) + '/suggestion',
    { requestId, pngSha256: verifiedPngSha256, vocabularyId: vocabulary.id, vocabularyVersion: vocabulary.version }, { ...config,
      params: { contentHash: pin.baseContentHash, trackId: shown.trackId, clipId: shown.clipId },
    }), signal))
  if ((result.label !== null && !isShotLabel(result.label, vocabulary)) || result.requestId !== requestId || JSON.stringify(result.evidence) !== JSON.stringify(shown)) {
    throw new Error('Model observation does not match the active request and frame')
  }
  return result
}

export async function readShotRepresentativeFrame(pin: ShotLabelsPin, trackId: string, clipId: string, signal: AbortSignal, sourceTime?: string) {
  const path = shotPath(pin)
  return frame.parse(await sessionBoundRequest(config => versionlessApi.get(path, {
    ...config, params: { contentHash: pin.baseContentHash, trackId, clipId, ...(sourceTime ? { sourceTime } : {}) },
  }), signal))
}

export async function hashPng(base64: string): Promise<string> {
  const bytes = Uint8Array.from(atob(base64), character => character.charCodeAt(0))
  const hash = await crypto.subtle.digest('SHA-256', bytes)
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('')
}

const failures = new Map([
  ['SHOT_NOT_FOUND', 'This video clip was not found on the saved revision.'],
  ['REVISION_MISMATCH', 'The saved revision did not match. Reload it to inspect the frame.'],
  ['SOURCE_UNAVAILABLE', 'The selected source version or video stream is unavailable.'],
  ['NOT_TIMED_VIDEO', 'This clip is a still image, not timed video.'],
  ['DECODE_UNAVAILABLE', 'The selected source could not be decoded at the sample time.'],
  ['BUSY', 'Frame inspection is busy. Try again.'],
])

export function shotFrameFailure(error: unknown): string {
  const response = (error as { response?: { status: number; data?: { code?: string } } } | null)?.response
  if (response?.status === 401 || response?.status === 403) return 'You do not have access to inspect this frame.'
  return failures.get(response?.data?.code ?? '') ?? 'Could not read the representative frame.'
}

const modelFailures = new Map([
  ['TRIAL_NOT_PERMITTED', 'This frame is outside the approved local trial.'],
  ['FRAME_MISMATCH', 'The visible frame no longer matches the saved source.'],
  ['MODEL_UNAVAILABLE', 'The approved local model is unavailable.'],
  ['MODEL_BUSY', 'The local model is busy. Try again.'],
  ['INVALID_MODEL_OUTPUT', 'The model returned an invalid observation.'],
])

export function shotModelFailure(error: unknown): string {
  const response = (error as { response?: { data?: { code?: string } } } | null)?.response
  const code = response?.data?.code ?? ''
  return modelFailures.get(code) ?? failures.get(code) ?? 'Could not read a valid suggestion for this frame.'
}
