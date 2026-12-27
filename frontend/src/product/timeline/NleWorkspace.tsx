import { useRouter } from '@tanstack/react-router'
import { selectsCopy } from '../../localization/selectsCopy'
import type { SelectionScope } from './DialogueSelects'
import { DialogueRange, type RangeDraft } from './SubtitleEdit'
import type { PictureDraft } from './picture-channels'
import { SpatialTransformEdit, type SpatialDraft } from './SpatialTransformEdit'
import { pushOffsetsAt } from './timeline-preview'
import { PictureLayerEdit, type LayerDraft } from './PictureLayerEdit'
import { SourceMaskEdit } from './SourceMaskEdit'
import { useQuery } from '@tanstack/react-query'
import { loadVideoTransitionCatalog } from '../../api/app/operation.gateway'
import { DEFAULT_COMPOSITION_ASPECT, type CompositionAspectRatio } from '../../contracts/app/composition-aspect'
import { ShotRenditionEdit } from './ShotRenditionEdit'
import { ReplaceVoiceoverEdit } from './ReplaceVoiceoverEdit'
import { useLayoutEffect, useEffect, useId, useMemo, useReducer, useRef, useState, type ChangeEvent } from 'react'
import { operationGateway as defaultOperationGateway } from '../../api/app/operation.gateway'
import { listEditingBranches, readEditingBranch, timelineQueryGateway as defaultTimelineQueryGateway } from '../../api/app/timeline-query.gateway'
import { Button, EmptyState, Input, Panel, PropertyRow, Skeleton, Status } from '../../components/design-system'
import { useProjectContext } from '../../foundation/projectContext'
import { PageHeading, ProjectFrame } from '../../surfaces/FoundationPages'
import { initialTimelineEditorState, timelineEditorReducer } from './editor-state'
import type {
  AddMediaClipCommandDraft,
  CanonicalHeadReference,
  EditorCommandAccess,
  GatewayFailure,
  GatewayResult,
  OperationGateway,
  RevisionDetail,
  RevisionListEntry,
  TimelineQueryGateway,
} from './gateways'
import { SemanticDiff } from './SemanticDiff'
import { SourceBrowser } from './SourceBrowser'
import { MultiClipMove } from './MultiClipMove'
import { MatchCutEdit } from './MatchCutEdit'
import { previewRaster } from './composition-raster'
import { DissolveEdit, type CopiedVideoTransition, type TransitionCutSelection } from './DissolveEdit'
import { ClipKeyframeInspector } from './ClipKeyframeInspector'
import { keyframeChangeSummary, type KeyProperty } from './clip-keyframes'
import { SubtitleEdit } from './SubtitleEdit'
import type { SubtitleCue } from './subtitle-cues'
import { AudioFadeEdit, GainEdit } from './AudioAutomationEdit'
import { subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { ConstantRateEdit, type RateConflict } from './ConstantRateEdit'
import { TemporalHoldEdit } from './TemporalHoldEdit'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { SourceRangeEdit } from './SourceRangeEdit'
import { ClipClipboard } from './ClipClipboard'
import { ClipEditor } from './ClipEditor'
import { FormalRenderAPI } from '../../api/formal-render'
import { projectSnapshotJson, sharedTransitionCuts, timelineEnd, type ProjectedTrack } from './timeline-projection'
import { add, compare, formatRational, parseRational, toSeconds, ZERO, type Rational } from './trim'
import type { TransitionDurationEdit } from './TransitionDurationHandle'
import { NleRenderPanel } from './NleRenderPanel'
import { TimelineMediaPreview, type PreviewTransport } from './TimelineMediaPreview'
import { StillPhotoFraming } from './StillPhotoFraming'
import { PortraitCompositionEdit } from './PortraitCompositionEdit'
import { TransitionCompositionEdit } from './TransitionCompositionEdit'
import { ConfirmedClipEdit } from './ConfirmedClipEdit'
import { photoPlacement, type FramingMotion } from './still-photo-framing'
import { RevisionComparison, frameCommentFromHash, readRevisionComparison, saveRevisionComparison } from './RevisionComparison'
import { timelineCommentSource, type SavedFrameComment } from '../timeline-review/api'
import { CutSuggestionReview } from './CutSuggestionReview'
import { IntraClipCutReview } from './IntraClipCutReview'
import { RoughCutSourcePreflight } from './RoughCutSourcePreflight'
import { UseInspector } from '../storyboard/UseInspector'
import { CreativeProposalPanel } from './CreativeProposalPanel'
import { CreativeRecipePanel } from './CreativeRecipePanel'
import { EditorialTemplatePanel } from './EditorialTemplatePanel'
import { EditSuggestionBatch } from './EditSuggestionBatch'
import { useEditSuggestionDraft } from './edit-suggestion-batch'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { locateCutSuggestion, suggestionPinIssue, type LocatedCutSuggestion } from './cut-suggestions'
import { RestoreRevisionControl, TimelineCandidates } from './RestoreRevisionControl'
import { RevisionEditReceiptDetails, receiptUndoSource } from './RevisionEditReceiptDetails'
import { useTrimHistory } from './useTrimHistory'
import { CreateEditingBranch } from './CreateEditingBranch'
import { ArticleStudio } from '../articles/ArticleStudio'
import { articleCopy } from '../../localization/articleCopy'
import { useTranslation } from '../../localization'
import {
  ADD_MEDIA_CLIP_DEFINITION,
  ADD_MEDIA_CLIP_PRESENTATION_VERSION,
  ADD_MEDIA_CLIP_PREVIEW_OPERATION,
  applyCommandId,
  artifactId,
  clipId,
  contentHash,
  exactMediaTime,
  mediaAssetId,
  mediaStreamId,
  projectId,
  sourceContentDigest,
  trackId,
} from './types'

interface ManualFields {
  trackId: string
  clipId: string
  mediaAssetId: string
  mediaStreamId: string
  artifactId: string
  contentDigest: string
  sourceStart: string
  sourceEnd: string
  timelineStart: string
  timelineEnd: string
  rateNumerator: string
  rateDenominator: string
  direction: '' | 'FORWARD' | 'REVERSE'
}

const DEFAULT_EDITING_FPS = 24

function readEditingFrameRate(preferenceKey: string): number {
  try {
    const saved = Number(sessionStorage.getItem(preferenceKey))
    if (Number.isSafeInteger(saved) && saved > 0) return saved
  } catch { /* The timeline can still edit when browser preferences are unavailable. */ }
  return DEFAULT_EDITING_FPS
}

const emptyFields: ManualFields = {
  trackId: '', clipId: '', mediaAssetId: '', mediaStreamId: '', artifactId: '', contentDigest: '',
  sourceStart: '', sourceEnd: '', timelineStart: '', timelineEnd: '', rateNumerator: '', rateDenominator: '', direction: '',
}

const fieldLabels: readonly [keyof Omit<ManualFields, 'direction'>, string][] = [
  ['trackId', 'Track ID'], ['clipId', 'Clip ID'], ['mediaAssetId', 'Media Asset ID'],
  ['mediaStreamId', 'Media Stream ID'], ['artifactId', 'Artifact ID'], ['contentDigest', 'Source content digest'],
  ['sourceStart', 'Source start (exact rational)'], ['sourceEnd', 'Source end (exact rational)'],
  ['timelineStart', 'Timeline start (exact rational)'], ['timelineEnd', 'Timeline end (exact rational)'],
  ['rateNumerator', 'Rate numerator'], ['rateDenominator', 'Rate denominator'],
]

function buildDraft(fields: ManualFields, head: CanonicalHeadReference): AddMediaClipCommandDraft {
  return Object.freeze({
    baseRevisionId: head.revisionId,
    baseContentHash: head.contentHash,
    ...clipParameters(fields),
  })
}

function clipParameters(fields: ManualFields) {
  const numerator = Number(fields.rateNumerator)
  const denominator = Number(fields.rateDenominator)
  if (!Number.isSafeInteger(numerator) || numerator <= 0 || !Number.isSafeInteger(denominator) || denominator <= 0) {
    throw new Error('Rate numerator and denominator must be positive safe integers.')
  }
  if (!fields.direction) throw new Error('Playback direction is required.')
  return Object.freeze({
    trackId: trackId(fields.trackId),
    clipId: clipId(fields.clipId),
    mediaAssetId: mediaAssetId(fields.mediaAssetId),
    mediaStreamId: mediaStreamId(fields.mediaStreamId),
    artifactId: artifactId(fields.artifactId),
    contentDigest: sourceContentDigest(fields.contentDigest),
    sourceStart: exactMediaTime(fields.sourceStart),
    sourceEnd: exactMediaTime(fields.sourceEnd),
    timelineStart: exactMediaTime(fields.timelineStart),
    timelineEnd: exactMediaTime(fields.timelineEnd),
    rateNumerator: numerator,
    rateDenominator: denominator,
    direction: fields.direction,
  })
}

export async function loadExplicitRevisionSelection(
  queryGateway: TimelineQueryGateway,
  head: CanonicalHeadReference,
  revisions: readonly RevisionListEntry[],
  selectedId: string,
): Promise<GatewayResult<RevisionDetail>> {
  const selectedRevision = revisions.find(item => item.id === selectedId)
  if (!selectedRevision) {
    return {
      ok: false,
      code: 'VALIDATION',
      message: `Requested revision ${selectedId} is not present in the authoritative history projection.`,
      details: [],
      retryable: false,
    }
  }
  return queryGateway.getRevision(head.projectId, selectedRevision.id)
}

function readbackFailure(code: 'UNAVAILABLE' | 'VALIDATION', message: string): GatewayFailure {
  return { ok: false, code, message, details: [], retryable: code === 'UNAVAILABLE' }
}

function PreviewList({ title, items }: { title: string; items: readonly string[] }) {
  return <><h4>{title}</h4>{items.length ? <ul>{items.map((item, index) => <li key={`${index}-${item}`}>{item}</li>)}</ul> : <p>None.</p>}</>
}

function FrozenDraft({ draft }: { draft: AddMediaClipCommandDraft }) {
  const values: readonly [string, string | number][] = [
    ['Base revision', draft.baseRevisionId],
    ['Base content hash', draft.baseContentHash],
    ['Track ID', draft.trackId],
    ['Clip ID', draft.clipId],
    ['Media Asset ID', draft.mediaAssetId],
    ['Media Stream ID', draft.mediaStreamId],
    ['Artifact ID', draft.artifactId],
    ['Source content digest', draft.contentDigest],
    ['Source start', draft.sourceStart],
    ['Source end', draft.sourceEnd],
    ['Timeline start', draft.timelineStart],
    ['Timeline end', draft.timelineEnd],
    ['Rate numerator', draft.rateNumerator],
    ['Rate denominator', draft.rateDenominator],
    ['Direction', draft.direction],
  ]
  return <section aria-label="Exact frozen submitted draft"><h4>Exact frozen submitted draft</h4>{values.map(([label, value]) => <PropertyRow key={label} label={label}><code>{value}</code></PropertyRow>)}</section>
}

function EditorPhaseNotice({ phase, readbackRetrying, onRetryReadback }: {
  phase: ReturnType<typeof timelineEditorReducer>['phase']
  readbackRetrying: boolean
  onRetryReadback: () => void
}) {
  if (phase.kind === 'StaleBase') return <div className="ff-operation-notice ff-operation-notice--danger" role="alert"><strong>{phase.failure.code}</strong><p>Canonical state was not changed. Reload HEAD and explicitly preview again.</p></div>
  if (phase.kind === 'Conflict') return <div className="ff-operation-notice ff-operation-notice--danger" role="alert"><strong>{phase.failure.code}</strong><p>The confirmed preview is invalid. A new preview is required; apply is not retried.</p></div>
  if (phase.kind === 'Unauthorized') return <div className="ff-operation-notice ff-operation-notice--danger" role="alert"><strong>{phase.failure.code}</strong><p>{phase.failure.message} Canonical state was not changed.</p></div>
  if (phase.kind === 'AppliedRevision') return <>
    <div className="ff-operation-notice ff-operation-notice--success" role="status"><strong>{phase.accepted.status}</strong><p>{phase.accepted.status === 'APPLIED' ? `Server accepted revision ${phase.accepted.newRevisionId}.` : 'Server accepted a semantic no-op; HEAD remains unchanged.'}</p></div>
    {phase.readback === 'PENDING' ? <div className="ff-operation-notice" role="status"><strong>READBACK</strong><p>Refreshing authoritative HEAD and revision history…</p></div> : null}
    {typeof phase.readback === 'object' ? <div className="ff-operation-notice ff-operation-notice--danger" role="status"><strong>{phase.readback.code}</strong><p>{phase.readback.message}</p><Button disabled={readbackRetrying} onClick={onRetryReadback}>{readbackRetrying ? 'Retrying authoritative readback…' : 'Retry authoritative readback'}</Button></div> : null}
  </>
  if (phase.kind === 'Unavailable') return <div className="ff-operation-notice" role="status"><strong>UNAVAILABLE</strong><p>{phase.reason}</p></div>
  return <Status label={phase.kind} tone={phase.kind.startsWith('Pending') ? 'warning' : 'info'} />
}

export function NlePage() {
  return <ProjectFrame surfaceId="nle"><EditingBranchWorkspace /></ProjectFrame>
}

type EditorNavigateEvent = Event & {
  canIntercept: boolean
  signal?: AbortSignal
  destination: { url: string; sameDocument?: boolean }
  navigationType: 'push' | 'replace' | 'reload' | 'traverse'
}

function EditingBranchWorkspace() {
  const copy = articleCopy[useTranslation().locale.startsWith('zh') ? 'zh' : 'en']
  const project = useProjectContext()
  if (project.status === 'LOADING') return <p role="status">Verifying project access…</p>
  if (project.status !== 'RESOLVED' || !project.tenantId) {
    return <p role="alert">Editor unavailable for this project.</p>
  }
  const article = new URLSearchParams(window.location.search).get('work') === 'article'
  const key = JSON.stringify([project.tenantId, project.projectId])
  return <>
    <nav><a href={article ? '?work=video' : '?work=article'}>{article ? copy.video : copy.articles}</a></nav>
    {article ? <ArticleStudio key={key} tenant={project.tenantId} project={project.projectId} />
      : <ProjectEditingBranches key={key} />}
  </>
}

type BranchView = Extract<Awaited<ReturnType<typeof readEditingBranch>>, { ok: true }>
function ProjectEditingBranches() {
  const [snapshot, setSnapshot] = useState<BranchView>()
  const [branch, setBranch] = useState(() => new URLSearchParams(window.location.search).get('branch') ?? 'main')
  function switchBranch(next: string, view: BranchView) {
    if (next === branch) return
    const url = new URL(window.location.href)
    if (next === 'main') url.searchParams.delete('branch')
    else url.searchParams.set('branch', next)
    window.history.replaceState(window.history.state, '', url)
    setSnapshot(view)
    setBranch(next)
  }
  return <NleWorkspace key={branch} editingBranch={branch} snapshot={snapshot} onSwitchBranch={switchBranch} />
}

export function NleWorkspace({
  queryGateway = defaultTimelineQueryGateway,
  commandGateway = defaultOperationGateway,
  editingBranch = "main", onSwitchBranch, snapshot,
}: {
  queryGateway?: TimelineQueryGateway
  commandGateway?: OperationGateway
  editingBranch?: string
  snapshot?: BranchView
  onSwitchBranch?: (refId: string, view: BranchView) => void
}) {
  const { t, locale } = useTranslation()
  const router = useRouter({ warn: false })
  const project = useProjectContext()
  const [branches, setBranches] = useState<string[]>([])
  const [branchListError, setBranchListError] = useState(false)
  const proposalExit = useRef<import('./CreativeProposalPanel').ProposalExit | null>(null)
  const switchDecision = useRef(proposalExit.current)
  const switching = useRef<AbortController | null>(null)
  const [preparingBranch, setPreparingBranch] = useState(false)
  const [pictureDirty,setPictureDirty] = useState(false)
  const [subtitleDirty, setSubtitleDirty] = useState(false)
  const [voiceoverDirty, setVoiceoverDirty] = useState(false)
  const [switchTarget, setSwitchTarget] = useState<string | null>(null)
  const [createdBranch, setCreatedBranch] = useState<string | null>(null)
  const [clipDraft, setClipDraft] = useState(false)
  const [clipWriteLocked, setClipWriteLocked] = useState(false)
  const [restoreDraft, setRestoreDraft] = useState(false)
  const defaultBranch = editingBranch === 'main'
  const transitionCatalog = useQuery({
    queryKey: ['video-transition-catalog', project.workspaceId, project.tenantId, project.projectId],
    queryFn: ({ signal }) => loadVideoTransitionCatalog(project.tenantId!, project.projectId, signal),
    enabled: defaultBranch && !!project.tenantId,
    staleTime: Infinity,
  })
  const reviewKey = JSON.stringify(['revision-comparison', project.tenantId, project.projectId])
  const [reviewing, setReviewing] = useState(() => !!onSwitchBranch && readRevisionComparison(reviewKey).open)
  const [linkHash, setLinkHash] = useState(() => window.location.hash)
  const [linkedComment, setLinkedComment] = useState<SavedFrameComment | null>(null)
  const [linkMessage, setLinkMessage] = useState('')
  const hasEditorRoute = !!onSwitchBranch
  const checkTraversal = useRef<((event: EditorNavigateEvent) => void) | null>(null)

  useEffect(() => {
    if (!hasEditorRoute) return
    const onLocation = () => setLinkHash(window.location.hash)
    const navigation = (window as Window & { navigation?: EventTarget }).navigation
    const onNavigate = (raw: Event) => {
      const event = raw as EditorNavigateEvent
      if (!event.canIntercept || !event.cancelable) return
      if (event.navigationType === 'traverse' && event.destination.sameDocument) {
        checkTraversal.current?.(event)
        return
      }
      if (event.navigationType !== 'push' && event.navigationType !== 'replace') return
      const current = new URL(window.location.href)
      const target = new URL(event.destination.url)
      if (target.origin !== current.origin || target.pathname !== current.pathname || target.search === current.search
        || frameCommentFromHash(target.hash) === null) return
      // Keep the recipient's branch selector when an in-page link would change the query.
      event.preventDefault()
      current.hash = target.hash
      queueMicrotask(() => event.navigationType === 'replace' ? window.location.replace(current) : window.location.assign(current))
    }
    navigation?.addEventListener('navigate', onNavigate)
    window.addEventListener('hashchange', onLocation)
    window.addEventListener('popstate', onLocation)
    onLocation()
    return () => {
      navigation?.removeEventListener('navigate', onNavigate)
      window.removeEventListener('hashchange', onLocation)
      window.removeEventListener('popstate', onLocation)
    }
  }, [hasEditorRoute])

  useEffect(() => {
    if (!hasEditorRoute) return
    const id = frameCommentFromHash(linkHash)
    setLinkMessage('')
    if (id === null) {
      setLinkedComment(null)
      return
    }
    const unavailable = 'The linked frame comment is unavailable in this project.'
    if (!id) {
      setLinkMessage(unavailable)
      return
    }
    const controller = new AbortController()
    const current = () => !controller.signal.aborted && window.location.hash === linkHash
    void timelineCommentSource.readFrame(project.projectId, id, controller.signal).then(comment => {
      if (!current()) return
      setLinkedComment(comment)
      setReviewing(true)
    }, () => { if (current()) setLinkMessage(unavailable) })
    return () => controller.abort()
  }, [hasEditorRoute, project.projectId, project.tenantId, linkHash])

  function closeReview() {
    if (frameCommentFromHash(window.location.hash) !== null) {
      const url = new URL(window.location.href)
      url.hash = ''
      window.history.replaceState(window.history.state, '', url)
      setLinkHash('')
    }
    setLinkedComment(null)
    setReviewing(false)
  }

  useEffect(() => {
    if (!onSwitchBranch) return
    const abort = new AbortController()
    void listEditingBranches(projectId(project.projectId), abort.signal).then(
      value => { if (!abort.signal.aborted) setBranches(value) },
      () => { if (!abort.signal.aborted) setBranchListError(true) },
    )
    return () => abort.abort()
  }, [project.projectId, project.tenantId])

  const initialView = useRef(snapshot)
  async function readAuthority(requestedProject: CanonicalHeadReference['projectId'], initial = false) {
    if (!onSwitchBranch) {
      return Promise.all([queryGateway.getHead(requestedProject), queryGateway.listRevisions(requestedProject)] as const)
    }
    const seed = initial && initialView.current
    const view = seed && seed.value.head.projectId === requestedProject ? seed : await readEditingBranch(requestedProject, editingBranch)
    if (!view.ok) return [view, view] as const
    return [{ ok: true, value: view.value.head }, { ok: true, value: view.value.history }] as const
  }

  const [state, dispatch] = useReducer(timelineEditorReducer, initialTimelineEditorState)
  const [fields, setFields] = useState<ManualFields>(emptyFields)
  const [photoSource, setPhotoSource] = useState<{ tenant: string | null; project: string; artifact: string; stream: string; digest: string; aspect: string } | null>(null)
  const fitPhoto = photoSource && photoSource.tenant === project.tenantId && photoSource.project === project.projectId
    && photoSource.artifact === fields.artifactId && photoSource.stream === fields.mediaStreamId
    && photoSource.digest === fields.contentDigest && photoSource
  const [loading, setLoading] = useState(true)
  const [portraitPreview, setPortraitPreview] = useState<{ revisionId: string; canonicalTimelineJson: string } | null>(null)
  const [recipePreview, setRecipePreview] = useState<{ revisionId: string; canonicalTimelineJson: string; kind: 'recipe' } | null>(null)
  const [revealPreview, setRevealPreview] = useState<{ revisionId: string; canonicalTimelineJson: string; kind: "reveal" } | null>(null)
  const [holdPreview, setHoldPreview] = useState<{ revisionId: string; canonicalTimelineJson: string; kind: "hold" } | null>(null)
  const [rateConflict, setRateConflict] = useState<RateConflict | null>(null)
  const [editorSession, setEditorSession] = useState(0)
  useEffect(() => subscribeOidcSessionRetirement(() => {
    setRateConflict(null)
    setEditorSession(previous => previous + 1)
  }), [])
  const [ratePreview, setRatePreview] = useState<{ revisionId: string; canonicalTimelineJson: string; kind: "rate" } | null>(null)
  type EditorCommand = 'picture update' | 'dialogue range' | 'shared proposal' | 'creative recipe' | 'spatial transform' | 'freeze frame' | 'constant rate' | 'trim' | 'create' | 'restore' | 'trim-history' | 'paste' | 'roll' | 'slip' | 'slide' | 'keyframes' | 'photo framing' | 'photo placement' | 'match cut' | 'picture layer' | 'source mask' | 'gain' | 'audio fades' | 'subtitle' | 'dissolve' | 'audio crossfade' | 'replace voiceover' | 'shot rendition' | 'multi-move' | 'detected split' | 'suggestion batch' | 'editorial template' | 'portrait composition' | 'animated reveal'
  const issuedCommand = useRef<EditorCommand | null>(null)
  const [commandOwner, setCommandOwner] = useState<EditorCommand | null>(null)
  const [selectionPending, setSelectionPending] = useState(false)
  const selectionPendingRef = useRef(false)

  function markSelectionPending(pending: boolean) {
    selectionPendingRef.current = pending
    setSelectionPending(pending)
  }

  function commandAccess(command: EditorCommand): EditorCommandAccess {
    const canStart = () => mounted.current && !selectionPendingRef.current && !applyInFlight.current
      && (issuedCommand.current === null || issuedCommand.current === command)
    return {
      blocked: selectionPending || (commandOwner !== null && commandOwner !== command),
      canStart,
      claim: () => {
        if (!canStart()) return false
        issuedCommand.current = command
        setCommandOwner(command)
        return true
      },
      release: () => {
        if (issuedCommand.current !== command) return
        issuedCommand.current = null
        if (mounted.current) setCommandOwner(null)
      },
    }
  }

  const [restoreMessage, setRestoreMessage] = useState('')
  const [queryMessage, setQueryMessage] = useState<string | null>(null)
  const [formError, setFormError] = useState<string | null>(null)
  const [confirmed, setConfirmed] = useState(false)
  const [readbackRetrying, setReadbackRetrying] = useState(false)
  const [applyOwnershipRelease, setApplyOwnershipRelease] = useState(0)
  const [aspectRatio, setAspectRatio] = useState<CompositionAspectRatio>(DEFAULT_COMPOSITION_ASPECT)
  const [projectionError, setProjectionError] = useState<string | null>(null)
  const [subtitleDenied, setSubtitleDenied] = useState(false)
  const [projectionReload, setProjectionReload] = useState(0)
  const requestedProjection = state.server.head && state.server.head.projectId === project.projectId
    ? JSON.stringify([project.workspaceId, project.tenantId, project.projectId, editingBranch,
        state.server.head.revisionId, state.server.head.contentHash, projectionReload]) : null
  const [savedProjection, setSavedProjection] = useState<{
    identity: string
    timeline: ReturnType<typeof projectSnapshotJson>
  } | null>(null)
  const loadedProjection = savedProjection?.identity ?? null
  const [snapshotVerification, setSnapshotVerification] = useState<{ identity: string; matches: boolean } | null>(null)
  // The ordinary timeline projection has other consumers. Only a verified load can feed suggestion actions.
  const verifiedSuggestionProjection = !loading && savedProjection && loadedProjection === requestedProjection
    && snapshotVerification?.identity === requestedProjection && snapshotVerification.matches ? savedProjection : null
  const suggestionSnapshotRejected = snapshotVerification?.identity === requestedProjection && !snapshotVerification?.matches
  const [audioCrossfadePlan, setAudioCrossfadePlan] = useState<SemanticBatch | null>(null)
  const [dissolvePlan, setDissolvePlan] = useState<SemanticBatch | null>(null)
  const [transitions, setTransitions] = useState<readonly import('./timeline-projection').ProjectedTransition[]>([])
  const [layerDraft,setLayerDraft] = useState<LayerDraft|null>(null)
  const [pictureDraft,setPictureDraft] = useState<PictureDraft | null>(null)
  const [keyframePlan, setKeyframePlan] = useState<SemanticBatch | null>(null)
  const [photoPlan, setPhotoPlan] = useState<SemanticBatch | null>(null)
  const [photoDraft, setPhotoDraft] = useState<FramingMotion | null>(null)
  const [stillSources, setStillSources] = useState<{ tenantId: string; projectId: string; revisionId: string; clips: readonly string[]; pictureSizes?: Readonly<Record<string, [number, number]>>; audioStreamCounts: Readonly<Record<string, number>> } | null>(null)
  const spatialHost = useRef<HTMLDivElement>(null)
  const [spatialDraft, setSpatialDraft] = useState<SpatialDraft | null>(null)
  const framingCanvas = useRef<PreviewTransport>(null)
  const [matchPlan, setMatchPlan] = useState<SemanticBatch | null>(null)
  const [maskPlan, setMaskPlan] = useState<SemanticBatch | null>(null)
  const picturePlan = maskPlan ?? matchPlan ?? photoPlan ?? keyframePlan
  const positionStep = picturePlan?.operations.find(step => step.definitionId === 'timeline.clip.position.keyframes.set')
  const scaleStep = picturePlan?.operations.find(step => step.definitionId === 'timeline.clip.scale.keyframes.set')
  const positionPreview = picturePlan && positionStep && 'clipId' in positionStep.target
    ? { revisionId: picturePlan.baseRevisionId, clipId: positionStep.target.clipId, keys: positionStep.parameters.keys.map(key =>
        ({ ...key, time: parseRational(key.time)! })) } : photoDraft
        ? { revisionId: photoDraft.revisionId, clipId: photoDraft.clipId, keys: photoDraft.position } : null
  const scalePreview = picturePlan && scaleStep && 'clipId' in scaleStep.target
    ? { revisionId: picturePlan.baseRevisionId, clipId: scaleStep.target.clipId, keys: scaleStep.parameters.keys.map(key =>
        ({ ...key, time: parseRational(key.time)! })) } : photoDraft
        ? { revisionId: photoDraft.revisionId, clipId: photoDraft.clipId, keys: photoDraft.scale } : null
  const [gainPlan, setGainPlan] = useState<SemanticBatch | null>(null)
  const gainPreview = useMemo(() => {
    const step = gainPlan?.operations[0]
    return gainPlan && step?.definitionId === 'timeline.clip.gain.keyframes.set' && 'clipId' in step.target
      ? { revisionId: gainPlan.baseRevisionId, clipId: step.target.clipId, keys: step.parameters.keys.map(key =>
          ({ ...key, time: parseRational(key.time)! })) } : null
  }, [gainPlan])
  const [voiceoverPlan, setVoiceoverPlan] = useState<SemanticBatch | null>(null)
  const [fadePlan, setFadePlan] = useState<SemanticBatch | null>(null)
  const fadePreview = useMemo(() => {
    const step = fadePlan?.operations[0]
    if (!fadePlan || step?.definitionId !== 'timeline.clip.audio-fades.set' || !('clipId' in step.target)) return null
    return { revisionId: fadePlan.baseRevisionId, clipId: step.target.clipId,
      fadeIn: parseRational(step.parameters?.fadeIn) ?? undefined,
      fadeOut: parseRational(step.parameters?.fadeOut) ?? undefined }
  }, [fadePlan])
  const keyframeStep = picturePlan?.operations.find(step => step.definitionId === 'timeline.clip.opacity.keyframes.set')
  const opacityPreview = picturePlan && keyframeStep?.definitionId === 'timeline.clip.opacity.keyframes.set' && 'clipId' in keyframeStep.target
    ? { revisionId: picturePlan.baseRevisionId, clipId: keyframeStep.target.clipId, keys: { ...keyframeStep.parameters,
        interiorKeys: keyframeStep.parameters.interiorKeys?.map(k => ({ time: parseRational(k.time)!, value: k.value })),
        firstTime: parseRational(keyframeStep.parameters.firstTime)!, lastTime: parseRational(keyframeStep.parameters.lastTime)! } } : null
  const [subtitles, setSubtitles] = useState<readonly SubtitleCue[]>([])
  const [subtitlePlan, setSubtitlePlan] = useState<SemanticBatch | null>(null)
  const pendingSourceTrack = useRef<{ clipId: string; kind: string } | null>(null)
  const [tracks, setTracks] = useState<readonly ProjectedTrack[]>([])
  useEffect(() => {
    const pending = pendingSourceTrack.current
    const track = pending && tracks.find(t => t.type === pending.kind)
    if (!track || !pending) return
    pendingSourceTrack.current = null
    setFields(current => current.clipId === pending.clipId && !current.trackId ? { ...current, trackId: track.trackId } : current)
  }, [tracks])
  const cutInspectorId = useId()
  const cutScope = JSON.stringify([project.workspaceId, project.tenantId, project.projectId, editingBranch])
  const [transitionCopy, setTransitionCopy] = useState<{ scope: string; recipe: CopiedVideoTransition } | null>(null)
  const [locatedSuggestion, setLocatedSuggestion] = useState<{ scope: string; projection: string; target: LocatedCutSuggestion } | null>(null)
  const suggestionVisit = useRef(0)
  const [cutChoice, setCutChoice] = useState<{ scope: string; key: string } | null>(null)
  const [durationChoice, setDurationChoice] = useState<{ identity: string; duration: Rational } | null>(null)
  const editingRateKey = JSON.stringify(['nle-editing-frame-rate-v1', project.workspaceId, project.tenantId, project.projectId])
  const savedEditingFps = useMemo(() => readEditingFrameRate(editingRateKey), [editingRateKey])
  const [editingRate, setEditingRate] = useState<{ key: string; fps: number } | null>(null)
  const editingFps = editingRate?.key === editingRateKey ? editingRate.fps : savedEditingFps
  const [exportFps, setExportFps] = useState(24)

  function changeEditingFrameRate(fps: number) {
    if (!project.tenantId || !Number.isSafeInteger(fps) || fps < 1 || fps === editingFps) return
    setEditingRate({ key: editingRateKey, fps })
    setDurationChoice(null)
    try { sessionStorage.setItem(editingRateKey, String(fps)) } catch { /* Keep the in-memory preference. */ }
  }
  useEffect(() => { setCutChoice(null); setTransitionCopy(null); setLocatedSuggestion(null) }, [cutScope])
  const selectedVideoCut = cutChoice?.scope === cutScope ? cutChoice.key : ''
  const videoCuts = useMemo(() => loadedProjection && loadedProjection === requestedProjection
    ? sharedTransitionCuts(tracks, 'VIDEO') : [], [loadedProjection, requestedProjection, tracks])
  const [keyframePlayhead, setKeyframePlayhead] = useState<Rational>(ZERO)
  const previewTime = toSeconds(keyframePlayhead)
  const [toolNotice, setToolNotice] = useState(false)
  const [savedView, setSavedView] = useState(false)
  const [scale, setScale] = useState(80)
  const [locks, setLocks] = useState<string[]>([])
  const [snapEnabled, setSnapEnabled] = useState(false)
  const [initializing, setInitializing] = useState(false)
  const [initializeError, setInitializeError] = useState('')
  const initializeCommand = useRef<{ projectId: string; id: string } | null>(null)
  const [appendStart, setAppendStart] = useState('0/1')
  const [timelineDock, setTimelineDock] = useState<HTMLDivElement | null>(null)
  useEffect(() => {
    if (timelineDock && window.innerWidth >= 950) timelineDock.parentElement?.scrollIntoView?.({ block: 'start' })
  }, [timelineDock])
  const [focusClipId, setFocusClipId] = useState<string | null>(null)
  const [focusClipVisit, setFocusClipVisit] = useState(0)
  const [stableCommandId, setStableCommandId] = useState<ReturnType<typeof applyCommandId> | null>(null)
  const mounted = useRef(true)
  const requestGeneration = useRef({ head: 0, selection: 0, preview: 0, apply: 0 })
  const applyInFlight = useRef(false)
  const deferredNavigationHeadLoad = useRef(false)

  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
      switching.current?.abort()
      requestGeneration.current.head += 1
      requestGeneration.current.selection += 1
      requestGeneration.current.preview += 1
      requestGeneration.current.apply += 1
    }
  }, [])

  const ownsRequest = (kind: 'head' | 'selection' | 'preview' | 'apply', generation: number) => (
    mounted.current && requestGeneration.current[kind] === generation
  )

  const loadHead = async (reason: 'NAVIGATION' | 'ORDINARY' | 'RESTORE_READBACK' | 'CLIP_READBACK' | 'DETECTED_SPLIT_READBACK' | 'SUGGESTION_BATCH_READBACK' | 'EDITORIAL_TEMPLATE_READBACK' | 'CREATIVE_RECIPE_READBACK' | 'TRIM_HISTORY_READBACK' | 'PASTE_READBACK' | 'RANGE_READBACK' | 'MULTI_MOVE_READBACK' = 'ORDINARY') => {
    const ownReadback = (issuedCommand.current === 'restore' && reason === 'RESTORE_READBACK')
      || (issuedCommand.current === 'trim' && reason === 'CLIP_READBACK')
      || (issuedCommand.current === 'detected split' && reason === 'DETECTED_SPLIT_READBACK')
      || (issuedCommand.current === 'suggestion batch' && reason === 'SUGGESTION_BATCH_READBACK')
      || ((issuedCommand.current === 'shared proposal' || issuedCommand.current === 'creative recipe') && reason === 'CREATIVE_RECIPE_READBACK')
      || (issuedCommand.current === 'editorial template' && reason === 'EDITORIAL_TEMPLATE_READBACK')
      || (issuedCommand.current === 'trim-history' && reason === 'TRIM_HISTORY_READBACK')
      || ((issuedCommand.current === 'picture update' || issuedCommand.current === 'dialogue range' || issuedCommand.current === 'roll' || issuedCommand.current === 'slip' || issuedCommand.current === 'slide' || issuedCommand.current === 'keyframes' || issuedCommand.current === 'photo framing' || issuedCommand.current === 'photo placement' || issuedCommand.current === 'gain' || issuedCommand.current === 'audio fades' || issuedCommand.current === 'subtitle' || issuedCommand.current === 'dissolve' || issuedCommand.current === 'audio crossfade' || issuedCommand.current === 'replace voiceover' || issuedCommand.current === 'shot rendition' || issuedCommand.current === 'portrait composition' || issuedCommand.current === 'picture layer' || issuedCommand.current === 'source mask' || issuedCommand.current === 'animated reveal' || issuedCommand.current === 'constant rate' || issuedCommand.current === 'freeze frame' || issuedCommand.current === 'spatial transform') && reason === 'RANGE_READBACK')
      || (issuedCommand.current === 'paste' && reason === 'PASTE_READBACK')
      || (issuedCommand.current === 'multi-move' && reason === 'MULTI_MOVE_READBACK')
    const authoritativeTransitionOwned = (issuedCommand.current !== null && !ownReadback) || applyInFlight.current
      || state.phase.kind === 'PendingApply'
      || (state.phase.kind === 'AppliedRevision' && state.phase.readback !== 'VERIFIED')
    if (authoritativeTransitionOwned) {
      if (reason === 'NAVIGATION') deferredNavigationHeadLoad.current = true
      return
    }
    const generation = ++requestGeneration.current.head
    requestGeneration.current.selection += 1
    markSelectionPending(false)
    requestGeneration.current.preview += 1
    requestGeneration.current.apply += 1
    setLoading(true)
    setQueryMessage(null)
    try {
      const requestedProject = projectId(project.projectId)
      const [head, history] = await readAuthority(requestedProject, reason === 'NAVIGATION')
      if (!ownsRequest('head', generation)) return
      initialView.current = undefined
      if ((!head.ok && /AUTH|TENANT/.test(head.code)) || (!history.ok && /AUTH|TENANT/.test(history.code))) setSubtitleDenied(true)
      if (!head.ok) { dispatch({ type: 'UNAVAILABLE', reason: `${head.code}: ${head.message}` }); return }
      trimHistory.observeHead(head.value)
      if (!history.ok) { dispatch({ type: 'UNAVAILABLE', reason: `${history.code}: ${history.message}` }); return }
      dispatch({ type: 'HEAD_LOADED', head: head.value, revisions: history.value })
      if (reason === 'ORDINARY') {
        setSubtitleDenied(false)
        setProjectionReload(previous => previous + 1)
      }
      setConfirmed(false)
      setStableCommandId(null)
      return head.value
    } catch (error) {
      if (!ownsRequest('head', generation)) return
      dispatch({ type: 'UNAVAILABLE', reason: error instanceof Error ? error.message : 'Project identity is invalid.' })
    } finally {
      if (ownsRequest('head', generation)) setLoading(false)
    }
  }

  useEffect(() => { void loadHead('NAVIGATION') }, [project.projectId, queryGateway])

  useEffect(() => {
    const authoritativeTransitionOwned = issuedCommand.current !== null || applyInFlight.current
      || state.phase.kind === 'PendingApply'
      || (state.phase.kind === 'AppliedRevision' && state.phase.readback !== 'VERIFIED')
    if (!deferredNavigationHeadLoad.current || authoritativeTransitionOwned) return
    deferredNavigationHeadLoad.current = false
    void loadHead()
  }, [state.phase, project.projectId, queryGateway, applyOwnershipRelease, commandOwner])

  useEffect(() => {
    let active = true
    setSavedProjection(null)
    const pin = state.server.head
    if (!requestedProjection || !pin) { setTracks([]); setAppendStart('0/1'); setProjectionError(null); return }
    void (async () => {
      try {
        const snapshot = await FormalRenderAPI.snapshot(project.projectId, pin.revisionId)
        if (!active) return
        const text = snapshot.canonicalTimelineJson
        // The verification identity includes the authenticated tenant. Navigation can resolve HEAD first.
        if (project.tenantId) {
          void verifySavedSnapshotContent(text, pin.contentHash).catch(() => false).then(matches => {
            if (active) setSnapshotVerification({ identity: requestedProjection, matches })
          })
        }
        const projection = projectSnapshotJson(text)
        setAspectRatio(projection.compositionAspectRatio)
        setProjectionError(null)
        setTracks(projection.tracks)
        setTransitions(projection.transitions)
        setSubtitles(projection.subtitles ?? [])
        setSavedProjection({ identity: requestedProjection, timeline: projection })
        setAppendStart(formatRational(timelineEnd(projection)))
      } catch (error) {
        if (active) {
          setTracks([])
          setAppendStart('0/1')
          setProjectionError(error instanceof Error ? error.message : 'Timeline projection unavailable.')
        }
      }
    })()
    return () => { active = false }
  }, [requestedProjection])

  const selectRevision = async (selectedId: string) => {
    const selectionLocked = clipWriteLocked || issuedCommand.current !== null || applyInFlight.current
      || state.phase.kind === 'PendingApply'
      || (state.phase.kind === 'AppliedRevision' && state.phase.readback !== 'VERIFIED')
    if (!state.server.head || selectionLocked) return
    const exit = proposalExit.current
    if (selectionBusy.current || switching.current || exit?.mode === 'locked') return
    if ((exit || hasLocalDraft) && selectedId !== state.server.head.revisionId && !window.confirm(t('timeline.proposal.leaveHistory'))) return
    const selectionEdits = inputs.current
    const generation = ++requestGeneration.current.selection
    const request = { purpose: 'USER_SELECTION' as const, generation }
    const requestedHead = state.server.head
    const requestedRevisions = state.server.revisions
    markSelectionPending(true)
    dispatch({ type: 'REVISION_SELECTION_STARTED', request })
    setQueryMessage('Loading explicit revision…')
    const detail = await loadExplicitRevisionSelection(queryGateway, requestedHead, requestedRevisions, selectedId)
    if (!ownsRequest('selection', generation)) return
    markSelectionPending(false)
    if (selectionEdits !== inputs.current || exit !== proposalExit.current || issuedCommand.current || applyInFlight.current) {
      setQueryMessage(t('timeline.proposal.leave'))
      return
    }
    if (!detail.ok) { setQueryMessage(`${detail.code}: ${detail.message}`); return }
    dispatch({ type: 'REVISION_LOADED', request, detail: detail.value })
    if (detail.value.revision.id !== requestedHead.revisionId) {
      const comparison = await queryGateway.compare(requestedHead.projectId, detail.value.revision.id, requestedHead.revisionId)
      if (!ownsRequest('selection', generation)) return
      if (comparison.ok) dispatch({ type: 'COMPARISON_LOADED', request, comparison: comparison.value })
      else setQueryMessage(`${comparison.code}: ${comparison.message}`)
    }
    if (ownsRequest('selection', generation)) setQueryMessage(null)
  }

  const changeField = (key: keyof ManualFields) => (event: ChangeEvent<HTMLInputElement | HTMLSelectElement>) => {
    setFields(current => ({ ...current, [key]: event.target.value }))
    setFormError(null)
    setConfirmed(false)
    setStableCommandId(null)
    requestGeneration.current.preview += 1
    dispatch({ type: 'DRAFT_CHANGED', command: null })
  }

  const preview = async () => {
    if (issuedCommand.current || !state.server.head || !project.tenantId) return
    const generation = ++requestGeneration.current.preview
    try {
      const draft = buildDraft(fields, state.server.head)
      dispatch({ type: 'DRAFT_CHANGED', command: draft })
      dispatch({ type: 'PREVIEW_STARTED' })
      setFormError(null)
      const result = await commandGateway.previewAddMediaClip(project.tenantId, state.server.head.projectId, draft)
      if (!ownsRequest('preview', generation)) return
      if (!result.ok) { dispatch({ type: 'OPERATION_FAILED', failure: result }); return }
      dispatch({ type: 'PREVIEW_ACCEPTED', preview: result.value })
      setStableCommandId(applyCommandId(`apply-${crypto.randomUUID()}`))
      setConfirmed(false)
    } catch (error) {
      if (ownsRequest('preview', generation)) setFormError(error instanceof Error ? error.message : 'The manual source pin is invalid.')
    }
  }

  const verifyAuthoritativeApplyReadback = async (
    generation: number,
    requestedProject: CanonicalHeadReference['projectId'],
  ) => {
    try {
      const [headReadback, historyReadback] = await readAuthority(requestedProject)
      if (!ownsRequest('apply', generation)) return
      if (!headReadback.ok) {
        dispatch({ type: 'APPLY_READBACK_FAILED', failure: readbackFailure(
          'UNAVAILABLE', `Accepted result preserved, but canonical HEAD readback failed (${headReadback.code}: ${headReadback.message}).`,
        ) })
        return
      }
      trimHistory.observeHead(headReadback.value)
      if (!historyReadback.ok) {
        dispatch({ type: 'APPLY_READBACK_FAILED', failure: readbackFailure(
          'UNAVAILABLE', `Accepted result preserved, but revision-history refresh failed (${historyReadback.code}: ${historyReadback.message}).`,
        ) })
        return
      }
      dispatch({ type: 'APPLY_READBACK_VERIFIED', head: headReadback.value, revisions: historyReadback.value })
    } catch (error) {
      if (!ownsRequest('apply', generation)) return
      dispatch({ type: 'APPLY_READBACK_FAILED', failure: readbackFailure(
        'UNAVAILABLE', `Accepted result preserved, but authoritative readback was unavailable: ${error instanceof Error ? error.message : 'unknown readback failure'}.`,
      ) })
    }
  }

  const releaseApplyOwnership = () => {
    applyInFlight.current = false
    if (mounted.current) setApplyOwnershipRelease(current => current + 1)
  }

  const apply = async () => {
    if (issuedCommand.current || applyInFlight.current || !project.tenantId || !state.server.head
        || !state.draft.command || !state.draft.preview || !stableCommandId || !confirmed) return
    applyInFlight.current = true
    const generation = ++requestGeneration.current.apply
    const selectionGeneration = ++requestGeneration.current.selection
    markSelectionPending(false)
    const priorHead = state.server.head
    const submittedDraft = state.draft.command
    const confirmedPreview = state.draft.preview
    const submittedCommandId = stableCommandId
    setQueryMessage(null)
    dispatch({ type: 'APPLY_STARTED', commandId: submittedCommandId, selectionGeneration })
    let result
    try {
      result = await commandGateway.applyAddMediaClip(
        project.tenantId, priorHead.projectId, submittedDraft, confirmedPreview, submittedCommandId,
      )
    } catch (error) {
      if (ownsRequest('apply', generation)) {
        dispatch({ type: 'OPERATION_FAILED', failure: readbackFailure(
          'UNAVAILABLE', error instanceof Error ? error.message : 'Operation apply was unavailable.',
        ) })
        setConfirmed(false)
        releaseApplyOwnership()
      }
      return
    }
    if (!ownsRequest('apply', generation)) return
    if (!result.ok) {
      dispatch({ type: 'OPERATION_FAILED', failure: result })
      setConfirmed(false)
      releaseApplyOwnership()
      return
    }
    dispatch({ type: 'APPLY_ACCEPTED', commandId: submittedCommandId, accepted: result.value })
    setFocusClipId(submittedDraft.clipId)
    setConfirmed(false)
    try {
      await verifyAuthoritativeApplyReadback(generation, priorHead.projectId)
    } finally {
      if (ownsRequest('apply', generation)) releaseApplyOwnership()
    }
  }

  const retryAuthoritativeReadback = async () => {
    if (
      applyInFlight.current
      || state.phase.kind !== 'AppliedRevision'
      || typeof state.phase.readback !== 'object'
      || !state.server.head
    ) return
    applyInFlight.current = true
    setReadbackRetrying(true)
    const generation = requestGeneration.current.apply
    try {
      await verifyAuthoritativeApplyReadback(generation, state.server.head.projectId)
    } finally {
      if (ownsRequest('apply', generation)) releaseApplyOwnership()
      if (mounted.current) setReadbackRetrying(false)
    }
  }

  async function initialize() {
    if (issuedCommand.current || !project.tenantId || initializing) return
    setInitializing(true)
    setInitializeError('')
    if (initializeCommand.current?.projectId !== project.projectId) {
      initializeCommand.current = { projectId: project.projectId, id: crypto.randomUUID() }
    }
    try {
      await FormalRenderAPI.initializeTimeline(project.tenantId, project.projectId, initializeCommand.current.id)
      await loadHead()
    } catch (error) {
      setInitializeError(error instanceof Error ? error.message : 'Timeline initialization failed.')
    } finally {
      setInitializing(false)
    }
  }

  const previewReady = state.draft.preview && !state.draft.previewRequired && state.draft.preview.failures.length === 0
  const revisionSelectionLocked = commandOwner !== null || clipWriteLocked || state.phase.kind === 'PendingApply'
    || (state.phase.kind === 'AppliedRevision' && state.phase.readback !== 'VERIFIED')
  const switchLocked = revisionSelectionLocked || initializing || preparingBranch
  const manualDraft = !['AppliedRevision', 'CanonicalHead'].includes(state.phase.kind) && state.draft.command !== null
      || (state.phase.kind !== 'AppliedRevision' && fields !== emptyFields)
  const [dialogue, setDialogue] = useState<RangeDraft | null>(null)
  const [rangeOccupied, setRangeOccupied] = useState(false)
  const pendingSelects: SelectionScope['pending'] = useRef(null)
  const [selectsDirty,setSelectsDirty] = useState(false)
  const selectionBusy = useRef(false)
  const [selectsBusy,setSelectsBusy] = useState(false)
  useLayoutEffect(() => {
    if (!selectsDirty && !selectsBusy) return
    if (router?.history) {
      const history = router.history
      const leavesEditor = (to: { pathname: string; search: string }) => {
        const search = new URLSearchParams(to.search)
        return history.location.pathname !== to.pathname || search.get('work') === 'article'
          || (search.get('branch') ?? 'main') !== editingBranch
      }
      const refuse = () => selectionBusy.current ||
        !window.confirm((locale === 'zh-CN' ? selectsCopy.zh : selectsCopy.en).confirm)
      // Veto a cancellable traversal before the browser moves. The router's
      // popstate fallback compensates by one entry even for forward traversal.
      let accepted: string | undefined
      checkTraversal.current = event => {
        const next = new URL(event.destination.url)
        accepted = undefined
        if (!leavesEditor(next)) return
        if (proposalExit.current || refuse()) {
          event.preventDefault()
          if (proposalExit.current) setQueryMessage(t('timeline.proposal.leave'))
          return
        }
        accepted = next.href
        event.signal?.addEventListener('abort',() => { accepted = undefined },{once:true})
      }
      const unblock = history.block({
        enableBeforeUnload: true,
        blockerFn: ({ action, nextLocation }) => {
          const confirmed = action !== 'PUSH' && action !== 'REPLACE' && accepted === window.location.href
          accepted = undefined
          // The proposal owns its own veto. Never clear on a tentative navigation.
          return !confirmed && leavesEditor(nextLocation) && !proposalExit.current && refuse()
        },
      })
      return () => {
        checkTraversal.current = null
        unblock()
      }
    }
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); e.returnValue = true }
    window.addEventListener('beforeunload',warn)
    return () => window.removeEventListener('beforeunload',warn)
  },[selectsDirty,selectsBusy,router,editingBranch,locale,t])
  const hasLocalDraft = selectsDirty || pictureDirty || !!dialogue || manualDraft || clipDraft || restoreDraft || voiceoverPlan || subtitlePlan || voiceoverDirty || subtitleDirty
  function cancelSwitch() {
    switching.current?.abort()
    switching.current = null
    setPreparingBranch(false)
    setSwitchTarget(null)
    requestAnimationFrame(() => picker.current?.focus())
  }
  // A leave decision covers only the edits present when it was made.
  // Capture input synchronously (including edit-back); also cover programmatic draft changes.
  const edits = useRef(0)
  const inputs = useRef(0)
  const decisionAt = useRef(0)
  const picker = useRef<HTMLSelectElement>(null)
  useLayoutEffect(() => { edits.current++ }, [dialogue, cutScope, editorSession, fields, state.draft.command,
    clipDraft, restoreDraft, voiceoverPlan, subtitlePlan, subtitleDirty, pictureDirty, voiceoverDirty, commandOwner, state.server.head?.revisionId,
    state.server.head?.contentHash, clipWriteLocked, loading, reviewing])
  function requestSwitch(next: string, confirmed = false) {
    if (!onSwitchBranch || next === editingBranch || selectionBusy.current || switchLocked || issuedCommand.current !== null
      || selectionPendingRef.current || switching.current || applyInFlight.current) return
    const exit = proposalExit.current
    if (exit?.mode === 'locked') { setQueryMessage(t('timeline.proposal.leave')); return }
    if ((exit || hasLocalDraft)
      && (!confirmed || exit !== switchDecision.current || decisionAt.current !== edits.current)) {
      decisionAt.current = edits.current
      switchDecision.current = exit
      setSwitchTarget(next)
      return
    }
    setSwitchTarget(null)
    const accepted = edits.current
    const request = new AbortController()
    switching.current = request
    setPreparingBranch(true)
    const deadline = window.setTimeout(() => {
      if (switching.current !== request || request.signal.aborted) return
      cancelSwitch()
      setQueryMessage(t('timeline.proposal.leave'))
    }, 15000)
    request.signal.addEventListener('abort', () => clearTimeout(deadline), { once: true })
    const owner = projectId(project.projectId)
    void readEditingBranch(owner, next, request.signal).then(view => {
      if (!mounted.current || request.signal.aborted) return
      if (!view.ok) { setQueryMessage(view.message); cancelSwitch(); return }
      if (accepted !== edits.current || proposalExit.current !== exit || issuedCommand.current || applyInFlight.current || selectionPendingRef.current) {
        setQueryMessage(t('timeline.proposal.leave'))
        return
      }
      onSwitchBranch(next, view)
    }).catch(() => {
      if (mounted.current && !request.signal.aborted) { setBranchListError(true); cancelSwitch() }
    }).finally(() => {
      clearTimeout(deadline)
      if (mounted.current && switching.current === request) {
        switching.current = null
        setPreparingBranch(false)
      }
    })
  }
  useEffect(() => {
    if (!createdBranch || switchLocked) return
    requestSwitch(createdBranch)
    setCreatedBranch(null)
  }, [createdBranch, switchLocked])

  const editingHead = state.server.head?.projectId === project.projectId ? state.server.head : null
  const selectedRevision = editingHead ? state.server.selected?.revision.id : undefined
  const historyRevision = selectedRevision && selectedRevision !== editingHead?.revisionId ? selectedRevision : undefined
  const batchScope = JSON.stringify([cutScope, historyRevision, editingHead?.revisionId, editingHead?.contentHash])
  const suggestionBatch = useEditSuggestionDraft(batchScope)
  const viewedRevision = historyRevision ?? editingHead?.revisionId
  const locatedBoardClip=useRef('')
  useEffect(()=>{
    const args=new URLSearchParams(window.location.hash.slice(1))
    const revision=args.get('revision'),clipId=args.get('clip')
    if(!revision||!editingHead||!state.server.revisions.some(r=>r.id===revision)||!loadedProjection||loadedProjection!==requestedProjection)return
    const key=JSON.stringify([project.projectId,revision,clipId])
    if(locatedBoardClip.current===key)return
    if(viewedRevision!==revision){if(!selectionPending){locatedBoardClip.current=key;void selectRevision(revision)}return}
    if(!clipId){locatedBoardClip.current=key;return}
    const v=tracks.flatMap(track=>track.clips.map(clip=>({track,clip}))).find(v=>v.clip.clipId===clipId)
    if(!v)return
    locatedBoardClip.current=key;setFocusClipId(clipId);setFocusClipVisit(visit=>visit+1)
    dispatch({type:'TRACK_SELECTED',trackId:v.track.trackId})
    framingCanvas.current?.pause();framingCanvas.current?.seek(v.clip.start)
  },[viewedRevision,editingHead,project.projectId,loadedProjection,requestedProjection,state.server.revisions,selectionPending,tracks])
  const historicalLabelScope = historyRevision
    ? JSON.stringify([project.workspaceId, project.tenantId, project.projectId, historyRevision, projectionReload]) : null
  const [historicalLabels, setHistoricalLabels] = useState<{
    scope: string
    head: Pick<CanonicalHeadReference, 'projectId' | 'revisionId' | 'contentHash'>
    timeline: ReturnType<typeof projectSnapshotJson> | null
  } | null>(null)
  const [historicalLabelsError, setHistoricalLabelsError] = useState<string | null>(null)
  const historicalLabelView = historicalLabelScope && historicalLabels?.scope === historicalLabelScope ? historicalLabels : null
  useEffect(() => {
    if (!historyRevision || !historicalLabelScope) return
    const visit = new AbortController()
    void (async () => {
      try {
        const [canonical, snapshot] = await Promise.all([
          FormalRenderAPI.revision(project.projectId, historyRevision, visit.signal),
          FormalRenderAPI.snapshot(project.projectId, historyRevision, visit.signal),
        ])
        const matches = await verifySavedSnapshotContent(snapshot.canonicalTimelineJson, canonical.contentHash)
        if (visit.signal.aborted) return
        const head = { projectId: projectId(project.projectId), revisionId: historyRevision, contentHash: contentHash(canonical.contentHash) }
        setHistoricalLabelsError(null)
        setHistoricalLabels({ scope: historicalLabelScope, head,
          timeline: matches ? projectSnapshotJson(snapshot.canonicalTimelineJson) : null })
      } catch {
        if (!visit.signal.aborted) setHistoricalLabelsError(historicalLabelScope)
      }
    })()
    return () => visit.abort()
  }, [historicalLabelScope])

  const cutSelectionLocked = revisionSelectionLocked || selectionPending || loading || applyInFlight.current
  function selectVideoCut(key: string) {
    // Preview does not own the write lock. An Apply or exact retry retains its original cut.
    if (cutSelectionLocked || issuedCommand.current !== null || selectionPendingRef.current || applyInFlight.current
        || (key !== '' && !videoCuts.some(cut => cut.key === key))) return false
    setCutChoice({ scope: cutScope, key })
    if (key !== selectedVideoCut) {
      setDurationChoice(null)
      setLocatedSuggestion(null)
    }
    return true
  }
  const videoCutSelection: TransitionCutSelection | undefined = defaultBranch && !historyRevision ? {
    inspectorId: cutInspectorId, selected: selectedVideoCut, cuts: videoCuts, locked: cutSelectionLocked,
    select: selectVideoCut,
  } : undefined
  const activeSuggestion = verifiedSuggestionProjection && locatedSuggestion?.scope === cutScope
    && locatedSuggestion.projection === verifiedSuggestionProjection.identity
    && locatedSuggestion.target.cutKey === selectedVideoCut
    && !suggestionPinIssue(locatedSuggestion.target.suggestion, editingHead) ? locatedSuggestion.target : undefined
  const resizeCut = videoCutSelection?.cuts.find(c => c.key === selectedVideoCut)
  const resizeSaved = resizeCut && transitions.find(t => t.outgoingHandle && !t.audioCrossfade
    && t.outgoingClipId === resizeCut.left.clipId && t.incomingClipId === resizeCut.right.clipId)
  const resizeIdentity = JSON.stringify([cutScope, resizeCut?.key, resizeSaved?.transitionId,
    editingHead?.revisionId, editingHead?.contentHash, editingFps])
  const durationEdit: TransitionDurationEdit | undefined = resizeCut && resizeSaved && editingHead ? {
      identity: resizeIdentity, cut: resizeCut, transitionId: resizeSaved.transitionId, savedDuration: resizeSaved.duration,
      draftDuration: durationChoice?.identity === resizeIdentity ? durationChoice.duration : null,
      framesPerSecond: editingFps,
      propose: duration => {
        if (cutSelectionLocked || issuedCommand.current !== null || selectionPendingRef.current) return
        setDurationChoice(duration ? { identity: resizeIdentity, duration } : null)
      },
    } : undefined
  const trimHistoryAccess = commandAccess('trim-history')
  const trimHistory = useTrimHistory(JSON.stringify([project.workspaceId, project.tenantId, project.projectId, editingBranch]), editingHead,
    project.tenantId, trimHistoryAccess, loading || !!historyRevision || clipWriteLocked || trimHistoryAccess.blocked,
    () => loadHead('TRIM_HISTORY_READBACK'), defaultBranch ? undefined : editingBranch)
  const audition = Boolean(picturePlan || pictureDraft || spatialDraft || layerDraft || recipePreview || holdPreview ||
    ratePreview || revealPreview || portraitPreview || subtitlePlan || gainPlan || voiceoverPlan || fadePlan || dissolvePlan || audioCrossfadePlan)
  const before = savedView && audition
  const rangeDenied = subtitleDenied || state.phase.kind === 'Unauthorized'
  const rangePin = JSON.stringify([cutScope, editorSession, editingHead?.revisionId, editingHead?.contentHash])
  const rangeReady = defaultBranch && !historyRevision && !rangeDenied && !!verifiedSuggestionProjection
    && viewedRevision === editingHead?.revisionId && !reviewing && !before && !selectionPending
    && state.phase.kind !== 'Unavailable' && !switching.current && !clipWriteLocked
  const ownsRange = commandOwner === 'dialogue range'
  useLayoutEffect(() => {
    if (rangeDenied || (!ownsRange && (historyRevision || (editingHead && dialogue?.pin !== rangePin)))) {
      setDialogue(null)
      setRangeOccupied(false)
    }
  }, [rangePin, rangeDenied, ownsRange, historyRevision, editingHead, dialogue])
  useEffect(() => { setSavedView(false) }, [viewedRevision, audition])
  const selectedDetail = state.server.selected
  const undoSource = defaultBranch && editingHead && selectedDetail
    ? receiptUndoSource(selectedDetail, editingHead) : undefined
  return (
    <>
      <PageHeading eyebrow="Creative · NLE" title="Timeline editor" description="One canonical Timeline core with explicit server HEAD, read-only revision queries, and preview-before-apply operations." />
      <a target="_blank" rel="noopener" href={'/w/'+encodeURIComponent(project.workspaceId)+'/projects/'+encodeURIComponent(project.projectId)+'/workflow'}>Project workflows ↗</a>
      {loading ? <Skeleton label="Loading canonical Timeline HEAD"  /> : null}
      <EditorPhaseNotice phase={state.phase} readbackRetrying={readbackRetrying} onRetryReadback={() => void retryAuthoritativeReadback()} />
      {linkMessage && <p role="alert">{linkMessage}</p>}
      {onSwitchBranch && !reviewing && <Button type="button" disabled={switchLocked || selectionPending || !editingHead}
        onClick={() => {
          saveRevisionComparison(reviewKey, { ...readRevisionComparison(reviewKey), open: true })
          setReviewing(true)
        }}>Compare saved revisions</Button>}
      {reviewing && <RevisionComparison project={project.projectId} tenant={project.tenantId} editingBranch={editingBranch}
        preferenceScope={reviewKey} linkedComment={linkedComment} onClose={closeReview} />}
      <div className="ff-nle-layout" onChangeCapture={event => {
        if (event.nativeEvent.target !== picker.current) { edits.current++; inputs.current++ }
      }} inert={reviewing} style={{ display: reviewing ? 'none' : undefined }}>
        <div ref={setTimelineDock} className="cut-dock" />
        <Panel className="cut-history" title="Canonical revision authority" actions={<Button onClick={() => void loadHead()} disabled={loading || revisionSelectionLocked}>Reload HEAD</Button>}>
          {state.server.head ? <div className="ff-head-identity"><Status label={`${historyRevision ? "Editing head" : "Viewing editing head"} · ${editingBranch}`} tone="success" /><PropertyRow label="Revision"><code>{state.server.head.revisionId}</code></PropertyRow><PropertyRow label="Content hash"><code>{state.server.head.contentHash}</code></PropertyRow></div> : <>
            <EmptyState title="HEAD unavailable" description={defaultBranch ? "Create a Timeline to start editing this project." : "This editing branch could not be loaded."} />
            {defaultBranch && <Button disabled={commandOwner !== null || !project.tenantId || initializing || loading} onClick={() => void initialize()}>Initialize Timeline</Button>}
            {initializeError && <p role="alert">{initializeError}</p>}
          </>}
          {onSwitchBranch && <>
            <label>Editing branch <select ref={picker} aria-label="Editing branch" value={editingBranch} disabled={switchLocked}
              onChange={event => requestSwitch(event.target.value)}>
              {Array.from(new Set(['main', ...branches, editingBranch])).map(ref => <option key={ref}>{ref}</option>)}
            </select></label>
            {branchListError && <p role="alert">Editing branches could not be listed.</p>}
            {preparingBranch && <Button onClick={cancelSwitch}>Stay on this branch</Button>}
            {switchTarget && <section aria-label="Unsaved branch edits" role="alert">
              <p>Discard unsaved edits and switch to {switchTarget}?</p>
              <Button disabled={switchLocked} onClick={() => { requestSwitch(switchTarget,true) }}>Discard edits and switch</Button>
              <Button onClick={() => { setSwitchTarget(null); picker.current?.focus() }}>Stay on this branch</Button>
            </section>}
          </>}
          {defaultBranch && !historyRevision && editingHead && project.tenantId && branches.some(b => b !== "main") && <TimelineCandidates
            key={editingHead.revisionId} branches={branches} head={editingHead} tenantId={project.tenantId} access={commandAccess("restore")} onDraft={setRestoreDraft}
            onRefresh={async message => { setRestoreMessage(message); await loadHead("RESTORE_READBACK") }} />}
          <h3>Revision history</h3>
          {historyRevision && <PropertyRow label="Viewing revision"><code data-viewed-revision={viewedRevision}>{viewedRevision}</code></PropertyRow>}
          {historyRevision && <>
            <Status label="Read-only historical revision" tone="info" />
            <Button disabled={loading || revisionSelectionLocked} onClick={() => { setRestoreMessage(''); void loadHead() }}>Return to editing head</Button>
          </>}
          {onSwitchBranch && viewedRevision && (defaultBranch || historyRevision) && !selectionPending && project.tenantId && <CreateEditingBranch
            key={viewedRevision} projectId={project.projectId} source={viewedRevision}
            disabled={loading} access={commandAccess('create')}
            onCreated={ref => {
              setBranches(previous => previous.includes(ref) ? previous : [...previous, ref])
              setCreatedBranch(ref)
            }} />}
          {historyRevision && !defaultBranch && <p>Restore is available on main.</p>}
          {defaultBranch && historyRevision && editingHead && project.tenantId && !selectionPending && (!loading || commandOwner === 'restore') && <RestoreRevisionControl
            key={JSON.stringify([project.projectId, editingHead.revisionId, editingHead.contentHash, historyRevision])}
            head={editingHead} source={historyRevision} tenantId={project.tenantId} access={commandAccess('restore')} onDraft={setRestoreDraft}
            onRefresh={async message => { setRestoreMessage(message); await loadHead('RESTORE_READBACK') }} />}
          {restoreMessage && <p role="status">{restoreMessage}</p>}
          {state.server.revisions.length ? <ol className="ff-revision-list">{state.server.revisions.map(revision => <li key={revision.id}><button type="button" aria-pressed={state.server.selected?.revision.id === revision.id} disabled={revisionSelectionLocked} onClick={() => { setRestoreMessage(''); void selectRevision(revision.id) }}><span>r{revision.revisionNumber}</span><code>{revision.id}</code><small>{revision.message ?? 'No message'}</small></button></li>)}</ol> : <p>No accepted history projection.</p>}
          {queryMessage ? <p role="status">{queryMessage}</p> : null}
          {selectedDetail ? <div className="ff-revision-detail">
            <h3>Selected revision detail</h3>
            <PropertyRow label="Revision"><code>{selectedDetail.revision.id}</code></PropertyRow>
            <PropertyRow label="Source"><span>{selectedDetail.revision.source}</span></PropertyRow>
            <PropertyRow label="Server change count"><span>{selectedDetail.changeCount}</span></PropertyRow>
            {selectedDetail.editReceipt && <RevisionEditReceiptDetails revisionId={selectedDetail.revision.id} receipt={selectedDetail.editReceipt} />}
            {undoSource && editingHead && project.tenantId && !selectionPending && (!loading || commandOwner === 'restore') && <RestoreRevisionControl
              key={JSON.stringify([project.projectId, editingHead.revisionId, editingHead.contentHash, undoSource])}
              intent="undo" head={editingHead} source={undoSource} tenantId={project.tenantId}
              access={commandAccess('restore')} onDraft={setRestoreDraft}
              onRefresh={async message => { setRestoreMessage(message); await loadHead('RESTORE_READBACK') }} />}
          </div> : <p>Select a revision explicitly to load detail.</p>}
        </Panel>
        <Panel title="Timeline media preview" className="ff-operation-panel cut-view">
          {audition && <Button type="button" aria-pressed={before}
            onClick={() => setSavedView(value => !value)}>{before ? 'Show draft' : 'Compare with saved picture and sound'}</Button>}
          <p>Previewing version <strong>{editingBranch}</strong>{historyRevision ? ' (historical revision)' : ''}.</p>
          {rangeDenied && <p role="alert">{t('timeline.dialogue.denied')}</p>}
          {!rangeDenied && <TimelineMediaPreview selects={rangeReady && !switchLocked && editingHead && project.tenantId ? {
            scope:cutScope, tenant:project.tenantId, project:project.projectId, revision:editingHead.revisionId,
            hash:editingHead.contentHash, fps:editingFps, locks, pending:pendingSelects, session:editorSession,
            onBusy:value => { selectionBusy.current = value; setSelectsBusy(value) },
            onChange:dirty => { edits.current++; inputs.current++; setSelectsDirty(dirty) }, deny:() => setSubtitleDenied(true),
          } : undefined} pickRange={rangeReady && !switchLocked ? cue => {
            if (issuedCommand.current || selectionPendingRef.current || switching.current) return
            if (dialogue) { setRangeOccupied(true); return }
            setRangeOccupied(false)
            setDialogue({ pin: rangePin, cue, start: formatRational(cue.from), end: formatRational(cue.until),
              clip: '', action: '', visit: crypto.randomUUID() })
          } : undefined} subtitleSearch={!!verifiedSuggestionProjection && viewedRevision === editingHead?.revisionId
            && !historyRevision && !selectionPending && !reviewing && !before && !switchLocked && state.phase.kind !== 'Unavailable' ? 'current' : 'stale'}
            fps={editingFps} cursorOnOpen={keyframePlayhead} layerDraft={before ? null : layerDraft} pictureDraft={before ? null : pictureDraft} spatialHost={spatialHost} spatialDraft={before ? null : spatialDraft} portraitPreview={before ? null : recipePreview ?? holdPreview ?? ratePreview ?? revealPreview ?? portraitPreview} maskPlan={before ? null : maskPlan} matchPlan={before ? null : matchPlan} suspended={reviewing} voiceoverPlan={before ? null : voiceoverPlan} subtitlePlan={before ? null : subtitlePlan} positionPreview={before ? null : positionPreview} scalePreview={before ? null : scalePreview} gainPreview={before ? null : gainPreview} fadePreview={before ? null : fadePreview} dissolvePlan={before ? null : dissolvePlan} audioCrossfadePlan={before ? null : audioCrossfadePlan} opacityPreview={before ? null : opacityPreview} savedHash={editingHead?.contentHash} key={JSON.stringify([cutScope, editorSession, viewedRevision, editingHead?.contentHash, projectionReload])} revisionId={viewedRevision} tenantId={project.tenantId} projectId={project.projectId} transportRef={framingCanvas} onStillPhotos={setStillSources} onTime={(_seconds, exact) => setKeyframePlayhead(exact)} />}
          {rangeDenied && ownsRange && <Button onClick={async () => {
            const fresh = await loadHead('RANGE_READBACK')
            if (fresh) setSubtitleDenied(false)
          }}>{t('timeline.range.unknown')}</Button>}
          {defaultBranch && <div hidden={rangeDenied || (!!dialogue && dialogue.pin !== rangePin && !ownsRange)}>
            {rangeOccupied && <p role="status">{t('timeline.range.locked')}</p>}
            <DialogueRange key={JSON.stringify([cutScope, editorSession])} scope={cutScope} deny={() => setSubtitleDenied(true)} selection={dialogue} change={next => { setRangeOccupied(false); setDialogue(next) }}
              fps={editingFps} locks={locks} transport={framingCanvas} projection={verifiedSuggestionProjection?.timeline ?? null}
              disabled={!rangeReady || (!!dialogue && dialogue.pin !== rangePin)} head={editingHead} tenant={project.tenantId}
              access={commandAccess('dialogue range')} readback={() => loadHead('RANGE_READBACK')}
              onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'dialogue range')} />
          </div>}
        </Panel>
        <Panel title={t('timeline.workspace')} className="ff-nle-workspace-panel">
          {!historyRevision && <nav className="cut-jump" aria-label={t('timeline.jump.tools')}>
            <label>{t('timeline.jump.goto')} <select value="" onChange={event => {
              if (!event.target.value) return
              const panel = event.currentTarget.closest('.ff-nle-workspace-panel')
              const dest = panel?.querySelector<HTMLElement>(event.target.value)
              if (dest) {
                dest.scrollIntoView({ block: 'center' })
                dest.querySelector<HTMLElement>('button:enabled, input:enabled, select:enabled, textarea:enabled')?.focus({ preventScroll: true })
                setToolNotice(false)
              } else setToolNotice(true)
            }}>
              <option disabled value="">{t('timeline.jump.choose')}</option>
              <option value=".cut-tools">{t('timeline.jump.history')}</option>
              <option value="[data-keyframe-inspector]">{t('timeline.jump.keys')}</option>
              <option value=".ff-nle-effect-controls">{t('timeline.jump.picture')}</option>
              <option value=".ff-nle-transition-controls">{t('timeline.jump.transition')}</option>
              <option value='[aria-label="Shot rendition edit"]'>{t('timeline.jump.shot')}</option>
              <option value='[aria-label="Replace voiceover edit"]'>{t('timeline.jump.voice')}</option>
              <option value='[aria-label="Gain edit"]'>{t('timeline.jump.gain')}</option>
              <option value='[aria-label="Audio fades edit"]'>{t('timeline.jump.fade')}</option>
              <option value='[aria-label="Subtitle edit"]'>{t('timeline.jump.subtitle')}</option>
              <option value=".ff-creative-proposals">{t('timeline.jump.shared')}</option>
            </select></label>
            {toolNotice && <small role="status">{t('timeline.jump.unavailable')}</small>}
          </nav>}
          <div className="cut-tools">
            {defaultBranch && !historyRevision && <Button type="button" variant={snapEnabled ? "primary" : "secondary"} aria-pressed={snapEnabled}
            disabled={loading || revisionSelectionLocked || selectionPending} onClick={() => setSnapEnabled(value => !value)}>
            Snap
          </Button>}
            <label>Timeline zoom <select aria-label="Timeline zoom" value={scale} disabled={clipWriteLocked || !!commandOwner}
              onChange={event => setScale(Number(event.target.value))}>
              {[20,40,80,160,320].map(n => <option key={n} value={n}>{n / 80}×</option>)}
            </select></label>
            <output>{formatRational(keyframePlayhead)} s</output>
            <strong role="status">{historyRevision ? 'Read only' : revisionSelectionLocked ? 'Command in progress' : loading ? 'Reading revision…' : !editingHead ? 'No active revision' : clipDraft || restoreDraft || (state.draft.command && state.phase.kind !== 'AppliedRevision') || audition ? 'Draft · not applied' : 'HEAD · ' + editingHead.revisionId.slice(0, 10)}</strong>
            {defaultBranch && !historyRevision && <label>Editing frame rate (fps) <Input type="number" min={1} step={1} value={editingFps}
              disabled={!project.tenantId || cutSelectionLocked}
              onChange={event => changeEditingFrameRate(event.target.valueAsNumber)} /></label>}
          </div>
          {!historyRevision && <section aria-label={defaultBranch ? "Confirmed trim history" : "Confirmed alternate edit history"}>
            {(['Undo', 'Redo'] as const).map(direction => <Button key={direction}
              disabled={loading || revisionSelectionLocked || selectionPending || trimHistory.busy || !trimHistory.can(direction)}
              onClick={() => void trimHistory.execute(direction)}>{direction} {trimHistory.kindFor(direction)}</Button>)}
            {trimHistory.retry && <Button disabled={trimHistory.busy}
              onClick={() => void trimHistory.execute(trimHistory.retry!.direction, trimHistory.retry!)}>Retry {trimHistory.retry.direction.toLowerCase()} {trimHistory.kindFor(trimHistory.retry.direction, trimHistory.retry)}</Button>}
            {trimHistory.message && <p role={trimHistory.failed ? 'alert' : 'status'}>{trimHistory.message}</p>}
          </section>}
          <MultiClipMove pixels={scale} locks={locks}
            accepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'move')}
            key={JSON.stringify(['multi-move', project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            visible={defaultBranch && !historyRevision} disabled={loading || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            snap={snapEnabled} playhead={keyframePlayhead}
            access={commandAccess('multi-move')} readback={() => loadHead('MULTI_MOVE_READBACK')}>
            {gesture => <ClipEditor fps={editingFps} pixels={scale} locks={locks} onLock={id => setLocks(old => old.includes(id) ? old.filter(k => k !== id) : [...old, id])}
              onSeek={time => { framingCanvas.current?.pause(); framingCanvas.current?.seek(time) }}
              timelineDock={timelineDock} exactTime={keyframePlayhead} key={JSON.stringify([project.projectId, historyRevision])}
              head={historyRevision ? null : editingHead} historicalRevisionId={historyRevision}
              editingBranch={editingBranch} trimAccess={commandAccess('trim')} onDraft={setClipDraft} onWriteLock={setClipWriteLocked} focusClipId={focusClipId} focusClipVisit={focusClipVisit} playhead={previewTime}
              snap={defaultBranch && snapEnabled} snapPlayhead={keyframePlayhead} multiMove={gesture}
              videoCutSelection={videoCutSelection} transitionDurationEdit={cutSelectionLocked ? undefined : durationEdit}
              cutInspector={videoCutSelection && <div id={cutInspectorId} data-cut-inspector>
                {videoCuts.filter(cut => cut.key === selectedVideoCut).map(cut => {
                  const raster = previewRaster(aspectRatio)
                  return raster && !cut.left.pictureChannels && !cut.right.pictureChannels && <MatchCutEdit key={JSON.stringify([cutScope, editingHead?.revisionId, cut.key])}
                    cut={cut} fps={editingFps} raster={raster} onPreview={setMatchPlan} head={editingHead} tenant={project.tenantId}
                    disabled={cutSelectionLocked} access={commandAccess('match cut')} readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'match cut')} />
                })}
                {videoCuts.filter(cut => cut.key === selectedVideoCut).map(cut =>
                  <TransitionCompositionEdit key={JSON.stringify([cutScope, editingHead?.revisionId, cut.key, 'reveal'])}
                    cut={cut} head={editingHead} tenant={project.tenantId} drawCandidate={setRevealPreview}
                    disabled={!!cut.left.pictureChannels || !!cut.right.pictureChannels || cutSelectionLocked || !!picturePlan || !!dissolvePlan || !!portraitPreview
                      || !!voiceoverPlan || !!audioCrossfadePlan || !!fadePlan || !!gainPlan || !!subtitlePlan}
                    access={commandAccess('animated reveal')} readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'animated reveal')} />)}
                <DissolveEdit transitions={transitions} durationEdit={durationEdit} key={JSON.stringify([cutScope, selectedVideoCut])}
                  cutSelection={videoCutSelection} editingFps={editingFps}
                  catalog={transitionCatalog.data} catalogFailed={transitionCatalog.isError}
                  reloadCatalog={() => void transitionCatalog.refetch()}
                  clipboard={{ copied: transitionCopy?.scope === cutScope ? transitionCopy.recipe : null,
                    copy: recipe => setTransitionCopy({ scope: cutScope, recipe }),
                    onPasteAccepted: (base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'transition paste') }}
                  suggestion={activeSuggestion}
                  onSuggestionAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'cut suggestion')}
                  onTemplateAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'chapter-entry transition')}
                  onBatchRemoveAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'transition removal')}
                  head={editingHead} tenant={project.tenantId} tracks={tracks}
                  disabled={!!revealPreview || !!picturePlan || !!voiceoverPlan || !!audioCrossfadePlan || !!fadePlan || !!gainPlan || !!subtitlePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
                  access={commandAccess('dissolve')} readback={() => loadHead('RANGE_READBACK')} onPreview={setDissolvePlan}
                  onAccepted={(base, hash, receipt, step, operations) => trimHistory.recordEdit(base, hash, receipt,
                    operations.length === 2 ? 'transition replacement' :
                    durationEdit?.draftDuration ? 'transition duration' :
                    (step.definitionId.startsWith('timeline.transition.horizontal-push.') || step.definitionId.startsWith('timeline.transition.vertical-push.')) ? 'push' :
                    (step.definitionId.startsWith('timeline.transition.wipe-left-to-right.') || step.definitionId.startsWith('timeline.transition.horizontal-wipe.') || step.definitionId.startsWith('timeline.transition.vertical-wipe.') || step.definitionId.startsWith('timeline.transition.wipe-easing.')) ? 'wipe' : 'dissolve')} />
              </div>}
              selectedTrackId={state.presentation.selectedTrackId}
              renderKeyframes={defaultBranch && !historyRevision ? selectedClipId => {
                const clip = loadedProjection && loadedProjection === requestedProjection
                  ? tracks.find(track => track.type === 'VIDEO' && track.clips.some(clip => clip.clipId === selectedClipId))
                    ?.clips.find(clip => clip.clipId === selectedClipId) : undefined
                const scopedMedia = stillSources?.projectId === project.projectId && stillSources?.tenantId === project.tenantId
                  && stillSources?.revisionId === editingHead?.revisionId ? stillSources : null
                const isStill = !!clip && scopedMedia?.clips.includes(clip.clipId)
                const disabled = !!voiceoverPlan || !!audioCrossfadePlan || !!fadePlan || !!gainPlan || !!subtitlePlan
                  || !!dissolvePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked
                  || !loadedProjection || loadedProjection !== requestedProjection
                return <>
                  {clip && editingHead && project.tenantId && <details><summary>Inspect planning origin</summary>
                    <UseInspector tenant={project.tenantId} project={project.projectId} revision={editingHead.revisionId} clipId={clip.clipId}
                      boardURL={'/w/'+encodeURIComponent(project.workspaceId)+'/projects/'+encodeURIComponent(project.projectId)+'/storyboard'}/>
                  </details>}
                  {clip?.pictureChannels && <p>Use the keyframe inspector to edit this placement’s animated pose. Static framing and cut-alignment tools require a placement without these channels.</p>}
                  {clip && !clip.pictureChannels && editingHead && <SpatialTransformEdit key={JSON.stringify(['spatial', cutScope, editingHead.revisionId, clip.clipId])}
                    clip={clip} aspect={aspectRatio.numerator / aspectRatio.denominator} canvas={spatialHost} cursor={keyframePlayhead}
                    push={savedProjection && pushOffsetsAt(savedProjection.timeline, keyframePlayhead, aspectRatio.numerator / aspectRatio.denominator, 1)[clip.clipId] || undefined}
                    inspect={() => { framingCanvas.current?.pause()
                      if (compare(keyframePlayhead, clip.start) < 0 || compare(keyframePlayhead, clip.end) >= 0) framingCanvas.current?.seek(clip.start) }}
                    head={editingHead} tenant={project.tenantId} show={setSpatialDraft}
                    disabled={disabled || !!photoDraft || !!photoPlan || !!holdPreview || !!ratePreview || !!revealPreview || !!maskPlan || !!keyframePlan}
                    access={commandAccess('spatial transform')} readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'spatial transform')} />}
                  {clip && !isStill && !clip.freezePosition && editingHead
                    && scopedMedia?.audioStreamCounts[clip.clipId] !== undefined && <ConstantRateEdit
                    key={JSON.stringify([cutScope, clip.clipId])} clip={clip}
                    route={savedProjection?.timeline.audioRoutes.find(route => route.trackId === clip.trackId && route.clipId === clip.clipId)}
                    audioStreamCount={scopedMedia.audioStreamCounts[clip.clipId]} head={editingHead} tenant={project.tenantId}
                    disabled={disabled || !!revealPreview || !!portraitPreview || !!picturePlan || !!photoDraft}
                    recovery={{ scope: cutScope, saved: rateConflict, save: setRateConflict }}
                    drawCandidate={setRatePreview} access={commandAccess('constant rate')}
                    readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'constant rate')} />}
                  {clip && !isStill && editingHead && <TemporalHoldEdit
                    key={JSON.stringify([cutScope, editingHead.revisionId, clip.clipId, 'hold'])} clip={clip}
                    head={editingHead} tenant={project.tenantId} playhead={keyframePlayhead}
                    disabled={disabled || !!ratePreview || !!picturePlan || !!photoDraft}
                    drawCandidate={setHoldPreview} access={commandAccess('freeze frame')}
                    readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'freeze frame')} />}
                  {clip && !isStill && editingHead && <IntraClipCutReview
                    key={JSON.stringify([cutScope, editingHead.revisionId, editingHead.contentHash, clip.trackId, clip.clipId])}
                    head={editingHead} tenant={project.tenantId} clip={clip}
                    disabled={disabled || !!photoDraft || !!picturePlan} access={commandAccess('detected split')}
                    onBatchReview={verifiedSuggestionProjection ? suggestionBatch.stageSplit : undefined}
                    readback={() => loadHead('DETECTED_SPLIT_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'split')} />}
                  {isStill && clip && !clip.pictureChannels && <StillPhotoFraming key={JSON.stringify([cutScope, clip.clipId])}
                    head={editingHead} tenant={project.tenantId} clip={clip} aspect={aspectRatio} fps={editingFps}
                    disabled={disabled || !!keyframePlan || !!maskPlan} access={commandAccess('photo framing')}
                    inspect={time => { framingCanvas.current?.pause(); framingCanvas.current?.seek(time) }}
                    drawDraft={setPhotoDraft} onPreview={setPhotoPlan} readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'photo framing')} />}
                  {clip && !clip.pictureChannels && !isStill && editingHead && aspectRatio.numerator === 9 && aspectRatio.denominator === 16 && <PortraitCompositionEdit
                    key={JSON.stringify([cutScope, clip.clipId])} clipId={clip.clipId} head={editingHead} tenant={project.tenantId}
                    disabled={disabled || !!picturePlan || !!photoDraft || !!keyframePlan} access={commandAccess('portrait composition')}
                    drawCandidate={setPortraitPreview} readback={() => loadHead('RANGE_READBACK')}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'portrait composition')} />}
                  {clip && editingHead && <PictureLayerEdit key={JSON.stringify(['layer',cutScope,editingHead.revisionId,clip.clipId])}
                    clip={clip} canvas={spatialHost} cursor={keyframePlayhead} aspect={aspectRatio.numerator/aspectRatio.denominator}
                    source={scopedMedia?.pictureSizes?.[clip.clipId]} show={setLayerDraft}
                    push={savedProjection && pushOffsetsAt(savedProjection.timeline,keyframePlayhead,aspectRatio.numerator/aspectRatio.denominator,1)[clip.clipId] || undefined}
                    inspect={()=>{framingCanvas.current?.pause()
                      if (compare(keyframePlayhead,clip.start)<0 || compare(keyframePlayhead,clip.end)>=0) framingCanvas.current?.seek(clip.start)}}
                    head={editingHead} tenant={project.tenantId} disabled={disabled || !!photoDraft || !!matchPlan || !!photoPlan || !!keyframePlan}
                    access={commandAccess('picture layer')} readback={() => loadHead('RANGE_READBACK')} onPreview={setMaskPlan}
                    onAccepted={(base,hash,receipt)=>trimHistory.recordEdit(base,hash,receipt,'picture layer')} />}
                  {clip && !clip.layer?.mask && editingHead && <SourceMaskEdit key={JSON.stringify([cutScope, editingHead.revisionId, clip.clipId])}
                    clip={clip} head={editingHead} tenant={project.tenantId} disabled={disabled || !!photoDraft || !!matchPlan || !!photoPlan || !!keyframePlan}
                    access={commandAccess('source mask')} readback={() => loadHead('RANGE_READBACK')} onPreview={setMaskPlan}
                    onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'source mask')} />}
                  <ClipKeyframeInspector key={cutScope} head={editingHead} tenant={project.tenantId}
                    clip={clip} stillPhoto={isStill} playhead={keyframePlayhead} editingFps={editingFps} disabled={disabled || !!photoPlan || !!photoDraft || !!maskPlan}
                    onDraft={setPictureDraft} seek={time=>{framingCanvas.current?.pause();framingCanvas.current?.seek(time)}}
                    access={commandAccess('keyframes')} readback={() => loadHead('RANGE_READBACK')} onPreview={setKeyframePlan}
                    onAccepted={(base, hash, receipt, step) => trimHistory.recordEdit(base, hash, receipt,
                      step.definitionId === 'timeline.clip.picture-channels.set' ? 'picture animation' : isStill && clip && keyframeChangeSummary(clip, step).affectsEasing ? 'photo easing' : step.definitionId.split('.')[2] as KeyProperty)} />
                </>
              } : undefined}
              onSelectTrack={trackId => dispatch({ type: 'TRACK_SELECTED', trackId })}
              onRevisionChanged={async () => { await loadHead('CLIP_READBACK') }}
              onTransitionAccepted={defaultBranch ? trimHistory.recordEdit : undefined}
              onCutAccepted={defaultBranch ? trimHistory.recordEdit : undefined}
              onTrimAccepted={defaultBranch ? (base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'trim') : undefined}
              onRippleAccepted={defaultBranch ? (base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'ripple delete') : undefined}
              onTrimReadback={() => loadHead('CLIP_READBACK')} />}
          </MultiClipMove>
          {!historyRevision && <ShotRenditionEdit project={project.projectId} tenant={project.tenantId} head={editingHead}
            refId={defaultBranch ? undefined : editingBranch} tracks={tracks}
            disabled={loading || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('shot rendition')} readback={() => loadHead('RANGE_READBACK')}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'shot rendition')} />}
          {!historyRevision && <ReplaceVoiceoverEdit onDirty={setVoiceoverDirty} key={JSON.stringify([project.projectId, editingBranch])}
            project={project.projectId} refId={defaultBranch ? undefined : editingBranch} head={editingHead} tenant={project.tenantId} transitions={transitions}
            tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            disabled={!!picturePlan || !!audioCrossfadePlan || !!fadePlan || !!gainPlan || !!subtitlePlan || !!dissolvePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('replace voiceover')} readback={() => loadHead('RANGE_READBACK')} onPreview={setVoiceoverPlan}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'replace voiceover')} />}
          {defaultBranch && !historyRevision && <DissolveEdit audio transitions={transitions} key={JSON.stringify(['audio crossfade', project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            disabled={!!picturePlan || !!voiceoverPlan || !!dissolvePlan || !!fadePlan || !!gainPlan || !!subtitlePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('audio crossfade')} readback={() => loadHead('RANGE_READBACK')} onPreview={setAudioCrossfadePlan}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'audio crossfade')} />}
          {defaultBranch && !historyRevision && <GainEdit key={JSON.stringify(['gain', project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            disabled={rangeDenied || !!picturePlan || !!voiceoverPlan || !!audioCrossfadePlan || !!fadePlan || !!subtitlePlan || !!dissolvePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('gain')} readback={() => loadHead('RANGE_READBACK')} onPreview={setGainPlan}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'gain')} />}
          {defaultBranch && !historyRevision && <AudioFadeEdit key={JSON.stringify(['audio fades', project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            disabled={!!picturePlan || !!voiceoverPlan || !!audioCrossfadePlan || !!gainPlan || !!subtitlePlan || !!dissolvePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('audio fades')} readback={() => loadHead('RANGE_READBACK')} onPreview={setFadePlan}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'audio fades')} />}
          {!historyRevision && <div hidden={rangeDenied}><SubtitleEdit onDirty={setSubtitleDirty} key={JSON.stringify(['subtitle', project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} refId={defaultBranch ? undefined : editingBranch} editingFps={editingFps} cues={loadedProjection && loadedProjection === requestedProjection ? subtitles : []}
            disabled={rangeDenied || !!picturePlan || !!voiceoverPlan || !!audioCrossfadePlan || !!fadePlan || !!gainPlan || !!dissolvePlan || loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('subtitle')} readback={() => loadHead('RANGE_READBACK')} onPreview={setSubtitlePlan}
            onAccepted={(base, hash, receipt, step) => trimHistory.recordEdit(base, hash, receipt,
              step.definitionId === 'timeline.subtitle.cue.set' && step.parameters.animation ? 'subtitle animation' : 'subtitle')} /></div>}
          {defaultBranch && !historyRevision && (['roll', 'slip', 'slide'] as const).map(edit => <SourceRangeEdit edit={edit} key={JSON.stringify([edit, project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection === requestedProjection && loadedProjection ? tracks : []}
            disabled={loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess(edit)} readback={() => loadHead('RANGE_READBACK')}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, edit)} />)}
          {defaultBranch && <ClipClipboard key={JSON.stringify([project.workspaceId, project.tenantId, project.projectId, editingBranch])}
            head={editingHead} tenant={project.tenantId} tracks={loadedProjection && loadedProjection === requestedProjection ? tracks : []}
            playhead={keyframePlayhead} visible={!historyRevision}
            disabled={loading || state.phase.kind === 'Unavailable' || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            onRippleAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'ripple insert')}
            access={commandAccess('paste')} readback={() => loadHead('PASTE_READBACK')} />}

          {(videoCutSelection || historyRevision) && <CutSuggestionReview key={'suggestions:' + cutScope + ':' + (historyRevision ?? '')}
            historical={!!historyRevision} head={historyRevision ? historicalLabelView?.head ?? null : editingHead}
            disabled={cutSelectionLocked}
            timeline={historyRevision ? historicalLabelView?.timeline ?? null : verifiedSuggestionProjection?.timeline ?? null}
            snapshotRejected={historyRevision ? (!historicalLabelView?.timeline && (historicalLabelView !== null || historicalLabelsError === historicalLabelScope))
              : suggestionSnapshotRejected}
            onReloadSnapshot={() => historyRevision ? setProjectionReload(previous => previous + 1) : void loadHead()}
            onClear={() => setLocatedSuggestion(null)}
            onBatchCuts={!historyRevision && defaultBranch ? suggestionBatch.setTransitions : undefined}
            onLocate={(suggestion, basis) => {
              setLocatedSuggestion(null)
              if (!editingHead || !project.tenantId || !verifiedSuggestionProjection) throw new Error('Load a verified saved revision first.')
              const target = locateCutSuggestion(suggestion, editingHead, project.tenantId, videoCuts, transitions)
              if (!selectVideoCut(target.cutKey)) throw new Error('The cut selection is currently locked.')
              setDurationChoice(null)
              setLocatedSuggestion({ scope: cutScope, projection: verifiedSuggestionProjection.identity,
                target: { ...target, basis, visit: ++suggestionVisit.current } })
              requestAnimationFrame(() => document.getElementById(cutInspectorId)?.scrollIntoView?.({ block: 'nearest' }))
            }} />}
          {defaultBranch && !historyRevision && editingHead && project.tenantId && verifiedSuggestionProjection && <RoughCutSourcePreflight
            key={JSON.stringify([project.tenantId, editingHead.projectId, editingHead.revisionId, editingHead.contentHash])}
            pin={{ projectId: editingHead.projectId, baseRevisionId: editingHead.revisionId, baseContentHash: editingHead.contentHash }}
            timeline={verifiedSuggestionProjection.timeline} onLocate={clip => {
              setFocusClipId(clip.clipId)
              setFocusClipVisit(visit => visit + 1)
              dispatch({ type: 'TRACK_SELECTED', trackId: clip.trackId })
              framingCanvas.current?.pause()
              framingCanvas.current?.seek(clip.time)
            }} />}
          {defaultBranch && !historyRevision && editingHead && project.tenantId && <CreativeProposalPanel exit={proposalExit}
            onReadAccess={allowed => {
              if (!allowed) setSubtitleDenied(true)
              else if (subtitleDenied) {
                setProjectionReload(previous => previous + 1)
                setSubtitleDenied(false)
              }
            }}
            transport={verifiedSuggestionProjection && viewedRevision === editingHead.revisionId && !selectionPending && !reviewing && !before ? framingCanvas : undefined}
            drawCandidate={setRecipePreview} key={JSON.stringify(['shared-proposals',cutScope,editorSession])} head={editingHead} tenant={project.tenantId} timeline={verifiedSuggestionProjection?.timeline ?? null}
            disabled={!verifiedSuggestionProjection || clipWriteLocked || state.phase.kind === 'Unavailable'} access={commandAccess('shared proposal')}
            readback={() => loadHead('CREATIVE_RECIPE_READBACK')}
            accepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'shared proposal')} />}
          {defaultBranch && !historyRevision && editingHead && project.tenantId && verifiedSuggestionProjection && <CreativeRecipePanel
            drawCandidate={setRecipePreview} key={'creative-recipe:' + batchScope} head={editingHead} tenant={project.tenantId} timeline={verifiedSuggestionProjection.timeline}
            disabled={clipWriteLocked || state.phase.kind === 'Unavailable'} access={commandAccess('creative recipe')}
            readback={() => loadHead('CREATIVE_RECIPE_READBACK')}
            accepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'creative recipe')} />}
          {defaultBranch && !historyRevision && editingHead && project.tenantId && verifiedSuggestionProjection && <EditorialTemplatePanel
            key={'editorial-template:' + batchScope} head={editingHead} tenant={project.tenantId}
            pin={{ projectId: editingHead.projectId, baseRevisionId: editingHead.revisionId, baseContentHash: editingHead.contentHash }}
            timeline={verifiedSuggestionProjection.timeline}
            disabled={clipWriteLocked || state.phase.kind === 'Unavailable'}
            onStageCuts={suggestionBatch.stageCutProposals}
            access={commandAccess('editorial template')} readback={() => loadHead('EDITORIAL_TEMPLATE_READBACK')}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'editorial template')} />}
          {defaultBranch && !historyRevision && editingHead && <EditSuggestionBatch key={'batch:' + batchScope}
            head={editingHead} tenant={project.tenantId} review={suggestionBatch}
            disabled={clipWriteLocked || state.phase.kind === 'Unavailable' || !verifiedSuggestionProjection}
            access={commandAccess('suggestion batch')} readback={() => loadHead('SUGGESTION_BATCH_READBACK')}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'suggestion batch')} />}

        </Panel>
        {!defaultBranch && !historyRevision && <p>Source insertion is available on main.</p>}
        {defaultBranch && !historyRevision && <><Panel title="Add media clip" className="ff-operation-panel cut-bin">
          <SourceBrowser workspace={project.workspaceId} tenantId={project.tenantId} project={project.projectId}
            review={{ tenant: project.tenantId, head: editingHead, tracks, aspect: aspectRatio.numerator / aspectRatio.denominator,
              disabled: loading || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection,
              onPictureDirty:setPictureDirty, access: commandAccess('picture update'), readback: () => loadHead('RANGE_READBACK'),
              onAccepted: (base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'picture update') }}
            onSelect={(source, streamId) => {
            const selectedTrack = tracks.find(track => track.trackId === state.presentation.selectedTrackId)
            const selectedStream = source.streams.find(item => streamId ? item.streamId === streamId : item.kind === selectedTrack?.type)
            const stream = selectedStream ?? source.streams.find(item => item.kind === 'VIDEO') ?? source.streams[0]
            const duration = stream.stillImageAspect ? { numerator: 4n, denominator: 1n }
              : parseRational(stream.duration) ?? { numerator: 0n, denominator: 1n }
            const start = parseRational(appendStart) ?? { numerator: 0n, denominator: 1n }
            const preferred = selectedTrack?.type === stream.kind ? selectedTrack : tracks.find(track => track.type === stream.kind)
            setPhotoSource(stream.stillImageAspect ? { tenant: project.tenantId, project: project.projectId, artifact: source.artifactId, stream: stream.streamId,
              digest: source.contentDigest, aspect: stream.stillImageAspect } : null)
            const clipId = `clip-${crypto.randomUUID()}`
            pendingSourceTrack.current = preferred ? null : { clipId, kind: stream.kind }
            setFields({ trackId: preferred?.trackId ?? '', clipId,
              mediaAssetId: source.mediaAssetId, mediaStreamId: stream.streamId, artifactId: source.artifactId,
              contentDigest: source.contentDigest, sourceStart: '0', sourceEnd: formatRational(duration),
              timelineStart: formatRational(start), timelineEnd: formatRational(add(start, duration)),
              rateNumerator: '1', rateDenominator: '1', direction: 'FORWARD' })
            setStableCommandId(null); setConfirmed(false); dispatch({ type: 'ROLLBACK_DRAFT' })
          }} />
          {!project.tenantId ? <div className="ff-operation-notice ff-operation-notice--danger" role="alert"><strong>TENANT CONTEXT UNAVAILABLE</strong><p>The authenticated Workspace projection did not supply a tenant. Preview and apply remain disabled.</p></div> : null}
          <form onSubmit={event => { event.preventDefault(); if (!fitPhoto) void preview() }}>
            <fieldset disabled={commandOwner !== null || !state.server.head || !project.tenantId
              || state.phase.kind === 'PendingPreview' || state.phase.kind === 'PendingApply'}>
              <legend>Canonical source and placement pins</legend>
              <div className="ff-operation-fields">{fieldLabels.map(([key, label]) => <label key={key}><span>{label}</span><Input value={fields[key]} onChange={changeField(key)} autoComplete="off"
                list={key === 'trackId' ? 'nle-track-options' : undefined} /></label>)}<label><span>Direction</span><select value={fields.direction} onChange={changeField('direction')}><option value="">Select direction</option><option value="FORWARD">Forward</option><option value="REVERSE">Reverse</option></select></label></div>
              <datalist id="nle-track-options">{tracks.map(track =>
                <option key={track.trackId} value={track.trackId}>{track.name} · {track.type}</option>)}</datalist>
              {formError ? <p className="ff-form-error" role="alert">{formError}</p> : null}
              <div className="ff-operation-actions">{!fitPhoto && <Button type="submit" variant="primary">Preview operation</Button>}<Button type="button" onClick={() => { setFields(emptyFields); setStableCommandId(null); setConfirmed(false); dispatch({ type: 'ROLLBACK_DRAFT' }) }}>Discard draft</Button></div>
            </fieldset>
          </form>
          {fitPhoto && <ConfirmedClipEdit edit="photo placement"
            head={editingHead} tenant={project.tenantId}
            disabled={loading || clipWriteLocked || !loadedProjection || loadedProjection !== requestedProjection}
            access={commandAccess('photo placement')} readback={() => loadHead('RANGE_READBACK')}
            inputIdentity={JSON.stringify([fields, aspectRatio, fitPhoto.aspect])}
            draft={() => {
              if (!editingHead) throw new Error('Saved timeline required.')
              const parameters = clipParameters(fields)
              if (!tracks.some(track => track.type === 'VIDEO' && track.trackId === parameters.trackId)) {
                throw new Error('Choose a video track for the photo.')
              }
              return { steps: photoPlacement(parameters, fitPhoto.aspect, aspectRatio),
                ranges: ['Place ' + parameters.clipId + ' at ' + parameters.timelineStart + ' – ' + parameters.timelineEnd
                  + ' s and fit the original photo to the output canvas.'] }
            }}
            onAccepted={(base, hash, receipt) => trimHistory.recordEdit(base, hash, receipt, 'photo placement')}>
            <p>The original JPEG will be fitted to the output canvas at its native proportions.</p>
          </ConfirmedClipEdit>}
          {!fitPhoto && state.draft.preview && state.draft.command ? <section className="ff-operation-preview" aria-label="Server operation preview">
            <h3>Server preview</h3>
            <section aria-label="Frontend-known canonical operation metadata">
              <h4>Frontend-known canonical operation metadata</h4>
              <p>Definition and presentation version are not echoed response fields; the preview discriminator is locally known and response-validated.</p>
              <PropertyRow label="Operation definition"><code>{ADD_MEDIA_CLIP_DEFINITION}</code></PropertyRow>
              <PropertyRow label="Presentation version"><code>{ADD_MEDIA_CLIP_PRESENTATION_VERSION}</code></PropertyRow>
              <PropertyRow label="Preview discriminator"><code>{ADD_MEDIA_CLIP_PREVIEW_OPERATION}</code></PropertyRow>
            </section>
            <FrozenDraft draft={state.draft.command} />
            <PropertyRow label="Plan digest"><code>{state.draft.preview.planDigest}</code></PropertyRow>
            <PropertyRow label="Candidate hash"><code>{state.draft.preview.candidateContentHash}</code></PropertyRow>
            <PreviewList title="Expected changes" items={state.draft.preview.expectedChanges} />
            <PreviewList title="Validation" items={state.draft.preview.validation} />
            <PreviewList title="Capability requirements" items={state.draft.preview.capabilityRequirements} />
            <PreviewList title="Warnings" items={state.draft.preview.warnings} />
            <PreviewList title="Failures" items={state.draft.preview.failures} />
            <p>The server will replan this exact draft at apply using the opaque plan digest. A changed plan fails closed and requires a new preview.</p>
            <label className="ff-confirm"><input type="checkbox" checked={confirmed} onChange={event => setConfirmed(event.target.checked)} disabled={commandOwner !== null || !previewReady} /> I confirm this exact frozen draft, complete server preview, and opaque plan digest.</label>
            <Button variant="primary" disabled={commandOwner !== null || !previewReady || !confirmed || !stableCommandId || state.phase.kind === 'PendingApply'} onClick={() => void apply()}>Confirm and apply</Button>
          </section> : null}
          {(state.phase.kind === 'StaleBase' || state.phase.kind === 'Conflict') ? <Button disabled={revisionSelectionLocked} onClick={() => void loadHead()}>Reload HEAD for re-preview</Button> : null}
        </Panel>
        </>}
        {!historyRevision && <Panel title="Render and delivery" className="ff-operation-panel">
          {projectionError && <p role="alert">{projectionError}</p>}
          <NleRenderPanel version={editingBranch} fps={exportFps} setFps={setExportFps} head={projectionError || loading || !loadedProjection || loadedProjection !== requestedProjection ? null : editingHead} aspectRatio={aspectRatio} timelineEndMillis={Math.ceil(
            1000 * toSeconds(parseRational(appendStart) ?? { numerator: 0n, denominator: 1n })
          )} />
        </Panel>}
        <Panel title="Server semantic comparison" className="ff-nle-diff-panel"><SemanticDiff comparison={state.server.comparison} actionFilter={state.presentation.comparisonActionFilter} onActionFilterChange={action => dispatch({ type: 'COMPARISON_FILTER_CHANGED', action })} /></Panel>
      </div>
    </>
  )
}
