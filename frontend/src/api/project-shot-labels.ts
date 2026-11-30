import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import type { shotLabelsPacket, ShotLabelsPin } from '../product/timeline/shot-labels'

export type ShotLabelSave = {
  saveId: string
  expectedVersion: number
  document: ReturnType<typeof shotLabelsPacket>
}

const savedLabels = z.object({ version: z.number().int().nonnegative().max(2147483647), document: z.unknown() })
const source = z.object({ revisionId: z.string().min(1), contentHash: z.string().min(1),
  revisionNumber: z.number().int().nonnegative(), version: z.number().int().positive() })
export type ShotLabelSource = z.infer<typeof source>

const route = (p: ShotLabelsPin) =>
  '/render/projects/' + encodeURIComponent(p.projectId) + '/timeline/revisions/' + encodeURIComponent(p.baseRevisionId) + '/shot-labels'

export const projectShotLabels = {
  async load(pin: ShotLabelsPin, signal?: AbortSignal, version?: number) {
    return savedLabels.parse(await sessionBoundRequest(c => versionlessApi.get(route(pin),
      { ...c, params: { contentHash: pin.baseContentHash, version } }), signal))
  },
  async sources(pin: ShotLabelsPin, signal: AbortSignal, before?: ShotLabelSource) {
    return source.array().parse(await sessionBoundRequest(c => versionlessApi.get(route(pin) + '/sources',
      { ...c, params: { contentHash: pin.baseContentHash, beforeRevision: before?.revisionNumber,
        beforeVersion: before?.version } }), signal))
  },
  async save(body: ShotLabelSave, signal?: AbortSignal) {
    return sessionBoundRequest(async c => {
      const res = await versionlessApi.put(route(body.document), body,
        { ...c, validateStatus: status => status === 200 || status === 409 })
      return { data: { saved: savedLabels.parse(res.data), conflict: res.status === 409 } }
    }, signal)
  },
}
