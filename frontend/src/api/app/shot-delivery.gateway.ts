import { sessionBoundRequest } from '../oidc-transport'
import { z } from 'zod'
import { versionlessApi } from './versionless-api'

const digest = z.string().regex(/^[a-f0-9]{64}$/)
const pin = z.object({ artifactId: z.string().min(1), contentDigest: digest, mediaStreamId: z.string().min(1) })
const sourceInterval = z.object({ start: z.string().regex(/^(?:0|\d+\/[1-9]\d*)$/), end: z.string().regex(/^\d+\/[1-9]\d*$/) })
export type EnhancementInterval = z.infer<typeof sourceInterval>
const delivery = z.object({
  runId: z.string().uuid(), deliveryId: z.string().min(1), status: z.string().min(1),
  request: z.object({ placementId: z.string().min(1), baseRevisionId: z.string().min(1), baseContentHash: z.string().min(1),
    shotVersion: digest, previous: pin, pass: z.string().min(1), enhancement: sourceInterval.optional() }), proposed: pin.nullable(),
})
const admission = z.object({ runId: z.string().uuid(), admission: z.literal('ACCEPTED') })
export type ShotProductionReceipt = z.infer<typeof admission>
export type ShotDelivery = z.infer<typeof delivery>
function path(tenant: string, project: string) {
  return `/tenants/${encodeURIComponent(tenant)}/projects/${encodeURIComponent(project)}/shot-deliveries`
}
export async function listDeliveries(tenant: string, project: string, signal: AbortSignal) {
  return z.object({ passes: z.string().min(1).array(), deliveries: z.union([delivery,z.object({runId:z.string().uuid(),request:z.object({placementId:z.null(),cameraPreview:z.object({})})})]).array()
    .transform(items=>items.filter((item):item is ShotDelivery=>'deliveryId' in item)) }).parse(await sessionBoundRequest(c => versionlessApi.get(path(tenant, project), c), signal))
}
const pictureRequirement = z.object({
  placement: sourceInterval,
  outgoingExtra: sourceInterval.nullable(),
  required: sourceInterval,
})
export type PictureRequirement = z.infer<typeof pictureRequirement>
export async function readPictureRequirement(tenant: string, project: string,
    params: { baseRevisionId: string; baseContentHash: string; placementId: string }, signal: AbortSignal) {
  return pictureRequirement.parse(await sessionBoundRequest(c => versionlessApi.get(path(tenant, project) + '/picture-requirement', { ...c, params }), signal))
}
export async function startProduction(tenant: string, project: string, key: string,
    body: { baseRevisionId: string; baseContentHash: string; placementId: string; pass: string; enhancement?: EnhancementInterval }) {
  return admission.parse(await sessionBoundRequest(c => versionlessApi.post(path(tenant, project), body, { ...c, headers: { 'Idempotency-Key': key } })))
}
