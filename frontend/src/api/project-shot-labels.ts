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
const route = (p: ShotLabelsPin) =>
  '/render/projects/' + encodeURIComponent(p.projectId) + '/timeline/revisions/' + encodeURIComponent(p.baseRevisionId) + '/shot-labels'

export const projectShotLabels = {
  async load(pin: ShotLabelsPin, signal?: AbortSignal) {
    return savedLabels.parse(await sessionBoundRequest(c => versionlessApi.get(route(pin),
      { ...c, params: { contentHash: pin.baseContentHash } }), signal))
  },
  async save(body: ShotLabelSave, signal?: AbortSignal) {
    return sessionBoundRequest(async c => {
      const res = await versionlessApi.put(route(body.document), body,
        { ...c, validateStatus: status => status === 200 || status === 409 })
      return { data: { saved: savedLabels.parse(res.data), conflict: res.status === 409 } }
    }, signal)
  },
}
