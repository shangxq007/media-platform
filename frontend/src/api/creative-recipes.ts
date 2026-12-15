import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'

export const primitives = ['TRANSFORM', 'LAYER', 'CHANNELS'] as const
export type Primitive = typeof primitives[number]
const id = z.string().min(1)
const digest = z.string().regex(/^[a-f0-9]{64}$/)
const hash = z.string().regex(/^[A-Za-z0-9+/]{43}=$/)
const edit = z.object({ primitive: z.enum(primitives), definitionId: id, version: id, parameters: z.record(z.string(), z.unknown()) })
const slot = z.object({ name: id, type: z.literal('picture-placement'), authoredDuration: id, edits: z.array(edit).min(1) })
const version = z.object({ recipeId: id, ownerProjectId: id, version: z.number().int().positive(), name: id,
  contentDigest: digest, archived: z.boolean(), definition: z.object({ slots: z.array(slot).min(1) }) })
export type RecipeVersion = z.infer<typeof version>
export type CaptureSlot = { slot: string; clipId: string; edits: Primitive[] }
const binding = z.object({ slot: id, clipId: id, artifactId: id, contentDigest: digest, streamId: id })
export type Binding = z.infer<typeof binding>
export interface RecipeRequest {
  batchId: string; refId: string; baseRevisionId: string; baseContentHash: string; contentDigest: string; bindings: Binding[]
}
const review = z.object({ recipe: version, expansion: z.object({ bindings: z.array(z.object({ placement: binding, start: id, duration: id })),
  operations: z.array(z.object({ definitionId: id, version: id, target: z.object({ clipId: id }), parameters: z.record(z.string(), z.unknown()) })) }),
  preview: z.object({ batchId: id, baseRevisionId: id, baseContentHash: hash, batchDigest: digest, finalCandidateHash: hash, noOp: z.boolean(), canonicalTimelineJson: id }) })
export type RecipeReview = z.infer<typeof review>
const receipt = z.object({ batchId: id, batchDigest: digest, baseRevisionId: id, newRevisionId: id, newContentHash: hash, replayed: z.boolean() })
const path = (tenant: string, project: string) => '/tenants/' + encodeURIComponent(tenant) + '/projects/' + encodeURIComponent(project) + '/creative-recipes'
const resource = (r: RecipeVersion) => '/' + encodeURIComponent(r.recipeId)
const pin = (r: RecipeVersion) => resource(r) + '/versions/' + r.version

export function recipeLibrary(tenant: string, project: string) {
  const base = path(tenant, project)
  return {
    capabilities: (signal: AbortSignal) => sessionBoundRequest(c => versionlessApi.get(base + '/capabilities', c), signal)
      .then(data => z.object({ slot: id, clock: id, formalOutput: id, definitions: z.array(z.object({ id, version: id, parameters: z.unknown() })) }).parse(data)),
    list: (signal?: AbortSignal) => sessionBoundRequest(c => versionlessApi.get(base, c), signal).then(data => version.array().parse(data)),
    save: (body: { name: string; baseRevisionId: string; baseContentHash: string; expectedVersion: number; slots: CaptureSlot[] }, r?: RecipeVersion) =>
      sessionBoundRequest(c => versionlessApi.post(base + (r ? resource(r) + '/versions' : ''), body, c)).then(data => version.parse(data)),
    archive: (r: RecipeVersion) => sessionBoundRequest(c => versionlessApi.post(base + resource(r) + '/archive', null, { ...c, params: { expectedVersion: r.version } })),
    grant: (r: RecipeVersion, destination: string, allow: boolean) => sessionBoundRequest(c => {
      const url = base + resource(r) + '/grants/' + encodeURIComponent(destination)
      return allow ? versionlessApi.put(url, null, c) : versionlessApi.delete(url, c)
    }),
    preview: (r: RecipeVersion, body: RecipeRequest, signal: AbortSignal) => sessionBoundRequest(c =>
      versionlessApi.post(base + pin(r) + '/preview', body, c), signal).then(data => review.parse(data)),
    apply: (r: RecipeVersion, body: RecipeRequest, expected: string) => sessionBoundRequest(c =>
      versionlessApi.post(base + pin(r) + '/apply', body, { ...c, headers: { 'If-Match': '"' + expected + '"' } })).then(data => receipt.parse(data)),
  }
}

const recipeDetail = z.object({ revision: z.object({ id, parentRevisionId: id, isMerge: z.boolean() }),
  operationProvenance: z.object({ formatVersion: z.literal('operation-batch-provenance-v5'), baseRevisionId: id, finalCandidateHash: hash,
    creativeRecipe: z.object({ recipeId: id, version: z.number().int().positive(), contentDigest: digest, bindingDigest: digest }) }) })
export async function adoptedParent(project: string, revision: string, expectedHash: string, signal: AbortSignal) {
  const value = await sessionBoundRequest(c => versionlessApi.get('/render/projects/' + encodeURIComponent(project)
    + '/timeline/revisions/' + encodeURIComponent(revision), c), signal)
  const parsed = recipeDetail.safeParse(value)
  if (!parsed.success) return null
  const { operationProvenance: trace, revision: stored } = parsed.data
  return stored.id === revision && !stored.isMerge && trace.finalCandidateHash === expectedHash
    && trace.baseRevisionId === stored.parentRevisionId ? stored.parentRevisionId : null
}

const dependency = z.object({ type:id, identity:id, version:z.number().int().positive(), digest:id })
const workflowPackage = z.object({
  pin:z.object({ assetId:id, version:z.number().int().positive(), contentDigest:digest }),
  manifest:z.object({contract:z.object({ format:id, dependencies:dependency.array(), actions:z.string().array().optional() })}),
})

export async function recipeTemplates(tenant:string, project:string, signal:AbortSignal) {
  const url = '/tenants/' + encodeURIComponent(tenant) + '/projects/' + encodeURIComponent(project) + '/creative-workflows/packages'
  const files = workflowPackage.array().parse(await sessionBoundRequest(c => versionlessApi.get(url,c),signal))
  return files.flatMap(({pin,manifest}) => {
    const [flow,animation] = manifest.contract.dependencies
    if (manifest.contract.format !== 'private-creative-package.v1' || flow?.type !== 'workflow.node.v2'
        || animation?.type !== 'animation') return []
    return [{source:{pin,workflowId:flow.identity,workflowVersion:flow.version,workflowDigest:flow.digest},
      recipeId:animation.identity, version:animation.version, digest:animation.digest, actions:manifest.contract.actions}]
  })
}
