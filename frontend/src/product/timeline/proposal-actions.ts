import { z } from 'zod'
import { splitSource, type ProposalDraft, draftFingerprint, type ProposalOutcome, type ProposalReview, type ProposalVersion } from '../../api/creative-proposals'

const id = z.string().trim().min(1)
const action = z.discriminatedUnion('kind', [
  z.object({ kind: z.literal('create'), intent: id, origin: z.enum(['MANUAL','PAGE_AI']), fingerprint: id.optional(),
    recovery: z.object({ clipId:id, time:id, suggestion:splitSource.optional(), scope:id }).optional() }),
  z.object({
    kind: z.literal('confirm'), intent: id, proposalId: id, version: z.number().int().positive(),
    revision: id.optional(), actor: id, contentDigest: id, reviewDigest: id, batchId: id, batchDigest: id,
    baseRevisionId: id, baseContentHash: id, finalCandidateHash: id, noOp: z.boolean(),
  }),
])
type Action = z.infer<typeof action>
type Creation = Extract<Action, {kind:'create'}>
export async function firstSave(tenant:string, project:string, actor:string, origin:Creation['origin'], draft:ProposalDraft) {
  const intent = crypto.randomUUID()
  const fingerprint = await draftFingerprint(draft)
  const scope = JSON.stringify([tenant,project,actor,intent,origin,fingerprint])
  const split = draft.split
  return { kind:'create' as const, intent, origin, fingerprint, recovery:split && {
    clipId:split.placement.clipId, time:split.timelineTime, suggestion:split.suggestion, scope,
  } || undefined }
}

export function retryable(pin:Creation, tenant:string, project:string, actor:string) {
  return !!pin.fingerprint && z.string().uuid().safeParse(pin.intent).success &&
    pin.recovery?.scope === JSON.stringify([tenant,project,actor,pin.intent,pin.origin,pin.fingerprint])
}

export async function matchesCreation(pin: Creation, actor: string, v: ProposalVersion) {
  return !!pin.fingerprint && v.proposalId === pin.intent && v.version === 1 && v.predecessor == null
    && v.authorId === actor && v.origin === pin.origin && pin.fingerprint === await draftFingerprint(v.draft)
}

type Confirmation = Extract<Action, {kind:'confirm'}>
type Plan = Pick<Confirmation,'batchId'|'batchDigest'|'baseRevisionId'|'finalCandidateHash'|'noOp'>

// One tab, principal and project. Only references survive reload, never a prompt, draft or snapshot.
export function proposalActions(tenant: string, project: string, actor: string) {
  const key = 'proposal-actions:' + JSON.stringify([tenant,project,actor])
  const read = () => action.array().parse(JSON.parse(sessionStorage.getItem(key) ?? '[]'))
  const target = (a: Action) => a.kind === 'create' ? '' : a.proposalId
  return {
    actor, read,
    reserve(value: Action) {
      const next = action.parse(value)
      const current = read()
      if (current.some(item => target(item) === target(next))) throw Error('Check the pending proposal first.')
      sessionStorage.setItem(key,JSON.stringify([...current,next]))
      return next
    },
    bindRevision(value: Action, revision: string) {
      const current = read()
      const pin = current.find(item => item.intent === value.intent)
      if (pin?.kind !== 'confirm' || (pin.revision && pin.revision !== revision)) return false
      pin.revision = revision
      sessionStorage.setItem(key,JSON.stringify(current))
      return true
    },
    finish(value: Action) {
      const current = read()
      const rest = current.filter(item => item.intent !== value.intent || item.kind !== value.kind ||
        (item.kind === 'create' && JSON.stringify(item) !== JSON.stringify(value)))
      if (rest.length === current.length) return false
      if (rest.length) sessionStorage.setItem(key,JSON.stringify(rest))
      else sessionStorage.removeItem(key)
      return true
    },
  }
}

export function confirmation(review: ProposalReview): Confirmation {
  const { proposalId, version, contentDigest } = review.version
  const { batchId, batchDigest, baseRevisionId, baseContentHash, finalCandidateHash, noOp } = review.preview
  return { kind:'confirm', intent:crypto.randomUUID(), proposalId, version, contentDigest,
    actor:review.approvingActor, reviewDigest:review.reviewDigest,
    batchId, batchDigest, baseRevisionId, baseContentHash, finalCandidateHash, noOp }
}

export function matchesPlan(plan: Plan, receipt: ProposalOutcome['receipt']) {
  return !!receipt && receipt.batchId === plan.batchId && receipt.batchDigest === plan.batchDigest
    && receipt.baseRevisionId === plan.baseRevisionId && receipt.newContentHash === plan.finalCandidateHash
    && (receipt.parentRevisionId == null || receipt.parentRevisionId === plan.baseRevisionId)
    && (receipt.targetRefId == null || receipt.targetRefId === 'main')
    && (plan.noOp ? receipt.status === 'NO_OP' && receipt.newRevisionId == null
      : receipt.status === 'APPLIED' && !!receipt.newRevisionId?.trim() && receipt.newRevisionId !== plan.baseRevisionId)
}

export function matchesConfirmation(pin: Confirmation, actor: string, history: ProposalVersion[], result: ProposalOutcome) {
  const v = history.find(v => v.proposalId === pin.proposalId && v.version === pin.version)
  // The outcome exposes the canonical batch digest, not the private persisted review digest.
  return pin.actor === actor && result.acceptedBy === actor && result.proposalId === pin.proposalId
    && result.acceptedVersion === pin.version && result.currentVersion === pin.version
    && (!pin.revision || result.receipt?.newRevisionId === pin.revision)
    && v?.contentDigest === pin.contentDigest && v.draft.baseRevisionId === pin.baseRevisionId
    && v.draft.baseContentHash === pin.baseContentHash && matchesPlan(pin,result.receipt)
}
