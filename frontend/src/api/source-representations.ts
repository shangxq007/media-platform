import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'

export interface SourcePin { tenant: string; project: string; artifactId: string; contentDigest: string; streamId: string }
const endpoint = (pin: SourcePin) => ['/tenants', encodeURIComponent(pin.tenant), 'projects', encodeURIComponent(pin.project),
  'source-media', encodeURIComponent(pin.artifactId)].join('/')
const params = ({ contentDigest, streamId }: SourcePin) => ({ contentDigest, streamId })
const number = z.number().int().positive()
const view = z.object({
  sourceArtifactId: z.string(), sourceDigest: z.string(), streamId: z.string(), generation: z.number().int().nonnegative(),
  purpose: z.literal('EDIT_PROXY_V1'), state: z.string(), reason: z.string().nullable(),
  executionId: z.string().nullable(), artifactId: z.string().nullable(), outputDigest: z.string().nullable(),
  byteLength: number.nullable(), width: number.nullable(), height: number.nullable(), displayWidth: number.nullable(),
  displayHeight: number.nullable(), sourcePlaybackStart: z.string().nullable(),
})
export type Representation = z.infer<typeof view>
function validate(pin: SourcePin, data: unknown) {
  const v = view.parse(data)
  if (v.sourceArtifactId !== pin.artifactId || v.sourceDigest !== pin.contentDigest || v.streamId !== pin.streamId)
    throw new Error('Representation belongs to a different source.')
  return v
}
export async function discoverProxy(pin: SourcePin, signal: AbortSignal) {
  const r = await versionlessApi.get(endpoint(pin) + '/representations', { params: params(pin), signal })
  return validate(pin, r.data)
}
export async function createProxy(pin: SourcePin, generation: number, signal: AbortSignal) {
  const r = await versionlessApi.post(endpoint(pin) + '/representations', { ...params(pin), purpose: 'EDIT_PROXY_V1', generation }, { signal })
  return validate(pin, r.data)
}
export async function proxyBytes(pin: SourcePin, v: Representation, signal: AbortSignal) {
  if (v.state !== 'COMPLETED' || !v.executionId || !v.outputDigest || !v.artifactId) throw new Error('Editing proxy is unavailable.')
  const r = await versionlessApi.get(endpoint(pin) + '/representations/' + encodeURIComponent(v.executionId) + '/content',
    { responseType: 'blob', signal })
  const blob: Blob = r.data
  if (blob.type !== 'video/mp4' || blob.size !== v.byteLength || r.headers['x-artifact-id'] !== v.artifactId)
    throw new Error('Editing proxy content did not match the committed artifact.')
  const digest = await crypto.subtle.digest('SHA-256', await blob.arrayBuffer())
  if (Array.from(new Uint8Array(digest), n => n.toString(16).padStart(2, '0')).join('') !== v.outputDigest)
    throw new Error('Editing proxy digest differs from the accepted generation.')
  return blob
}

const inspection = z.object({
  artifactId: z.string(), contentDigest: z.string(), streamId: z.string(), from: z.string(), to: z.string(),
  inspectable: z.boolean(), spatialEditing: z.boolean(), deliverable: z.boolean(), reason: z.string().nullable(),
  codedRaster: z.object({ width: number, height: number }).nullable(), displayAspect: z.string().nullable(),
  observation: z.object({ displayWidth: number.nullable(), displayHeight: number.nullable(),
    displayRotationDegrees: z.number().nullable(), sampleAspectRatio: z.string().nullable(), nativeTimeBase: z.string().nullable(),
    colorRange: z.string().nullable(), matrix: z.string().nullable() }).nullable(),
})
export type Inspection = z.infer<typeof inspection>
export async function inspectSource(pin: SourcePin, signal: AbortSignal) {
  const r = await versionlessApi.get(endpoint(pin) + '/inspection', { params: params(pin), signal })
  const result = inspection.parse(r.data)
  if (result.contentDigest !== pin.contentDigest || result.streamId !== pin.streamId || result.artifactId !== pin.artifactId)
    throw new Error('Source inspection no longer matches the selection.')
  return result
}
