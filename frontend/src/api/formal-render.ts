import type { SemanticBatch, SemanticStep } from '../contracts/semantic-batch.generated'
import { decodeCompositionAspect, type CompositionAspectRatio } from '../contracts/app/composition-aspect'
import { z } from 'zod'
import { subtitleDecorationId } from '../contracts/app/render-job'
import { versionlessApi } from './app/versionless-api'
import { sessionBoundRequest as request } from './oidc-transport'
import { RENDER_JOB_STATUSES } from '../contracts/app/render-job'

const id = z.string().min(1)
const part = (value: string) => encodeURIComponent(id.parse(value))
export interface RenderIntent { revisionId: string; extent: { startMillis: number; endMillis: number; frameRateNumerator: number; frameRateDenominator: number; width?: number; height?: number }; outputFormat: 'MP4'; profile: string }
export interface IncrementalIntent extends Omit<RenderIntent, 'revisionId'> { targetRevisionId: string; referenceRevisionId: string; referenceRenderJobId: string }
export interface ClipEdit { refId?: string; type: 'TRIM_CLIP' | 'MOVE_CLIP' | 'DELETE_CLIP' | 'SPLIT_CLIP' | 'RIPPLE_DELETE_CLIP'; baseRevisionId: string; baseContentHash: string; clipId: string; delta?: string; absolute?: boolean; edge?: 'START' | 'END'; splitTime?: string; rightClipId?: string; destinationTrackId?: string; commandId: string }
export interface VideoTransformCommand { baseRevisionId: string; baseContentHash: string; clipId: string;
  parameters: Extract<SemanticStep, { definitionId: 'timeline.clip.transform.set' }>['parameters']; commandId: string }
export interface VideoEffectCommand { baseRevisionId: string; baseContentHash: string; clipId: string;
  brightness: number; contrast: number; saturation: number; grayscale: boolean;
  fadeInSeconds: number; fadeOutSeconds: number; blurRadiusPixels?: number; enabled: boolean; commandId: string }
export interface TransitionCommand { baseRevisionId: string; baseContentHash: string; outgoingClipId: string;
  transitionId: string; incomingClipId?: string; duration?: string; commandId: string }
export interface AudioMixCommand { baseRevisionId: string; baseContentHash: string; trackId: string; clipId: string; gain: number; mute: boolean; pan: number; commandId: string }
const Submission = z.object({ renderJobId: id, requestId: id, executionPlanId: id, status: z.literal('PLANNED'), workflowId: id, workflowStarted: z.boolean() })
const Result = z.object({ renderJobId: id, status: z.enum(RENDER_JOB_STATUSES), finalArtifactId: id.nullable(), failureCode: z.string().nullable() })
export type RenderResult = z.infer<typeof Result>
const Revision = z.object({ revisionId: id, productId: id, contentDigest: id, timelineContentHash: id })
const Head = z.object({ revisionId: id, revision: z.object({ revisionId: id, productId: id, semanticContext: z.object({ timelineContentDigest: id }) }) })
const Lifecycle = Result.extend({ timelineRevisionId: id, projectId: id })
export type RenderLifecycle = z.infer<typeof Lifecycle>

const jobPath = (tenant: string, project: string, job: string) => `/tenants/${part(tenant)}/projects/${part(project)}/render-jobs/${part(job)}`
const RasterProfile = z.object({
  minWidth: z.number().int().positive(), minHeight: z.number().int().positive(),
  maxWidth: z.number().int().positive(), maxHeight: z.number().int().positive(),
  maxPixels: z.number().int().positive(), alignment: z.number().int().positive(),
})
export type RasterProfile = z.infer<typeof RasterProfile>

function wireValue<T>(value: T | undefined): T {
  if (value === undefined) throw new Error('Incomplete clip operation')
  return value
}

function clipBatch(command: ClipEdit): SemanticBatch {
  const target = { clipId: command.clipId }
  let step: SemanticStep
  switch (command.type) {
    case 'TRIM_CLIP': step = { definitionId: 'timeline.trim', target, parameters: { edge: wireValue(command.edge), delta: wireValue(command.delta) } }; break
    case 'SPLIT_CLIP': step = { definitionId: 'timeline.clip.split', target,
      parameters: { rightClipId: wireValue(command.rightClipId), splitTimelineTime: wireValue(command.splitTime) } }; break
    case 'MOVE_CLIP': {
      const parameters = { delta: wireValue(command.delta), absolute: command.absolute ?? false }
      step = command.destinationTrackId
        ? { definitionId: 'timeline.clip.relocate', target, parameters: { ...parameters, destinationTrackId: command.destinationTrackId } }
        : { definitionId: 'timeline.move', target, parameters }
      break
    }
    case 'DELETE_CLIP': step = { definitionId: 'timeline.delete', target }; break
    case 'RIPPLE_DELETE_CLIP': step = { definitionId: 'timeline.clip.ripple-delete', version: '1.0', target }; break
  }
  return { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
    baseContentHash: command.baseContentHash, refId: command.refId, operations: [step] }
}

