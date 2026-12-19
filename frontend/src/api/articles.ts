import { z } from 'zod'
import { versionlessApi as http } from './app/versionless-api'
import { sessionBoundRequest as request } from './oidc-transport'

const digest = z.string().regex(/^[a-f0-9]{64}$/)
export const pin = z.object({ assetId: z.string().uuid(), version: z.number().int().positive(), contentDigest: digest })
export const image = z.object({ artifactId: z.string(), digest, labelVersion: z.number().int() })
const document = z.object({ title: z.string(), paragraphs: z.array(z.string()), image })
const source = z.object({ id: z.string(), digest, name: z.string(), type: z.string(), version: z.number(), labels: z.array(z.string()) })
const entry = z.object({ pin, title: z.string() })
const edition = z.object({ revision: pin, document, labels: z.array(z.string()), currentLabelVersion: z.number() })
const receipt = z.object({ revision: pin, delivery: z.object({ artifactId: z.string(), digest, byteLength: z.number() }).nullish() })
const results = z.object({ coverage: z.enum(['INDEXED', 'MISSING_PROJECTION']), matches: z.array(z.object({ source, rank: z.number() })) })
const use = z.object({ article: pin, title: z.string(), labelVersion: z.number(), latest: z.number(), reason: z.string() })
export type Source = z.infer<typeof source>
export type Pin = z.infer<typeof pin>
export type ImagePin = z.infer<typeof image>
export type Entry = z.infer<typeof entry>
export type Results = z.infer<typeof results>
export type Use = z.infer<typeof use>

export function articleApi(tenant: string, project: string) {
  const base = '/tenants/' + encodeURIComponent(tenant) + '/projects/' + encodeURIComponent(project) + '/articles'
  const command = (path: string, key: string, body: unknown) =>
    request(c => http.post(base + path, body, { ...c, headers: { 'Idempotency-Key': key } })).then(data => receipt.parse(data))
  return {
    history: () => request(c => http.get(base, c)).then(data => entry.array().parse(data)),
    open: (revision: Pin) => request(c => http.post(base + '/open', revision, c)).then(data => edition.parse(data)),
    save: (key: string, articleId: string, prior: number, draft: z.infer<typeof document>) =>
      command('', key, { articleId, prior, document: draft }),
    export: (key: string, revision: Pin) => command('/exports', key, revision),
    download: (key: string) => request(c => http.get<Blob>(base + '/exports/' + key, { ...c, responseType: 'blob', validateStatus: status => status === 200 })),
    search: (q: string, type: string) => request(c => http.get(base + '/sources', { ...c, params: { q, type } })).then(data => results.parse(data)),
    rebuild: () => request(c => http.post(base + '/sources/index', null, c)),
    uses: (s: Source) => request(c => http.get(base + '/uses', { ...c, params: { artifactId: s.id, digest: s.digest } })).then(data => use.array().parse(data)),
    label: (s: Source, labels: string[]) => request(c => http.post(base + '/sources/labels',
      { id: s.id, digest: s.digest, prior: s.version, labels }, c)).then(data => source.parse(data)),
  }
}
