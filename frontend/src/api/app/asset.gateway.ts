import { SourcePredecessor } from '../../contracts/source-media.generated'
import type { AssetGateway, AssetSourcePin } from '../../product/timeline/gateways'
import { artifactId, exactMediaTime, mediaAssetId, mediaStreamId, sourceContentDigest } from '../../product/timeline/types'
import { gatewayFailure, responseValidationFailure } from './gateway-error'
import { versionlessApi } from './versionless-api'
import { sessionBoundRequest } from '../oidc-transport'
import { z } from 'zod'

export const shotRenditionPass = z.enum(['PREVIS', 'FINAL'])
const CameraPosition = z.object({ x: z.number().int(), y: z.number().int(), z: z.number().int() })
const Source = z.object({
  previous: SourcePredecessor.optional(),
  shotRendition: z.object({ shotVersion: z.string().regex(/^[0-9a-f]{64}$/), pass: shotRenditionPass,
    intent: z.object({ format: z.literal('camera-shot.v1'), shotId: z.string().min(1), duration: z.string().min(1),
      startMm: CameraPosition, endMm: CameraPosition, horizontalFovMillidegrees: z.number().int().positive() }).optional(),
    cameraSource:z.object({shotId:z.string(),duration:z.string(),manifestDigest:z.string().regex(/^[0-9a-f]{64}$/),
      motionVersion:z.object({assetId:z.string().uuid(),version:z.number().int().positive(),contentDigest:z.string().regex(/^[0-9a-f]{64}$/)})}).optional(),
  }).refine(r=>!!r.intent!==!!r.cameraSource).optional(),
  artifactId: z.string().min(1).max(64),
  mediaAssetId: z.string().min(1).max(64),
  name: z.string().min(1).max(256),
  contentDigest: z.string().regex(/^[0-9a-fA-F]{64}$/),
  byteLength: z.number().int().positive(),
  duration: z.string().regex(/^[0-9]+(?:\/[1-9][0-9]*)?$/),
  streams: z.array(z.object({ streamId: z.string().min(1).max(64), kind: z.enum(['VIDEO', 'AUDIO']),
    duration: z.string().regex(/^[0-9]+(?:\/[1-9][0-9]*)?$/), stillImage: z.boolean().optional(), nativeSampleRate: z.number().int().positive().optional(),
    displayGrid: z.object({ width: z.number().int().positive(), height: z.number().int().positive() }).optional(),
    playbackStart: z.string().regex(/^\d+(?:\/[1-9]\d*)?$/).optional(), stillImageAspect: z.string().regex(/^[1-9][0-9]{0,3}:[1-9][0-9]{0,3}$/).optional() })).min(1),
})

function pin(value: z.infer<typeof Source>): AssetSourcePin {
  if (value.mediaAssetId !== value.artifactId) throw new Error('Artifact-native source identity mismatch')
  return {
    artifactId: artifactId(value.artifactId), mediaAssetId: mediaAssetId(value.mediaAssetId),
    ...(value.previous ? { previous: value.previous } : {}),
    name: value.name, contentDigest: sourceContentDigest(value.contentDigest),
    ...(value.shotRendition ? { shotRendition: value.shotRendition } : {}),
    byteLength: value.byteLength, duration: exactMediaTime(value.duration),
    streams: value.streams.map(stream => ({ streamId: mediaStreamId(stream.streamId), kind: stream.kind,
      duration: exactMediaTime(stream.duration),
      ...(stream.displayGrid ? { displayGrid: stream.displayGrid } : {}),
      ...(stream.nativeSampleRate !== undefined ? { nativeSampleRate: stream.nativeSampleRate } : {}),
      ...(stream.playbackStart !== undefined ? { playbackStart: stream.playbackStart } : {}),
      ...(stream.stillImage && stream.stillImageAspect ? { stillImageAspect: stream.stillImageAspect } : {}) })),
    mediaStreamId: mediaStreamId(value.streams.find(stream => stream.kind === 'VIDEO')?.streamId ?? value.streams[0].streamId),
  }
}

function path(tenantId: string, projectId: string) {
  return `/tenants/${encodeURIComponent(tenantId)}/projects/${encodeURIComponent(projectId)}/source-media`
}

function contentPath(tenantId: string, projectId: string, artifactId: string) {
  return `/tenants/${encodeURIComponent(tenantId)}/projects/${encodeURIComponent(projectId)}/source-artifacts/${encodeURIComponent(artifactId)}/content`
}

export async function listShotRenditions(tenant: string, project: string, artifact: string, digest: string, signal: AbortSignal) {
  try {
    const data = await sessionBoundRequest(c => versionlessApi.get(path(tenant, project) + '/' + encodeURIComponent(artifact) + '/shot-renditions',
      { ...c, params: { contentDigest: digest } }), signal)
    const parsed = Source.array().safeParse(data)
    if (!parsed.success) return responseValidationFailure('Shot rendition response did not contain valid source pins.')
    return { ok: true as const, value: parsed.data.map(pin) }
  } catch (error) { return gatewayFailure(error) }
}

