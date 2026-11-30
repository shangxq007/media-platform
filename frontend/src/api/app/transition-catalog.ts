import { z } from 'zod'
import { sessionBoundRequest } from '../oidc-transport'
import { versionlessApi } from './versionless-api'

const field = z.object({ type: z.literal('string'), required: z.boolean(), allowedValues: z.array(z.string()).optional() })
const operation = z.object({
  id: z.string().regex(/^timeline\.transition\.[a-z-]+\.(create|update|delete)$/),
  version: z.string().regex(/^\d+\.\d+$/),
  lifecycle: z.literal('ACTIVE'),
  target: z.enum(['CLIP_SCOPE', 'TRANSITION']),
  parameters: z.record(z.string(), field),
})
const videoDefinition = z.object({
  definitionId: z.string().startsWith('video.'),
  format: z.string(),
  executionCheck: z.literal('REVISION_FEASIBILITY'),
  transition: z.object({
    label: z.string(), media: z.literal('VIDEO'), defaults: z.record(z.string(), z.string()),
    fixedParameters: z.record(z.string(), z.string()), constraints: z.array(z.string()),
    create: operation, update: operation, delete: operation,
  }),
})
export type VideoTransitionDefinition = z.infer<typeof videoDefinition>
export type TransitionOperation = z.infer<typeof operation>

export function readVideoTransitionCatalog(value: unknown): VideoTransitionDefinition[] {
  const records = z.array(z.object({ kind: z.string(), definitionId: z.string() }).passthrough()).parse(value)
  const entries = z.array(videoDefinition).nonempty().parse(records.filter(
    row => row.kind === 'TRANSITION' && row.definitionId.startsWith('video.')))
  if (new Set(entries.map(row => row.definitionId)).size !== entries.length) throw new Error('Duplicate transition registration')
  for (const { transition: t } of entries) {
    if (t.create.target !== 'CLIP_SCOPE' || t.update.target !== 'TRANSITION' || t.delete.target !== 'TRANSITION'
        || !t.create.id.endsWith('.create') || !t.update.id.endsWith('.update') || !t.delete.id.endsWith('.delete')) {
      throw new Error('Unexpected transition operation target')
    }
  }
  return entries
}

export async function loadVideoTransitionCatalog(tenant: string, project: string, signal: AbortSignal) {
  const path = '/tenants/' + encodeURIComponent(tenant) + '/projects/' + encodeURIComponent(project)
    + '/semantic/operations/creative-definitions'
  return readVideoTransitionCatalog(await sessionBoundRequest(c => versionlessApi.get(path, c), signal))
}
