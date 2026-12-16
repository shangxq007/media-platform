import { z } from 'zod'
import { boardAdoption } from './storyboards'
import { sessionBoundRequest } from './oidc-transport'
import { versionlessApi } from './app/versionless-api'

const id = z.string().min(1)
const nullable = z.string().nullish()
const binding = z.object({ slot: z.string(), clipId: id, artifactId: id, contentDigest: id, streamId: id })
const change = z.object({ clipId: id, field: z.enum(['POSITION_X_MICROS','MASK_FEATHER_KEY_MICROS']), keyTime: nullable, value: z.number().int() })
const template = z.object({ pin: z.object({assetId:id, version:z.number().int().positive(), contentDigest:id}),
  workflowId:id, workflowVersion:z.number().int().positive(), workflowDigest:id })
const draft = z.object({ title: id, refId: z.literal('main'), baseRevisionId: id, baseContentHash: id,
  recipe: z.object({ recipeId: id, version: z.number().int(), contentDigest: id, bindings: binding.array(), template: template.optional() }).nullish(),
  storyboard: boardAdoption.nullish(), split: z.object({ placement: binding, timelineTime: id }).nullish(), adjustments: change.array() })
const version = z.object({ proposalId: id, version: z.number().int(), predecessor: z.number().nullish(), authorId: id, origin: id, contentDigest: id, draft })
const summary = z.object({ proposalId: id, currentVersion: z.number().int(), title: id, closed: z.boolean(), acceptedVersion: z.number().nullish() })
const step = z.object({ definitionId: id, version: id, target: z.object({ clipId: id }).nullish(), parameters: z.record(z.string(),z.unknown()) })
const plan = z.object({ batchId: id, batchDigest: id, baseRevisionId: id, baseContentHash: id, finalCandidateHash: id, noOp: z.boolean(), canonicalTimelineJson: id })
const review = z.object({ version, approvingActor: id, reviewDigest: id, baseTimelineJson: id, defaults: step.array(), effective: z.object({ operations: step.array(),
  changes: z.array(z.object({ adjustment: change, defaultValue: z.number() })) }), preview: plan })
const receipt = z.object({ status: id, batchId: id, batchDigest: id, baseRevisionId: id, newRevisionId: nullable, newContentHash: id, replayed: z.boolean() })
const outcome = z.object({ proposalId: id, currentVersion: z.number().int(), closed: z.boolean(), acceptedVersion: z.number().nullish(), acceptedBy: nullable, receipt: receipt.nullish(), workflowPlanDigest: id.nullish() })
const suggestion = z.object({ status: id, message: id, expectedVersion: z.number().int(), proposalId: nullable, draft: draft.nullish() })
export type ProposalVersion = z.infer<typeof version>
export type ProposalDraft = z.infer<typeof draft>
export type ProposalChange = z.infer<typeof change>
export type ProposalReview = z.infer<typeof review>
export type ProposalSummary = z.infer<typeof summary>
export type ProposalOutcome = z.infer<typeof outcome>
export function proposalLibrary(tenant: string, project: string) {
  const base = '/tenants/' + encodeURIComponent(tenant) + '/projects/' + encodeURIComponent(project) + '/creative-proposals'
  const at = (id: string) => '/' + encodeURIComponent(id)
  const pin = (v: ProposalVersion) => at(v.proposalId) + '/versions/' + v.version
  const get = (url: string, signal?: AbortSignal) => sessionBoundRequest(c => versionlessApi.get(base + url,c),signal)
  const post = (url: string, data: unknown, match?: number | string, signal?: AbortSignal) => sessionBoundRequest(c => versionlessApi.post(base + url,data ?? undefined,
    match === undefined ? c : { ...c, headers: { 'If-Match': '"' + match + '"' } }),signal)
  return {
    list: () => get('').then(data => summary.array().parse(data)),
    history: (id: string) => get(at(id) + '/versions').then(data => version.array().parse(data)),
    save: (draft: ProposalDraft, origin: 'MANUAL' | 'PAGE_AI', parent?: ProposalVersion) =>
      post(parent ? at(parent.proposalId) + '/versions' : '',{ draft,origin },parent?.version).then(data => version.parse(data)),
    preview: (v: ProposalVersion) => post(pin(v) + '/preview',null).then(data => review.parse(data)),
    confirm: (v: ProposalVersion,digest: string) => post(pin(v) + '/confirm',null,digest).then(data => receipt.parse(data)),
    close: (v: ProposalVersion) => post(at(v.proposalId) + '/close',null,v.version).then(data => outcome.parse(data)),
    outcome: (id: string) => get(at(id) + '/outcome').then(data => outcome.parse(data)),
    undoReview: (id: string) => post(at(id) + '/undo/preview',null).then(data => plan.parse(data)),
    undo: (id: string,digest: string) => post(at(id) + '/undo/confirm',null,digest).then(data => receipt.parse(data)),
    ask: (text: string, baseRevisionId: string, selectedClipId: string | null, v?: ProposalVersion) =>
      post('/conversation',{ text,baseRevisionId,selectedClipId,proposalId:v?.proposalId ?? null,expectedVersion:v?.version ?? 0 }).then(data => suggestion.parse(data)),
  }
}