export const assetGateway: AssetGateway = {
  async listSourcePins(tenantId, projectId, signal) {
    try {
      const response = await versionlessApi.get(path(tenantId, projectId), { signal })
      const parsed = Source.array().safeParse(response.data)
      if (!parsed.success) return responseValidationFailure('Source browser response did not contain accepted Artifact pins.')
      return { ok: true, value: parsed.data.map(pin) }
    } catch (error) { return gatewayFailure(error) }
  },
  async uploadSource(tenantId, projectId, file, idempotencyKey, onProgress, previous, signal) {
    if (!tenantId || !projectId || !file || !/^[A-Za-z0-9._:-]{1,128}$/.test(idempotencyKey)) {
      return responseValidationFailure('Project, file and bounded upload command ID are required.')
    }
    try {
      const body = new FormData()
      body.append('file', file)
      if (previous) body.append('previous', new Blob([JSON.stringify(SourcePredecessor.parse(previous))], { type: 'application/json' }))
      const data = await sessionBoundRequest(config => versionlessApi.post(path(tenantId, projectId), body, {
        ...config,
        headers: { 'Content-Type': undefined, 'Idempotency-Key': idempotencyKey },
        onUploadProgress: event => { if (event.total) onProgress?.(Math.round(100 * event.loaded / event.total)) },
      }), signal)
      const parsed = Source.safeParse(data)
      if (!parsed.success) return responseValidationFailure('Source upload response did not contain a valid logical Artifact pin.')
      return { ok: true, value: pin(parsed.data) }
    } catch (error) { return gatewayFailure(error) }
  },
  async readSourceContent(tenantId, projectId, artifactId, signal) {
    if (!tenantId || !projectId || !artifactId) {
      return responseValidationFailure('Project and source Artifact identity are required.')
    }
    try {
      const response = await versionlessApi.get(contentPath(tenantId, projectId, artifactId), { responseType: 'blob', signal })
      const data = response.data
      if (!(data instanceof Blob) || data.size === 0) {
        return responseValidationFailure('Source media response did not contain bytes.')
      }
      if (!/^(video|audio)\//.test(data.type) && data.type !== 'image/jpeg') {
        return responseValidationFailure('Source media response was not an audio, video or supported JPEG representation.')
      }
      return { ok: true, value: data }
    } catch (error) { return gatewayFailure(error) }
  },
}

const digest = z.string().regex(/^[a-f0-9]{64}$/)
const shotPin = z.object({ artifactId: z.string().min(1), contentDigest: digest, mediaStreamId: z.string().min(1) })
const sourceInterval = z.object({ start: z.string().regex(/^(?:0|\d+\/[1-9]\d*)$/), end: z.string().regex(/^\d+\/[1-9]\d*$/) })
export type EnhancementInterval = z.infer<typeof sourceInterval>
const delivery = z.object({
  runId: z.string().uuid(), deliveryId: z.string().min(1), status: z.string().min(1),
  request: z.object({ placementId: z.string().min(1), baseRevisionId: z.string().min(1), baseContentHash: z.string().min(1),
    shotVersion: digest, previous: shotPin, pass: z.string().min(1), enhancement: sourceInterval.optional() }), proposed: shotPin.nullable(),
})
const admission = z.object({ runId: z.string().uuid(), admission: z.literal('ACCEPTED') })
export type ShotProductionReceipt = z.infer<typeof admission>
export type ShotDelivery = z.infer<typeof delivery>
function shotDeliveryPath(tenant: string, project: string) {
  return `/tenants/${encodeURIComponent(tenant)}/projects/${encodeURIComponent(project)}/shot-deliveries`
}
export async function listDeliveries(tenant: string, project: string, signal: AbortSignal) {
  return z.object({ passes: z.string().min(1).array(), deliveries: z.union([delivery,z.object({runId:z.string().uuid(),request:z.object({placementId:z.null(),cameraPreview:z.object({})})})]).array()
    .transform(items=>items.filter((item):item is ShotDelivery=>'deliveryId' in item)) }).parse(await sessionBoundRequest(c => versionlessApi.get(shotDeliveryPath(tenant, project), c), signal))
}
const pictureRequirement = z.object({
  placement: sourceInterval,
  outgoingExtra: sourceInterval.nullable(),
  required: sourceInterval,
})
export type PictureRequirement = z.infer<typeof pictureRequirement>
export async function readPictureRequirement(tenant: string, project: string,
    params: { baseRevisionId: string; baseContentHash: string; placementId: string }, signal: AbortSignal) {
  return pictureRequirement.parse(await sessionBoundRequest(c => versionlessApi.get(shotDeliveryPath(tenant, project) + '/picture-requirement', { ...c, params }), signal))
}
export async function startProduction(tenant: string, project: string, key: string,
    body: { baseRevisionId: string; baseContentHash: string; placementId: string; pass: string; enhancement?: EnhancementInterval }) {
  return admission.parse(await sessionBoundRequest(c => versionlessApi.post(shotDeliveryPath(tenant, project), body, { ...c, headers: { 'Idempotency-Key': key } })))
}
