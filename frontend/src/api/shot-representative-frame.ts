import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import type { ShotLabelsPin } from '../product/timeline/shot-labels'

const frame = z.object({
  requestedSampleTime: z.string().regex(/^\d+\/[1-9]\d*$/),
  presentationTimestamp: z.string().regex(/^-?\d+\/[1-9]\d*$/),
  png: z.string().min(12).max(5_600_000).pipe(z.base64()),
})

export type ShotRepresentativeFrame = z.infer<typeof frame>

export async function readShotRepresentativeFrame(pin: ShotLabelsPin, trackId: string, clipId: string, signal: AbortSignal) {
  const path = '/render/projects/' + encodeURIComponent(pin.projectId)
    + '/timeline/revisions/' + encodeURIComponent(pin.baseRevisionId) + '/shot-frame'
  return frame.parse(await sessionBoundRequest(config => versionlessApi.get(path, {
    ...config, params: { contentHash: pin.baseContentHash, trackId, clipId },
  }), signal))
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