const batchEndpoint = (tenant: string, project: string) =>
  `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/batch/v2`
const profileId = z.string().regex(/^[a-z0-9-]{1,40}$/)
const resolvedFont = z.object({ id: profileId, label: id })
const fontCatalog = z.array(resolvedFont.extend({ family: id, style: id })).min(1)
  .refine(entries => new Set(entries.map(entry => entry.id)).size === entries.length, 'Duplicate subtitle font ID')
export type SubtitleFontCatalog = z.infer<typeof fontCatalog>
const subtitleDecorationCatalog = z.array(z.object({
  id: z.string().refine(subtitleDecorationId, 'Invalid versioned subtitle decoration ID'), label: id, placement: z.literal('right-of-cue-v1'),
  size: z.number().int().positive(), gap: z.number().int().nonnegative(), referenceWidth: z.number().int().positive(),
})).refine(entries => new Set(entries.map(entry => entry.id)).size === entries.length, 'Duplicate subtitle decoration ID')
export type SubtitleDecorationCatalog = z.infer<typeof subtitleDecorationCatalog>

const planSchema = z.object({ batchDigest: z.string().regex(/^[0-9a-f]{64}$/),
  batchId: id.optional(), baseRevisionId: id.optional(), baseContentHash: id.optional(), finalCandidateHash: id.optional(), noOp: z.boolean().optional(),
  resolvedSubtitleFont: resolvedFont.optional(), canonicalTimelineJson: z.string().optional(),
  steps: z.array(z.object({ index: z.number().int().nonnegative().optional(), definitionId: id.optional(), candidateHash: id.optional(),
    changes: z.array(z.object({ identity: z.string(), primary: z.boolean() })) })),
  outcomes: z.array(z.object({ index: z.number().int().nonnegative(), status: z.enum(['APPLIED', 'NO_OP']) })).optional() })

export type SemanticBatchPreview = z.infer<typeof planSchema>

export const portraitRecipe = 'portrait-blurred-background.v1'
const portraitSequence = ['timeline.track.add', 'timeline.media-clip.add', 'timeline.clip.transform.set',
  'timeline.clip.effect.set', 'timeline.clip.transform.set']
const portraitOperations = z.custom<[SemanticStep, ...SemanticStep[]]>(value => Array.isArray(value)
  && value.length === portraitSequence.length && value.every((step, i) => step?.definitionId === portraitSequence[i]
    && step.version === (i < 2 ? '1.0' : '2.0') && step.parameters && typeof step.parameters === 'object'))
const portraitPlan = z.object({ recipe: z.literal(portraitRecipe),
  batch: z.object({ batchId: id, baseRevisionId: id, baseContentHash: id, message: id.optional(), operations: portraitOperations }),
  batchDigest: z.string().regex(/^[a-f0-9]{64}$/), canonicalTimelineJson: z.string().min(1),
  backgroundClipId: id, foregroundClipId: id, candidateContentHash: id })
export interface PortraitIntent {
  batchId: string; baseContentHash: string; clipId: string; blurRadiusPixels: number;
  foregroundOffsetXMicros: number; foregroundOffsetYMicros: number; foregroundScaleMicros: number
}

const holdOperations = z.custom<[SemanticStep, ...SemanticStep[]]>(value => Array.isArray(value)
  && value.length > 0 && value.every(step => step && holdSteps.has(step.definitionId) && step.parameters))
const holdSteps = new Set(['timeline.move', 'timeline.delete', 'timeline.trim', 'timeline.media-clip.add',
  'timeline.temporal.freeze', 'timeline.clip.transform.set', 'audio.mute.set', 'audio.gain.set', 'audio.balance.set'])
