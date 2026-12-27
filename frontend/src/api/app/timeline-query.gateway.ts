import { z } from 'zod'
import type { CanonicalHeadReference, GatewayResult, RevisionChangeSummary, RevisionComparison, RevisionDetail, RevisionListEntry, TimelineQueryGateway } from '../../product/timeline/gateways'
import { contentHash, isContentHash, projectId, revisionId, timelineId, type ProjectId } from '../../product/timeline/types'
import { gatewayFailure, responseValidationFailure } from './gateway-error'
import { versionlessTransport, type VersionlessTransport } from './versionless-api'

const IdSchema = z.string().min(1).max(64).regex(/^[A-Za-z0-9._:-]+$/)
const TimelineDigestSchema = z.string().refine(isContentHash)

const RevisionSchema = z.object({
  id: IdSchema,
  revisionNumber: z.number().int(),
  parentRevisionId: IdSchema.nullable().optional(),
  source: z.string().nullish(),
  message: z.string().nullish(),
  labels: z.array(z.string()).nullish(),
  authorUserId: z.string().nullish(),
  createdAt: z.string(),
  isMerge: z.boolean().optional(),
})

const SummarySchema = z.object({
  supported: z.boolean().optional(),
  tracksAdded: z.number().int().optional(),
  tracksRemoved: z.number().int().optional(),
  tracksModified: z.number().int().optional(),
  clipsAdded: z.number().int().optional(),
  clipsRemoved: z.number().int().optional(),
  clipsModified: z.number().int().optional(),
  assetsAdded: z.number().int().optional(),
  assetsRemoved: z.number().int().optional(),
})

const CurrentSchema = z.object({
  revisionId: IdSchema,
  revision: z.object({
    revisionId: IdSchema,
    productId: IdSchema,
    semanticContext: z.object({ timelineContentDigest: TimelineDigestSchema }),
  }),
})

const BatchDigest = z.string().regex(/^[0-9a-f]{64}$/)
const VersionedEvidence = z.object({ id: z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,79}$/),
  version: z.number().int().positive(), digest: BatchDigest })
const NativePts = z.string().regex(/^(0|-?[1-9][0-9]{0,18})$/)
const RecordedTime = z.string().regex(/^(0|-?[1-9][0-9]{0,37})\/[1-9][0-9]{0,37}$/)
const FrameSourceId = z.string().min(1).max(256).refine(id =>
  Array.from(id).every(char => char.charCodeAt(0) >= 32 && char.charCodeAt(0) !== 127))
const ReviewedFramePair = z.object({
  format: z.literal('cut-frame-pair.v1'), artifactId: FrameSourceId, contentDigest: BatchDigest, streamId: FrameSourceId,
  sourceStart: RecordedTime, sourceEnd: RecordedTime, playbackOrigin: RecordedTime, timeBase: RecordedTime,
  beforePts: NativePts, afterPts: NativePts, boundaryPts: NativePts,
})
const EditReceiptSchema = z.object({
  creativeRecipe: z.object({ recipeId: IdSchema, version: z.number().int().positive(), contentDigest: BatchDigest, bindingDigest: BatchDigest }).optional(),
  sourceRevisionId: IdSchema.optional(),
  formatVersion: z.enum(['operation-batch-provenance-v1','operation-batch-provenance-v3','operation-batch-provenance-v4','operation-batch-provenance-v5']), batchId: IdSchema, batchDigest: BatchDigest,
  baseRevisionId: IdSchema, finalCandidateHash: TimelineDigestSchema,
  steps: z.array(z.object({
    index: z.number().int().nonnegative(), definitionId: z.string().min(1), version: z.string().min(1),
    renditionChange: z.object({ placementId: IdSchema, pins: z.object({ shotVersion: BatchDigest, targetShotVersion: BatchDigest.optional(),
      fromArtifactId: FrameSourceId, fromContentDigest: BatchDigest, fromStreamId: FrameSourceId,
      artifactId: FrameSourceId, contentDigest: BatchDigest, mediaStreamId: FrameSourceId, deliveryRunId: IdSchema.optional() }) }).optional(),
    proposalBasis: z.object({ stepIndex: z.number().int().nonnegative(),
      source: z.enum(['GENERATED', 'TEMPLATE', 'IMPORTED_PACKET', 'DETECTED_SPLIT']),
      labelOrigin: z.enum(['SAVED', 'DRAFT', 'IMPORTED', 'EXPLICIT', 'UNKNOWN', 'NOT_APPLICABLE']),
      savedLabelVersion: z.number().int().positive().optional(), observationDigest: BatchDigest.optional(),
      template: VersionedEvidence.optional(), policy: VersionedEvidence.optional(),
      framePair: ReviewedFramePair.optional().catch(undefined),
    }).optional(),
  })).min(1).max(200),
}).refine(trace => (trace.formatVersion === 'operation-batch-provenance-v3'
  ? !!trace.sourceRevisionId && trace.steps.length === 1 && trace.steps[0].definitionId === 'timeline.revision.restore'
  : trace.formatVersion === 'operation-batch-provenance-v1'
  ? ['timeline.temporal.set-rate','timeline.clip.voiceover.replace','timeline.transition.audio-crossfade.create',
    'timeline.transition.audio-crossfade.update','timeline.transition.audio-crossfade.delete'].includes(trace.steps[0].definitionId)
  : trace.formatVersion === 'operation-batch-provenance-v5' ? !!trace.creativeRecipe : trace.steps.some(step => step.proposalBasis !== undefined || step.renditionChange !== undefined))
  && trace.steps.every((step, index) => step.index === index
    && (!step.renditionChange || step.definitionId === 'timeline.clip.shot-rendition.replace') && (!step.proposalBasis || step.proposalBasis.stepIndex === index)))

