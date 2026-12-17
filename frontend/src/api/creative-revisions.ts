import { z } from 'zod'
import { image, pin } from './articles'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'

const uuid = z.string().uuid()
const domain = z.enum(['ARTICLE', 'BOARD'])
const index = z.number().int().nonnegative()
const point = z.object({
  pin,
  title: z.string(),
  paragraphs: z.array(z.string()),
  image: image.nullish(),
  labels: z.array(z.string()),
  shots: z.array(
    z.object({
      card: uuid,
      shot: z.string(),
      action: z.string(),
      notes: z.string(),
      takes: z.array(z.string()),
    }),
  ),
})
const edit = z.object({
  name: z.string().trim().min(1).max(80),
  text: z.string().min(1).max(4000),
  paragraph: index.nullish(),
  card: uuid.nullish(),
})
const link = z.object({
  article: pin,
  paragraph: index,
  card: uuid,
  resolution: z.enum(['KEEP_AND_APPEND', 'REPLACE']),
})
const decision = z
  .object({
    domain,
    expected: pin,
    sequence: index,
    action: z.enum([
      'PROPOSE',
      'ADOPT',
      'REJECT',
      'RESTORE',
      'LABELS',
      'CONNECT',
    ]),
    source: pin.nullish(),
    edit: edit.nullish(),
    candidate: uuid.nullish(),
    labels: index.nullish(),
    connection: link.nullish(),
  })
  .strict()
const record = z.object({ decision: uuid, intent: decision, result: pin })
const view = z.object({
  actor: z.string().min(1),
  domain,
  history: z.array(point).min(1),
  decisions: z.array(record),
  latestLabels: index,
  availableLabels: z.array(z.string()),
  commonBase: pin,
})
export type RevisionView = z.infer<typeof view>
export type RevisionPoint = z.infer<typeof point>
export type Decision = z.infer<typeof decision>
export type Target =
  | { domain: 'ARTICLE'; id: string }
  | { domain: 'BOARD'; id: string }
export function creativeRevisions(tenant: string, project: string) {
  const root =
    '/tenants/' +
    encodeURIComponent(tenant) +
    '/projects/' +
    encodeURIComponent(project) +
    '/revisions'
  const path = (key: string) => root + '/decisions/' + uuid.parse(key)
  return {
    async read(target: Target, selected = 1) {
      const url =
        root +
        '/' +
        domain.parse(target.domain) +
        '/' +
        uuid.parse(target.id) +
        '/history?selected=' +
        index.parse(selected)
      const data = view.parse(
        await sessionBoundRequest((c) => versionlessApi.get(url, c)),
      )
      if (
        data.domain !== target.domain ||
        data.commonBase.assetId !== target.id ||
        data.history.some(
          (r, i) =>
            r.pin.assetId !== target.id ||
            r.pin.version !== i + 1 ||
            Boolean(r.image) !== (target.domain === 'ARTICLE'),
        )
      )
        throw Error()
      return data
    },
    async send(key: string, body: Decision) {
      return record.parse(
        await sessionBoundRequest((c) =>
          versionlessApi.post(path(key), decision.parse(body), c),
        ),
      )
    },
    async lookup(key: string) {
      return record.parse(
        await sessionBoundRequest((c) => versionlessApi.get(path(key), c)),
      )
    },
  }
}

export async function timelineRejection(tenant:string,project:string,revision:string,digest:string,reject=false){
 const url='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)+'/revisions/timeline/rejection'
 const pin={revision,digest}
 return z.boolean().parse(await sessionBoundRequest(c=>reject?versionlessApi.post(url,pin,c):versionlessApi.get(url,{...c,params:pin})))
}
