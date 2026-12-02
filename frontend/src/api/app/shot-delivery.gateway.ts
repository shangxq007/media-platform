import { z } from 'zod'
import { versionlessApi } from './versionless-api'

const digest = z.string().regex(/^[a-f0-9]{64}$/)
const pin = z.object({ artifactId: z.string().min(1), contentDigest: digest, mediaStreamId: z.string().min(1) })
const delivery = z.object({
  runId: z.string().uuid(), deliveryId: z.string().min(1), status: z.string().min(1),
  request: z.object({ placementId: z.string().min(1), baseRevisionId: z.string().min(1), baseContentHash: z.string().min(1),
    shotVersion: digest, previous: pin, pass: z.string().min(1) }), proposed: pin.nullable(),
})
const admission = z.object({ runId: z.string().uuid(), admission: z.literal('ACCEPTED') })
export type ShotProductionReceipt = z.infer<typeof admission>
export type ShotDelivery = z.infer<typeof delivery>
function path(tenant: string, project: string) {
  return `/tenants/${encodeURIComponent(tenant)}/projects/${encodeURIComponent(project)}/shot-deliveries`
}
export async function listDeliveries(tenant: string, project: string, signal: AbortSignal) {
  return z.object({ passes: z.string().min(1).array(), deliveries: delivery.array() }).parse((await versionlessApi.get(path(tenant, project), { signal })).data)
}
export async function startProduction(tenant: string, project: string, key: string,
    body: { baseRevisionId: string; baseContentHash: string; placementId: string; pass: string }) {
  return admission.parse((await versionlessApi.post(path(tenant, project), body, { headers: { 'Idempotency-Key': key } })).data)
}