const holdPlan = z.object({
  batch: z.object({ batchId: id, baseRevisionId: id, baseContentHash: id, message: id.optional(), operations: holdOperations }),
  batchDigest: z.string().regex(/^[a-f0-9]{64}$/), candidateContentHash: id, canonicalTimelineJson: z.string().min(1),
  sourcePosition: z.string().regex(/^\d+(?:\/[1-9]\d*)?$/), nativePts: z.string().regex(/^-?\d+$/), timeBase: id,
  png: z.string().min(12).max(5_600_000).pipe(z.base64()), holdClipId: id, resumeClipId: id.nullable(),
})
export interface HoldIntent {
  batchId: string; baseContentHash: string; trackId: string; clipId: string; at: string; duration: string
}
const revealSettings = z.object({ duration: z.string().regex(/^[0-9]+(?:\/[1-9][0-9]*)?$/),
  featherWidthMicros: z.number().int().min(0).max(500_000), endScaleMicros: z.number().int().min(1_000_000).max(1_250_000),
  endOffsetXMicros: z.number().int().min(-250_000).max(250_000), endOffsetYMicros: z.number().int().min(-250_000).max(250_000) })
export type RevealSettings = z.infer<typeof revealSettings>
const revealPreset = z.object({ id, label: id, defaults: revealSettings })
export type RevealPreset = z.infer<typeof revealPreset>
const revealSequence = ['timeline.transition.cross-dissolve.create', 'timeline.clip.mask.set',
  'timeline.clip.position.keyframes.set', 'timeline.clip.scale.keyframes.set']
const revealOperations = z.custom<[SemanticStep, ...SemanticStep[]]>(value => Array.isArray(value)
  && value.length === revealSequence.length && value.every((step, index) => step?.definitionId === revealSequence[index]
    && step.version === '1.0' && step.parameters && typeof step.parameters === 'object'))
const revealPlan = z.object({ presetId: id, settings: revealSettings,
  batch: z.object({ batchId: id, baseRevisionId: id, baseContentHash: id, message: id.optional(), operations: revealOperations }),
  batchDigest: z.string().regex(/^[a-f0-9]{64}$/), canonicalTimelineJson: z.string().min(1), candidateContentHash: id })
export interface RevealIntent {
  presetId: string; baseContentHash: string; batchId: string; outgoingClipId: string; incomingClipId: string;
  settings?: Partial<RevealSettings>
}

