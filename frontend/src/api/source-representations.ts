import { z } from 'zod'
import { SourceInspection, SourceView, SourceCreate } from '../contracts/source-media.generated'
import { versionlessApi } from './app/versionless-api'

export interface SourcePin { tenant: string; project: string; artifactId: string; contentDigest: string; streamId: string }
const endpoint = (pin: SourcePin) => ['/tenants', encodeURIComponent(pin.tenant), 'projects', encodeURIComponent(pin.project),
  'source-media', encodeURIComponent(pin.artifactId)].join('/')
const params = ({ contentDigest, streamId }: SourcePin) => ({ contentDigest, streamId })
export type Representation = z.infer<typeof SourceView>
export type Purpose = z.infer<typeof SourceCreate>['purpose']
function validate(pin: SourcePin, purpose: Purpose, data: unknown) {
  const v = SourceView.parse(data)
  if (v.sourceArtifactId !== pin.artifactId || v.sourceDigest !== pin.contentDigest || v.streamId !== pin.streamId || v.purpose !== purpose)
    throw new Error('Representation belongs to a different source.')
  return v
}
export async function discoverRepresentation(pin: SourcePin, signal: AbortSignal, purpose: Purpose = 'EDIT_PROXY_V1') {
  const r = await versionlessApi.get(endpoint(pin) + '/representations', { params: { ...params(pin), purpose }, signal })
  return validate(pin, purpose, r.data)
}
export async function createRepresentation(pin: SourcePin, purpose: Purpose, generation: number, signal: AbortSignal) {
  const body = SourceCreate.parse({ ...params(pin), purpose, generation })
  const r = await versionlessApi.post(endpoint(pin) + '/representations', body, { signal })
  const view = validate(pin, purpose, r.data)
  if (view.generation !== generation || !view.executionId) throw new Error('Unconfirmed generation')
  return view
}
export async function representationBytes(pin: SourcePin, v: Pick<Representation, "state" | "executionId" | "outputDigest" | "artifactId" | "byteLength">, signal: AbortSignal) {
  if (v.state !== 'COMPLETED' || !v.executionId || !v.outputDigest || !v.artifactId) throw new Error('Picture version is unavailable.')
  const r = await versionlessApi.get(endpoint(pin) + '/representations/' + encodeURIComponent(v.executionId) + '/content',
    { responseType: 'blob', signal })
  const blob: Blob = r.data
  if (blob.type !== 'video/mp4' || blob.size !== v.byteLength || r.headers['x-artifact-id'] !== v.artifactId)
    throw new Error('Picture version content did not match the committed artifact.')
  const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  if (Array.from(new Uint8Array(digest), n => n.toString(16).padStart(2, '0')).join('') !== v.outputDigest)
    throw new Error('Picture version digest differs from the accepted generation.')
  return blob
}

export type Inspection = z.infer<typeof SourceInspection>
export async function inspectSource(pin: SourcePin, signal: AbortSignal) {
  const r = await versionlessApi.get(endpoint(pin) + '/inspection', { params: params(pin), signal })
  const result = SourceInspection.parse(r.data)
  if (result.contentDigest !== pin.contentDigest || result.streamId !== pin.streamId || result.artifactId !== pin.artifactId)
    throw new Error('Source inspection no longer matches the selection.')
  return result
}

export async function mediaActor(tenant: string, signal: AbortSignal, expectedOidcBinding?: object) {
  const r = await versionlessApi.get('/identity/session', { signal, expectedOidcBinding })
  const actor = z.object({ actorId: z.string().min(1), tenantId: z.literal(tenant) }).parse(r.data)
  return actor.actorId
}

// Only immutable, non-content fields enter the tab-local recovery index.
export const copyPin = SourceView.pick({ state:true, generation:true, executionId:true, artifactId:true,
  byteLength:true, outputDigest:true, observationHash:true }).refine(v =>
  v.state === 'COMPLETED' && v.generation > 0 && !!v.executionId && !!v.artifactId && !!v.outputDigest && !!v.byteLength)