const DetailSchema = z.object({ authoredByCaller:z.boolean().optional(), revision: RevisionSchema, changeSummary: SummarySchema, patchOpCount: z.number().int(),
  operationProvenance: z.unknown().optional() })
const ComparisonSchema = z.object({
  fromRevision: RevisionSchema,
  toRevision: RevisionSchema,
  summary: SummarySchema,
  entityChanges: z.array(z.object({ kind: z.string(), entityId: z.string(), action: z.string() })),
})

function mapRevision(input: z.infer<typeof RevisionSchema>): RevisionListEntry {
  return {
    id: revisionId(input.id),
    revisionNumber: input.revisionNumber,
    parentRevisionId: input.parentRevisionId ? revisionId(input.parentRevisionId) : null,
    source: input.source ?? 'UNKNOWN',
    message: input.message ?? null,
    labels: input.labels ?? [],
    authorUserId: input.authorUserId ?? null,
    createdAt: input.createdAt,
    isMerge: input.isMerge ?? false,
  }
}

function mapSummary(input: z.infer<typeof SummarySchema>): RevisionChangeSummary {
  return {
    supported: input.supported ?? false,
    tracksAdded: input.tracksAdded ?? 0,
    tracksRemoved: input.tracksRemoved ?? 0,
    tracksModified: input.tracksModified ?? 0,
    clipsAdded: input.clipsAdded ?? 0,
    clipsRemoved: input.clipsRemoved ?? 0,
    clipsModified: input.clipsModified ?? 0,
    assetsAdded: input.assetsAdded ?? 0,
    assetsRemoved: input.assetsRemoved ?? 0,
  }
}

const projectPath = (value: ProjectId) => encodeURIComponent(value)

const editingBranches = (project: ProjectId) => `/render/projects/${projectPath(project)}/timeline/branches`
const EditingRef = z.string().regex(/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/)
const BranchAuthority = z.object({ projectId: IdSchema, refId: EditingRef, headRevisionId: IdSchema,
  contentHash: TimelineDigestSchema, history: z.array(RevisionSchema) })

export async function readEditingBranch(project: ProjectId, refId: string, signal?: AbortSignal, expectedOidcBinding?: object): Promise<GatewayResult<{
  head: CanonicalHeadReference
  history: readonly RevisionListEntry[]
}>> {
  try {
    const response = await versionlessTransport.get(`${editingBranches(project)}/${encodeURIComponent(refId)}`, { signal, expectedOidcBinding })
    const data = BranchAuthority.parse(response.data)
    if (data.projectId !== project || data.refId !== refId || data.history[0]?.id !== data.headRevisionId) {
      return responseValidationFailure('Branch response did not match the requested branch and head.')
    }
    return { ok: true, value: { head: { projectId: project, timelineId: timelineId(project),
      revisionId: revisionId(data.headRevisionId), contentHash: contentHash(data.contentHash) },
    history: data.history.map(mapRevision) } }
  } catch (error) { return gatewayFailure(error) }
}