export const FormalRenderAPI = {
  async listSubtitleFonts(tenant: string, project: string, signal?: AbortSignal) {
    return fontCatalog.parse(await request(c => versionlessApi.get(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/subtitle-fonts`, c), signal))
  },
  async listSubtitleDecorations(tenant: string, project: string, signal?: AbortSignal) {
    return subtitleDecorationCatalog.parse(await request(c => versionlessApi.get(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/subtitle-decorations`, c), signal))
  },
  async subtitleDecorationRaster(tenant: string, project: string, assetId: string, destinationWidth: number, signal?: AbortSignal) {
    return request(c => versionlessApi.get<Blob>(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/subtitle-decorations/${part(assetId)}/raster`,
      { ...c, params: { destinationWidth }, responseType: 'blob', headers: { Accept: 'image/png' } }), signal)
  },
  async subtitleLayout(tenant: string, project: string,
      body: { text: string; width: number; fontSize: number; fontProfile: string; fontRuns?: { start: number; end: number; fontProfile: string }[]; destinationWidth: number; selection?: { start: number; end: number }; paintSelected?: boolean }, signal?: AbortSignal) {
    return request(c => versionlessApi.post<Blob>(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/subtitle-layout`,
      body, { ...c, responseType: 'blob', headers: { Accept: 'image/png' } }), signal)
  },
  async createEditingBranch(project: string, body: { refId: string; sourceRevisionId: string; commandId: string }, signal?: AbortSignal) {
    const schema = z.object({ refId: id, sourceRevisionId: id, replayed: z.boolean() })
    const accepted = schema.parse(await request(c => versionlessApi.post(
      `/render/projects/${part(project)}/timeline/branches`, body, c), signal))
    if (accepted.refId !== body.refId || accepted.sourceRevisionId !== body.sourceRevisionId) {
      throw new Error('BRANCH_CREATE_SCOPE_MISMATCH')
    }
    return accepted
  },
  async feasibility(project: string, revision: string, contentHash: string, extent: RenderIntent['extent'], profile?: string) {
    const path = `/render/projects/${part(project)}/revisions/${part(revision)}/feasibility`
    return z.object({ feasible: z.boolean(), reason: id, detail: z.string().nullish() })
      .parse(await request(c => versionlessApi.post(path, { contentHash, extent, ...(profile ? { profile } : {}) }, c)))
  },
  async outputRasters(project: string, signal?: AbortSignal) {
    const path = `/render/projects/${part(project)}/output-rasters`
    return RasterProfile.array().parse(await request(c => versionlessApi.get(path, c), signal))
  },
  async initializeTimeline(tenant: string, project: string, commandId: string) {
    return request(c => versionlessApi.post(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/initialize`,
      { trackId: 'track-1', commandId }, c))
  },
  async addTrack(tenant: string, project: string, command: {
    baseRevisionId: string; baseContentHash: string; trackType: 'VIDEO' | 'AUDIO'; trackId: string; commandId: string
  }) {
    return request(c => versionlessApi.post(
      `/tenants/${part(tenant)}/projects/${part(project)}/timeline-operations/tracks`, command, c))
  },
  async head(project: string, signal?: AbortSignal) {
    const result = Head.parse(await request(c => versionlessApi.get(`/timeline-git/products/${part(project)}/revisions/current`, c), signal))
    if (result.revision.productId !== project || result.revisionId !== result.revision.revisionId) throw new Error('REVISION_SCOPE_MISMATCH')
    return { projectId: project, revisionId: result.revisionId, contentHash: result.revision.semanticContext.timelineContentDigest }
  },
  async revision(project: string, revision: string, signal?: AbortSignal) {
    const result = Revision.parse(await request(c => versionlessApi.get(`/timeline-git/products/${part(project)}/revisions/${part(revision)}`, c), signal))
    if (result.productId !== project || result.revisionId !== revision) throw new Error('REVISION_SCOPE_MISMATCH')
    return { projectId: project, revisionId: revision, contentHash: result.timelineContentHash }
  },
  async snapshot(project: string, revision: string, signal?: AbortSignal) {
    const schema = z.object({ revisionId: id, canonicalTimelineJson: z.string(), schemaVersion: z.string() })
    const snapshot = schema.parse(await request(c => versionlessApi.get(`/render/projects/${part(project)}/timeline/revisions/${part(revision)}/snapshot`, c), signal))
    if (snapshot.revisionId !== revision) throw new Error('REVISION_SCOPE_MISMATCH')
    return snapshot
  },
  async transitionCompositionRecipes(project: string, signal: AbortSignal) {
    return z.array(revealPreset).min(1).max(16).parse(await request(config => versionlessApi.get(
      `/render/projects/${part(project)}/timeline/transition-composition-recipes`, config), signal))
  },
  async planTransitionComposition(project: string, revision: string, intent: RevealIntent, signal: AbortSignal) {
    const plan = revealPlan.parse(await request(config => versionlessApi.post(
      `/render/projects/${part(project)}/timeline/revisions/${part(revision)}/transition-composition-plan`,
      intent, config), signal))
    const [cut, mask, position, scale] = plan.batch.operations
    const target = (step: SemanticStep) => 'target' in step && step.target && 'clipId' in step.target ? step.target.clipId : undefined
    if (plan.batch.baseRevisionId !== revision || plan.batch.baseContentHash !== intent.baseContentHash
        || plan.batch.batchId !== intent.batchId || plan.presetId !== intent.presetId
        || cut.definitionId !== 'timeline.transition.cross-dissolve.create' || cut.parameters.incomingClipId !== intent.incomingClipId
        || target(cut) !== intent.outgoingClipId || [mask, position, scale].some(step => target(step) !== intent.incomingClipId)) {
      throw new Error('Reveal plan does not match this saved cut, preset and revision.')
    }
    return plan
  },
  async planHold(project: string, revision: string, intent: HoldIntent, signal: AbortSignal) {
    const plan = holdPlan.parse(await request(config => versionlessApi.post(
      `/render/projects/${part(project)}/timeline/revisions/${part(revision)}/temporal-hold-plan`, intent, config), signal))
    if (plan.batch.baseRevisionId !== revision || plan.batch.baseContentHash !== intent.baseContentHash
        || plan.batch.batchId !== intent.batchId) throw new Error('Hold preview does not match this draft and revision.')
    return plan
  },
  async planPortrait(project: string, revision: string, intent: PortraitIntent, signal: AbortSignal) {
    const plan = portraitPlan.parse(await request(config => versionlessApi.post(
      `/render/projects/${part(project)}/timeline/revisions/${part(revision)}/portrait-composition-plan`,
      { recipe: portraitRecipe, ...intent }, config), signal))
    if (plan.batch.baseRevisionId !== revision || plan.batch.baseContentHash !== intent.baseContentHash
        || plan.batch.batchId !== intent.batchId || plan.backgroundClipId !== intent.clipId
        || plan.foregroundClipId === intent.clipId) {
      throw new Error('Portrait plan does not match this selection and saved revision.')
    }
    return plan
  },
  async applyOperation(tenant: string, project: string, command: ClipEdit, signal?: AbortSignal) {
    return this.applyBatch(tenant, project, clipBatch(command), command.baseRevisionId, signal)
  },
  async applyConfirmedClip(tenant: string, project: string, command: ClipEdit, digest: string, signal?: AbortSignal) {
    return this.commitBatch(tenant, project, clipBatch(command), command.baseRevisionId, digest, signal)
  },
  async applyVideoTransform(tenant: string, project: string, command: VideoTransformCommand, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Video transform',
      operations: [{ definitionId: 'timeline.clip.transform.set',
        target: { clipId: command.clipId }, parameters: command.parameters }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },
  async sourceDisplayAspect(tenant: string, project: string, artifactId: string, contentDigest: string,
    streamId: string, signal?: AbortSignal): Promise<CompositionAspectRatio> {
    const path = `/tenants/${part(tenant)}/projects/${part(project)}/source-media/${part(artifactId)}/display-aspect`
    return decodeCompositionAspect(await request(config => versionlessApi.get(path, {
      ...config, params: { contentDigest, streamId },
    }), signal))
  },

  async setCompositionAspect(tenant: string, project: string, command: {
    baseRevisionId: string; baseContentHash: string; commandId: string;
    aspectRatio: CompositionAspectRatio
    input?: { artifactId: string; contentDigest: string; streamId: string }
  }, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Set composition aspect ratio',
      operations: [{ definitionId: 'timeline.composition.aspect.set', ...(command.input && { input: command.input }),
        parameters: { aspectRatio: command.aspectRatio } }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },

  async applyVideoEffect(tenant: string, project: string, command: VideoEffectCommand, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Video effect',
      operations: [{ definitionId: 'timeline.clip.effect.set',
        target: { clipId: command.clipId }, parameters: {
          brightness: command.brightness, contrast: command.contrast, saturation: command.saturation,
          grayscale: command.grayscale, fadeInSeconds: command.fadeInSeconds,
          fadeOutSeconds: command.fadeOutSeconds, blurRadiusPixels: command.blurRadiusPixels, enabled: command.enabled } }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },

  async removeVideoEffect(tenant: string, project: string, command: Omit<VideoEffectCommand,
      'brightness' | 'contrast' | 'saturation' | 'grayscale' | 'fadeInSeconds' | 'fadeOutSeconds' | 'enabled'>, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Remove video effect',
      operations: [{ definitionId: 'timeline.clip.effect.remove', target: { clipId: command.clipId } }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },

  async createTransition(tenant: string, project: string, command: Required<TransitionCommand>, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Cross dissolve',
      operations: [{ definitionId: 'timeline.transition.cross-dissolve.create',
        target: { clipId: command.outgoingClipId }, parameters: {
          transitionId: command.transitionId, incomingClipId: command.incomingClipId,
          duration: command.duration } }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },

  async deleteTransition(tenant: string, project: string, command: TransitionCommand, signal?: AbortSignal) {
    const body: SemanticBatch = { batchId: command.commandId, baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash, message: 'Delete cross dissolve',
      operations: [{ definitionId: 'timeline.transition.cross-dissolve.delete',
        target: { transitionId: command.transitionId } }] }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },

  async applyBatch(tenant: string, project: string, body: SemanticBatch, fallbackRevision: string, signal?: AbortSignal) {
    const preview = await this.previewBatch(tenant, project, body, signal)
    return this.commitBatch(tenant, project, body, fallbackRevision, preview.batchDigest, signal)
  },
  async previewBatch(tenant: string, project: string, body: SemanticBatch, signal?: AbortSignal) {
    return planSchema.parse(await request(c => versionlessApi.post(`${batchEndpoint(tenant, project)}/preview`, body, c), signal))
  },
  async previewRestore(tenant: string, project: string, body: SemanticBatch, signal?: AbortSignal) {
    const schema = planSchema.extend({ batchId: id, baseRevisionId: id, baseContentHash: id,
      finalCandidateHash: id, noOp: z.boolean() })
    const result = schema.parse(await request(c => versionlessApi.post(`${batchEndpoint(tenant, project)}/preview`, body, c), signal))
    if (result.batchId !== body.batchId || result.baseRevisionId !== body.baseRevisionId
        || result.baseContentHash !== body.baseContentHash) throw new Error('RESTORE_PREVIEW_SCOPE_MISMATCH')
    return result
  },
  async commitBatch(tenant: string, project: string, body: SemanticBatch, fallbackRevision: string, digest: string, signal?: AbortSignal, expectedCandidate?: string) {
    const endpoint = batchEndpoint(tenant, project)
    const value = z.object({ status: z.enum(['APPLIED', 'NO_OP']), newRevisionId: id.nullable().optional(), newContentHash: id,
      targetRefId: id.optional(), baseRevisionId: id.optional(), batchId: id.optional(), batchDigest: id.optional(), parentRevisionId: id.optional() })
      .parse(await request(c => versionlessApi.post(
        `${endpoint}/apply`, body, { ...c, headers: { 'If-Match': `"${digest}"` } }), signal))
    if (expectedCandidate && (value.status !== 'APPLIED' || !value.newRevisionId ||
        value.newRevisionId === body.baseRevisionId || value.parentRevisionId !== body.baseRevisionId ||
        value.newContentHash !== expectedCandidate || value.batchDigest !== digest ||
        value.batchId !== body.batchId || value.baseRevisionId !== body.baseRevisionId ||
        value.targetRefId !== (body.refId ?? 'main'))) throw new Error('BATCH_RECEIPT_SCOPE_MISMATCH')
    if (body.refId && (value.targetRefId !== body.refId || value.baseRevisionId !== body.baseRevisionId || value.batchId !== body.batchId)) {
      throw new Error('BATCH_RECEIPT_SCOPE_MISMATCH')
    }
    return { revisionId: value.newRevisionId ?? fallbackRevision, contentHash: value.newContentHash }
  },

  async applyAudioMix(tenant: string, project: string, command: AudioMixCommand, signal?: AbortSignal) {
    const body: SemanticBatch = {
      batchId: command.commandId,
      baseRevisionId: command.baseRevisionId,
      baseContentHash: command.baseContentHash,
      message: 'Audio gain, mute and pan',
      operations: [
        { definitionId: 'audio.gain.set', target: { clipId: command.clipId, audioTrackId: command.trackId }, parameters: { linear: command.gain } },
        { definitionId: 'audio.mute.set', target: { clipId: command.clipId, audioTrackId: command.trackId }, parameters: { muted: command.mute } },
        { definitionId: 'audio.balance.set', target: { clipId: command.clipId, audioTrackId: command.trackId }, parameters: { value: command.pan } },
      ],
    }
    return this.applyBatch(tenant, project, body, command.baseRevisionId, signal)
  },
  async previewOperation(tenant: string, project: string, command: ClipEdit, signal?: AbortSignal) {
    return this.previewBatch(tenant, project, clipBatch(command), signal)
  },
  async submit(intent: RenderIntent, key: string, signal?: AbortSignal) {
    return Submission.parse(await request(c => versionlessApi.post('/render-jobs', intent, { ...c, headers: { 'Idempotency-Key': key } }), signal))
  },
  async incremental(intent: IncrementalIntent, key: string, signal?: AbortSignal) {
    return Submission.parse(await request(c => versionlessApi.post('/incremental-render/plans', intent, { ...c, headers: { 'Idempotency-Key': key } }), signal))
  },
  async result(tenant: string, project: string, job: string, signal?: AbortSignal) {
    const value = Result.parse(await request(c => versionlessApi.get(jobPath(tenant, project, job) + '/result', c), signal))
    if (value.renderJobId !== job) throw new Error('JOB_SCOPE_MISMATCH')
    return value
  },
  async lifecycle(tenant: string, project: string, job: string, signal?: AbortSignal) {
    const value = Lifecycle.parse(await request(c => versionlessApi.get(jobPath(tenant, project, job) + '/lifecycle', c), signal))
    if (value.projectId !== project || value.renderJobId !== job) throw new Error('JOB_SCOPE_MISMATCH')
    return value
  },
  async cancel(tenant: string, project: string, job: string, signal?: AbortSignal) {
    return request(c => versionlessApi.post(jobPath(tenant, project, job) + '/cancel', {}, c), signal)
  },
  async download(tenant: string, project: string, job: string, artifact: string, signal?: AbortSignal): Promise<Blob> {
    return request(c => versionlessApi.get<Blob>(jobPath(tenant, project, job) + `/artifacts/${part(artifact)}/content`, { ...c, responseType: 'blob' }), signal)
  },
}
