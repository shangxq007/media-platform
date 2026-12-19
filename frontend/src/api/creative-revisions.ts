import { z } from 'zod'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest } from './oidc-transport'
import * as api from '../contracts/revision.generated'

export type RevisionView = z.infer<typeof api.RevisionView>
export type RevisionPoint = RevisionView['history'][number]
export type Decision = z.infer<typeof api.RevisionDecision>
export type Target = z.input<typeof api.selector>
type ProductionEndpoint =
  | typeof api.productionChanges
  | typeof api.decideProductionUse
  | typeof api.productionOutput
  | typeof api.productionCatalog
  | typeof api.previewProduction
  | typeof api.confirmProduction
  | typeof api.productionReceipt
  | typeof api.closeProduction
type Endpoint =
  | ProductionEndpoint
  | typeof api.creativeHistory
  | typeof api.revisionReceipt
  | typeof api.resolveRevision
  | typeof api.decideRevision
  | typeof api.previewDecision
  | typeof api.rejectSnapshot
  | typeof api.rejectedSnapshot
export function failureStatus(err: unknown) {
  const failure = z
    .object({ response: z.object({ status: z.number(), data: z.unknown() }) })
    .safeParse(err)
  return failure.success ? failure.data.response.status : 0
}
async function request(
  endpoint: Endpoint,
  args: Record<string, string | number>,
  input?: unknown,
) {
  endpoint.params.parse(args)
  const body = endpoint.body.parse(input)
  const path = endpoint.path.replace(/\{(\w+)\}/g, (_, name: string) =>
    encodeURIComponent(args[name]),
  )
  const params = Object.fromEntries(endpoint.query.map((k) => [k, args[k]]))
  try {
    return await sessionBoundRequest<unknown>((c) =>
      versionlessApi.request({
        ...c,
        method: endpoint.method,
        url: path,
        params,
        data: body,
      }),
    )
  } catch (error) {
    const status = failureStatus(error)
    if ('400' in endpoint.errors && (status === 400 || status === 403 || status === 404 || status === 409)) {
      const data = z
        .object({
          response: z.object({
            status: z.literal(status),
            data: endpoint.errors[status],
          }),
        })
        .safeParse(error)
      if (data.success && data.data.response.data.status === status)
        throw data.data
    }
    throw error
  }
}
export const workspaceId = z.string().min(1).brand<'Workspace'>()
export function storyboardPath(
  workspace: z.infer<typeof workspaceId>,
  project: z.infer<typeof api.projectId>,
  pin: RevisionPoint['pin'],
  shot: string,
) {
  return (
    '/w/' +
    encodeURIComponent(workspace) +
    '/projects/' +
    encodeURIComponent(project) +
    '/storyboard#board=' +
    pin.assetId +
    '&version=' +
    pin.version +
    '&shot=' +
    encodeURIComponent(shot)
  )
}
export function creativeRevisions(
  tenant: z.infer<typeof api.tenantId>,
  project: z.infer<typeof api.projectId>,
) {
  const scope = { tenant, project }
  return {
    async read(target: api.RevisionTarget, selected = 1) {
      const data = api.creativeHistory.success.parse(
        await request(api.creativeHistory, { ...scope, ...target, selected }),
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

    async preview(body: Decision) {
      return api.previewDecision.success.parse(
        await request(api.previewDecision, scope, body),
      )
    },
    async send(key: api.Operation, body: Decision, binding: string) {
      return api.decideRevision.success.parse(
        await request(
          api.decideRevision,
          { ...scope, key },
          { intent: body, binding },
        ),
      )
    },
    async resolve(key: api.Operation, target: api.RevisionTarget) {
      return api.resolveRevision.success.parse(
        await request(api.resolveRevision, { ...scope, key }, target),
      )
    },
    async lookup(key: api.Operation) {
      return api.revisionReceipt.success.parse(
        await request(api.revisionReceipt, { ...scope, key }),
      )
    },
  }
}
export async function timelineRejection(
  tenant: string,
  project: string,
  revision: string,
  digest: string,
  reject = false,
) {
  const pin = api.TimelineSelection.parse({ revision, digest })
  const endpoint = reject ? api.rejectSnapshot : api.rejectedSnapshot
  return endpoint.success.parse(
    await request(
      endpoint,
      { tenant, project, ...pin },
      reject ? pin : undefined,
    ),
  )
}

export function productionSets(tenant: string, project: string) {
  const scope = { tenant, project }
  return {
    changes: async (base: z.input<typeof api.ProjectCreativeVersionPin>) => api.productionChanges.success.parse(await request(api.productionChanges,scope,base)),
    decide: async (input:z.input<typeof api.UpdateDecision>) => api.decideProductionUse.success.parse(await request(api.decideProductionUse,scope,input)),
    output: async (input: z.input<typeof api.OutputRequest>) => api.productionOutput.success.parse(await request(api.productionOutput,scope,input)),
    close: async (operation: string) => api.closeProduction.success.parse(await request(api.closeProduction, { ...scope, operation })),
    catalog: async () => api.productionCatalog.success.parse(await request(api.productionCatalog, scope)),
    preview: async (command: z.input<typeof api.ProductionCommand>) =>
      api.previewProduction.success.parse(await request(api.previewProduction, scope, command)),
    confirm: async (confirmation: z.input<typeof api.ProductionConfirmation>) =>
      api.confirmProduction.success.parse(await request(api.confirmProduction, scope, confirmation)),
    receipt: async (operation: string) =>
      api.productionReceipt.success.parse(await request(api.productionReceipt, { ...scope, operation })),
  }
}
