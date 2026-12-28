import { z } from 'zod'
import { versionlessApi as api } from './app/versionless-api'
import { sessionBoundRequest as sessionRequest } from './oidc-transport'

export const Delivery = z.object({
  deliveryId: z.string().min(1),
  projectId: z.string().min(1),
  sourceRenderJobId: z.string().min(1),
  timelineRevisionId: z.string().nullable(),
  artifactId: z.string().min(1),
  status: z.literal('READY'),
  createdAt: z.string(),
  resultPath: z.string().startsWith('/api/projects/'),
})
export type Delivery = z.infer<typeof Delivery>
export interface CreateDelivery { sourceRenderJobId: string; artifactId?: string }
const root = (projectId: string) => `/projects/${encodeURIComponent(projectId)}/deliveries`

function scoped(row: Delivery, projectId: string, deliveryId?: string) {
  if (row.projectId !== projectId || (deliveryId !== undefined && row.deliveryId !== deliveryId)) {
    throw new Error('Delivery does not match the requested project or record.')
  }
  return row
}

/** Formal authorized delivery records; no outbound transfer or storage locator. */
export const DeliveryAPI = {
  async create(projectId: string, request: CreateDelivery, idempotencyKey: string, signal?: AbortSignal): Promise<Delivery> {
    const data = await sessionRequest(c => api.post(root(projectId), request, { ...c, headers: { 'Idempotency-Key': idempotencyKey } }), signal)
    const row = scoped(Delivery.parse(data), projectId)
    if (row.sourceRenderJobId !== request.sourceRenderJobId ||
        (request.artifactId !== undefined && row.artifactId !== request.artifactId)) {
      throw new Error('Delivery does not match the selected render output.')
    }
    return row
  },
  async get(projectId: string, deliveryId: string, signal?: AbortSignal): Promise<Delivery> {
    const data = await sessionRequest(c => api.get(`${root(projectId)}/${encodeURIComponent(deliveryId)}`, c), signal)
    return scoped(Delivery.parse(data), projectId, deliveryId)
  },
  async list(projectId: string, limit = 50, signal?: AbortSignal): Promise<Delivery[]> {
    const data = await sessionRequest(c => api.get(root(projectId), { ...c, params: { limit } }), signal)
    return z.array(Delivery).parse(data).map(row => scoped(row, projectId))
  },
  async download(projectId: string, deliveryId: string, signal?: AbortSignal): Promise<Blob> {
    return sessionRequest(async c => {
      const { data, headers } = await api.get<Blob>(`${root(projectId)}/${encodeURIComponent(deliveryId)}/result`, {
        ...c, responseType: 'blob', validateStatus: status => status === 200,
      })
      c.signal.throwIfAborted()
      if (!(data instanceof Blob) || !data.size) throw new Error('Empty delivery.')
      const mime = data.type.split(';')[0]
      if (!['video/mp4', 'video/webm', 'video/quicktime', 'audio/wav', 'audio/mpeg', 'audio/flac', 'image/png', 'image/jpeg'].includes(mime)
          || mime !== String(headers['content-type']).split(';')[0].trim().toLowerCase()
          || String(data.size) !== String(headers['content-length'])) {
        throw new Error('Unexpected delivery representation.')
      }
      const digest = await crypto.subtle.digest('SHA-256', await data.arrayBuffer())
      const encoded = btoa(String.fromCharCode(...new Uint8Array(digest)))
      if (headers['content-digest'] !== `sha-256=:${encoded}:`) throw new Error('Delivery digest mismatch.')
      return { data }
    }, signal)
  },
}