export async function listEditingBranches(project: ProjectId, signal: AbortSignal) {
  const response = await versionlessTransport.get(editingBranches(project), { signal })
  return z.array(EditingRef).parse(response.data)
}

export function createTimelineQueryGateway(transport: VersionlessTransport = versionlessTransport): TimelineQueryGateway {
  return {
    async getHead(requestedProjectId) {
      try {
        const response = await transport.get(`/timeline-git/products/${projectPath(requestedProjectId)}/revisions/current`)
        const parsed = CurrentSchema.safeParse(response.data)
        if (!parsed.success) return responseValidationFailure('Canonical HEAD response did not match the required contract.')
        if (parsed.data.revisionId !== parsed.data.revision.revisionId || parsed.data.revision.productId !== requestedProjectId) {
          return responseValidationFailure('Canonical HEAD identity did not match the requested Project.')
        }
        return { ok: true, value: {
          projectId: projectId(parsed.data.revision.productId),
          timelineId: timelineId(parsed.data.revision.productId),
          revisionId: revisionId(parsed.data.revisionId),
          contentHash: contentHash(parsed.data.revision.semanticContext.timelineContentDigest),
        } }
      } catch (error) { return gatewayFailure(error) }
    },
    async listRevisions(requestedProjectId) {
      try {
        const response = await transport.get(`/render/projects/${projectPath(requestedProjectId)}/timeline/revisions`, { params: { limit: 50 } })
        const parsed = z.array(RevisionSchema).safeParse(response.data)
        if (!parsed.success) return responseValidationFailure('Revision history response did not match the required contract.')
        return { ok: true, value: parsed.data.map(mapRevision) }
      } catch (error) { return gatewayFailure(error) }
    },
    async getRevision(requestedProjectId, requestedRevisionId) {
      try {
        const response = await transport.get(`/render/projects/${projectPath(requestedProjectId)}/timeline/revisions/${encodeURIComponent(requestedRevisionId)}`)
        const parsed = DetailSchema.safeParse(response.data)
        if (!parsed.success) return responseValidationFailure('Revision detail response did not match the required contract.')
        if (parsed.data.revision.id !== requestedRevisionId) {
          return responseValidationFailure('Revision detail identity did not match the exact requested revision.')
        }
        // Older revisions and unrecognized metadata remain browsable without exposing an Undo target.
        const receipt = EditReceiptSchema.safeParse(parsed.data.operationProvenance)
        const detail: RevisionDetail = {
          authoredByCaller: parsed.data.authoredByCaller,
          revision: mapRevision(parsed.data.revision),
          changeSummary: mapSummary(parsed.data.changeSummary),
          changeCount: parsed.data.patchOpCount,
          ...(receipt.success ? { editReceipt: receipt.data } : {}),
        }
        return { ok: true, value: detail }
      } catch (error) { return gatewayFailure(error) }
    },
    async compare(requestedProjectId, from, to) {
      try {
        const response = await transport.get(`/render/projects/${projectPath(requestedProjectId)}/timeline/revisions/compare`, { params: { from, to } })
        const parsed = ComparisonSchema.safeParse(response.data)
        if (!parsed.success) return responseValidationFailure('Revision comparison response did not match the required contract.')
        if (parsed.data.fromRevision.id !== from || parsed.data.toRevision.id !== to) {
          return responseValidationFailure('Revision comparison identities did not match the exact ordered requested pair.')
        }
        const comparison: RevisionComparison = {
          fromRevision: mapRevision(parsed.data.fromRevision),
          toRevision: mapRevision(parsed.data.toRevision),
          summary: mapSummary(parsed.data.summary),
          entityChanges: parsed.data.entityChanges,
        }
        return { ok: true, value: comparison }
      } catch (error) { return gatewayFailure(error) }
    },
  }
}

export const timelineQueryGateway = createTimelineQueryGateway()
