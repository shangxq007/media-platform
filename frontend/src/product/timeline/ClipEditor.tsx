import { subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { createPortal } from 'react-dom'
import { aspectLabel, type CompositionAspectRatio } from '../../contracts/app/composition-aspect'
import { COMPOSITION_PRESETS, customCompositionAspect } from './composition-raster'
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent as ReactKeyboardEvent, type PointerEvent as ReactPointerEvent, type ReactNode } from 'react'
import { FormalRenderAPI, type ClipEdit } from '../../api/formal-render'
import { cutTrackLabel, IDENTITY_VIDEO_EFFECT, projectSnapshotJson, type ProjectedClip, type ProjectedAudioRoute, type ProjectedTrack, type ProjectedTransition, type SharedTransitionCut, type ProjectedVideoEffect } from './timeline-projection'
import { readEditingBranch } from '../../api/app/timeline-query.gateway'
import { projectId } from './types'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import { Button, Input } from '../../components/design-system'
import { useProjectContext } from '../../foundation/projectContext'
import {
  add, clampTrimDelta, compare, formatRational, parseRational, pixelsToDelta, projectTrim, subtract, toSeconds,
  type ClipGeometry, type Rational, type TrimEdge, ZERO,
} from './trim'
import { describeMove, draggedStart, projectMove } from './move'
import { DRAG_THRESHOLD_PX, TIMELINE_PIXELS_PER_SECOND, movePlacement, nearestSnap, shiftedRange, snapDescription, snapTargets, type SnapMatch } from './snapping'
import type { MultiMoveGesture } from './MultiClipMove'
import type { TransitionCutSelection } from './DissolveEdit'
import { TransitionDurationHandle, type TransitionDurationEdit } from './TransitionDurationHandle'

interface Props {
  fps?: number
  pixels?: number
  timelineDock?: HTMLDivElement | null
  locks?: readonly string[]
  onLock?: (id: string) => void
  onSeek?: (at: Rational) => void
  exactTime?: Rational
  head: CanonicalHeadReference | null
  historicalRevisionId?: string
  editingBranch?: string
  trimAccess?: EditorCommandAccess
  onDraft?: (hasDraft: boolean) => void
  onWriteLock?: (locked: boolean) => void
  onRevisionChanged: () => Promise<void>
  onTrimAccepted?: (base: string, hash: string, accepted: { revisionId: string; contentHash: string }) => void
  onCutAccepted?: (base: string, hash: string, receipt: {revisionId: string; contentHash: string},
    kind: 'move' | 'delete' | 'split' | 'audio mix' | 'effect') => void
  onRippleAccepted?: Props['onTrimAccepted']
  onTransitionAccepted?: (base: string, hash: string, accepted: { revisionId: string; contentHash: string },
    kind: 'dissolve' | 'transition removal') => void
  onTrimReadback?: () => Promise<CanonicalHeadReference | undefined>
  focusClipId?: string | null
  focusClipVisit?: number
  playhead?: number
  snap?: boolean
  snapPlayhead?: Rational | null
  multiMove?: MultiMoveGesture
  selectedTrackId?: string | null
  onSelectTrack?: (trackId: string) => void
  renderKeyframes?: (selectedClipId: string) => ReactNode
  videoCutSelection?: TransitionCutSelection
  transitionDurationEdit?: TransitionDurationEdit
  cutInspector?: ReactNode
}

/** Horizontal scale of the trim strip: one second of timeline occupies this many pixels. */
export const TRIM_PIXELS_PER_SECOND = TIMELINE_PIXELS_PER_SECOND

const CUT_MARKER_SIZE = 24
const CUT_MARKER_TOP = 41
const CUT_MARKER_ROW_PITCH = 28


function cutMarkerLayout(cuts: readonly SharedTransitionCut[], pixels: number) {
  const CUT_MARKER_SPAN = { numerator: BigInt(CUT_MARKER_SIZE), denominator: BigInt(pixels) }
  const occupied: Rational[] = []
  // The projection supplies cuts in chronological order within this track.
  const markers = cuts.map(cut => {
    const free = occupied.findIndex(end => compare(end, cut.time) <= 0)
    const row = free === -1 ? occupied.length : free
    occupied[row] = add(cut.time, CUT_MARKER_SPAN)
    return { cut, top: CUT_MARKER_TOP + row * CUT_MARKER_ROW_PITCH }
  })
  return { markers, minHeight: occupied.length ? CUT_MARKER_TOP + (occupied.length - 1) * CUT_MARKER_ROW_PITCH + CUT_MARKER_SIZE + 3 : 46 }
}

interface PendingTrim { edge: TrimEdge; delta: Rational; match?: SnapMatch }
interface PreviewedTrim extends PendingTrim { digest: string; command: ClipEdit }
interface ClipAttempt { command: ClipEdit; label: string }
interface ConfirmedPlacement extends ClipAttempt {
  digest: string
  tenantId: string
  projectId: string
  success: (revision: string) => string
}
interface RipplePreview {
  context: string
  attempt: ConfirmedPlacement
  shift: string
  moved: readonly string[]
}
type RetryClip = ConfirmedPlacement
interface AcceptedClip {
  attempt: ConfirmedPlacement
  receipt: { revisionId: string; contentHash: string }
}
interface ConfirmedTrim { command: ClipEdit; digest: string; tenantId: string; projectId: string }



type EditorClip = ClipGeometry & Pick<ProjectedClip, 'artifactId' | 'contentDigest' | 'mediaStreamId'>

function geometryOf(clips: readonly ProjectedClip[]): EditorClip[] {
  return clips.map(clip => ({
    clipId: clip.clipId, trackId: clip.trackId, start: clip.start, end: clip.end,
    sourceStart: clip.sourceStart, sourceEnd: clip.sourceEnd, rate: clip.rate,
    artifactId: clip.artifactId, contentDigest: clip.contentDigest, mediaStreamId: clip.mediaStreamId,
  }))
}

export function ClipEditor({ timelineDock, fps = 24, pixels: pixelsPerSecond = TRIM_PIXELS_PER_SECOND, locks = [], onLock, onSeek, exactTime, head, historicalRevisionId, onRevisionChanged, onTrimReadback, onTrimAccepted, onCutAccepted, onRippleAccepted, onTransitionAccepted, focusClipId = null, focusClipVisit, playhead = 0,
  selectedTrackId, onSelectTrack, renderKeyframes, videoCutSelection, transitionDurationEdit, cutInspector, snap = false, snapPlayhead = null, multiMove, editingBranch = 'main', onDraft, onWriteLock, trimAccess }: Props) {
  const project = useProjectContext()
  const trimOnly = editingBranch !== "main"
  const [formChanged, setFormChanged] = useState(false)
  const [aspectRatio, setAspectRatio] = useState<CompositionAspectRatio | null>(null)
  const [aspectWidth, setAspectWidth] = useState('')
  const [aspectHeight, setAspectHeight] = useState('')
  const viewedRevisionId = historicalRevisionId ?? head?.revisionId
  const snapshotScope = JSON.stringify([project.workspaceId, project.tenantId, project.projectId, editingBranch,
    viewedRevisionId, historicalRevisionId ? null : head?.contentHash])
  const [tracks, setTracks] = useState<readonly ProjectedTrack[]>([])
  const [audioRoutes, setAudioRoutes] = useState<readonly ProjectedAudioRoute[]>([])
  const [effects, setEffects] = useState<Record<string, ProjectedVideoEffect>>({})
  const [transitions, setTransitions] = useState<readonly ProjectedTransition[]>([])
  const [destinationTrackId, setDestinationTrackId] = useState('')
  const trackCommands = useRef<Partial<Record<'VIDEO' | 'AUDIO', { revision: string; id: string }>>>({})
  const [{ scope: loadedScope, rows: clips }, setClipGeometry] = useState<{ scope: string | null; rows: EditorClip[] }>({
    scope: null, rows: [],
  })
  const [selected, setSelected] = useState('')
  const [audioGain, setAudioGain] = useState(1)
  const [audioMute, setAudioMute] = useState(false)
  const [audioPan, setAudioPan] = useState(0)
  const [brightness, setBrightness] = useState(0)
  const [contrast, setContrast] = useState(1)
  const [saturation, setSaturation] = useState(1)
  const [grayscale, setGrayscale] = useState(false)
  const [fadeIn, setFadeIn] = useState(0)
  const [fadeOut, setFadeOut] = useState(0)
  const [blur, setBlur] = useState(0)
  const [effectEnabled, setEffectEnabled] = useState(true)
  const [transitionId, setTransitionId] = useState('')
  const [incomingClipId, setIncomingClipId] = useState('')
  const [transitionDuration, setTransitionDuration] = useState('1/1')
  const [type, setType] = useState<Exclude<ClipEdit['type'], 'RIPPLE_DELETE_CLIP'>>('MOVE_CLIP')
  const [delta, setDelta] = useState('1/4')
  const [absolute, setAbsolute] = useState(false)
  const [edge, setEdge] = useState<TrimEdge>('END')
  const [splitTime, setSplitTime] = useState('')
  const [pending, setPending] = useState<PendingTrim | null>(null)
  const [previewed, setPreviewed] = useState<PreviewedTrim | null>(null)
  const [busy, setBusyState] = useState(false)
  const busyRef = useRef(false)
  function setBusy(value: boolean) {
    busyRef.current = value
    setBusyState(value)
  }
  const [message, setMessage] = useState('')
  const [actionFailed, setActionFailed] = useState(false)
  const [acceptedReadback, setAcceptedReadback] = useState<AcceptedClip | null>(null)
  const [ripplePreview, setRipplePreview] = useState<RipplePreview | null>(null)
  const rippleRequest = useRef<symbol | null>(null)
  const [retryCommand, setRetryCommandState] = useState<RetryClip | null>(null)
  const retryCommandRef = useRef<RetryClip | null>(null)
  function setRetryCommand(value: RetryClip | null) {
    retryCommandRef.current = value
    setRetryCommandState(value)
  }
  // A confirmed trim exclusively owns its frozen request until acknowledgement, rejection or explicit discard.
  const [confirmedTrim, setConfirmedTrimState] = useState<ConfirmedTrim | null>(null)
  const confirmedTrimRef = useRef<ConfirmedTrim | null>(null)
  function setConfirmedTrim(value: ConfirmedTrim | null) {
    confirmedTrimRef.current = value
    setConfirmedTrimState(value)
  }
  const trimBlocked = trimAccess?.blocked ?? false
  const writeBlocked = busy || confirmedTrim !== null || trimBlocked
  const placementLocked = locks.includes(clips.find(c => c.clipId === selected)?.trackId ?? '')
  const editsDisabled = writeBlocked || retryCommand !== null || acceptedReadback !== null
  const canRetry = () => !busyRef.current && confirmedTrimRef.current === null && trimAccess?.canStart() !== false
  const canEdit = () => canRetry() && retryCommandRef.current === null && acceptedReadback === null
  const active = clips.find(clip => clip.clipId === selected) ?? null
  const rippleContext = head && !historicalRevisionId && !trimOnly && project.tenantId
    && active && loadedScope === snapshotScope ? JSON.stringify([snapshotScope, active.clipId]) : null
  const visibleRipple = ripplePreview?.context === rippleContext ? ripplePreview : null
  useLayoutEffect(() => {
    setRipplePreview(null)
    // Invalidate at commit, including a scope or selection round trip while a preview is pending.
    return () => { rippleRequest.current = null }
  }, [rippleContext])
  useEffect(() => {
    onWriteLock?.(busy || confirmedTrim !== null || retryCommand !== null)
    return () => onWriteLock?.(false)
  }, [busy, confirmedTrim, retryCommand, onWriteLock])
  useEffect(() => setFormChanged(false), [head?.revisionId])

  const keys = useRef<Record<string, string>>({})
  const generation = useRef(0)
  const trimDrag = useRef<{ clip: ClipGeometry; edge: TrimEdge; x: number; pointer: number } | null>(null)
  const moveDrag = useRef<{ clip: ClipGeometry; x: number; pointer: number } | null>(null)
  const groupPointer = useRef<number | null>(null)
  const [moving, setMoving] = useState<{ clipId: string; start: Rational; match?: SnapMatch } | null>(null)
  const multiFeedback = multiMove?.feedback
  const placementScope = JSON.stringify([locks, multiMove?.ids, snapshotScope, pixelsPerSecond])
  const gestureEpoch = useRef(0)
  useEffect(() => setDestinationTrackId(''), [selected, head?.revisionId])
  const currentSnap = pending?.match ?? moving?.match ?? multiFeedback?.match
  const invalidateGroup = multiMove?.invalidate
  const retireGesture = useCallback(() => {
    invalidateGroup?.()
    gestureEpoch.current++
    trimDrag.current = null; moveDrag.current = null; groupPointer.current = null
    setPending(null); setPreviewed(null); setMoving(null)
  }, [invalidateGroup])
  useLayoutEffect(() => subscribeOidcSessionRetirement(retireGesture), [retireGesture])
  useLayoutEffect(() => {
    retireGesture()
    return () => { gestureEpoch.current++ }
  }, [retireGesture, trimBlocked, placementScope])

  // Retire the previous intent before capturing the new pointer. Selecting
  // its target on press is part of the gesture, not a later selection change.
  function chooseClip(id: string) {
    if (id === selected) return
    retireGesture()
    setSelected(id)
  }
  useEffect(() => {
    onDraft?.(formChanged || pending !== null || previewed !== null || moving !== null || !!multiFeedback || !!visibleRipple)
    return () => onDraft?.(false)
  }, [onDraft, formChanged, pending, previewed, moving, multiFeedback, visibleRipple])

  async function refresh() {
    const owned = ++generation.current
    if (!viewedRevisionId) { setAspectRatio(null); setTracks([]); setAudioRoutes([]); setEffects({}); setTransitions([]); setClipGeometry({ scope: null, rows: [] }); setSelected(''); return }
    try {
      const snapshot = await FormalRenderAPI.snapshot(project.projectId, viewedRevisionId)
      const projection = projectSnapshotJson(snapshot.canonicalTimelineJson)
      const rows = geometryOf(projection.clips)
      if (owned !== generation.current) return
      setAspectRatio(projection.compositionAspectRatio)
      setAspectWidth(String(projection.compositionAspectRatio.numerator))
      setAspectHeight(String(projection.compositionAspectRatio.denominator))
      setTracks(projection.tracks)
      setAudioRoutes(projection.audioRoutes)
      setEffects(Object.fromEntries(projection.clips.map(clip => [clip.clipId, clip.effect])))
      setTransitions(projection.transitions)
      setClipGeometry({ scope: snapshotScope, rows })
      setSelected(current => rows.some(row => row.clipId === current) ? current : rows[0]?.clipId ?? '')
    } catch (error) {
      if (owned === generation.current) {
        setAspectRatio(null); setTracks([]); setAudioRoutes([]); setEffects({}); setTransitions([]); setClipGeometry({ scope: null, rows: [] }); setActionFailed(true)
        setMessage(error instanceof Error ? error.message : 'Clip readback failed.')
      }
    }
  }

  useEffect(() => { void refresh(); return () => { generation.current += 1 } }, [snapshotScope])
  useEffect(() => { setPending(null); setPreviewed(null); setMoving(null); setRetryCommand(null) }, [head?.revisionId, head?.contentHash])
  useEffect(() => { setRetryCommand(null); setPreviewed(null); setPending(null) }, [project.tenantId, project.projectId])
  useLayoutEffect(() => {
    if (focusClipId && clips.some(clip => clip.clipId === focusClipId)) chooseClip(focusClipId)
  }, [focusClipId, focusClipVisit, clips])
  useEffect(() => { setMessage(''); setActionFailed(false); keys.current = {} }, [project.projectId])

  const activeTrack = tracks.find(track => track.trackId === active?.trackId)
  const activeAudioRoute = audioRoutes.find(route => route.trackId === active?.trackId && route.clipId === active?.clipId) ?? null
  useEffect(() => {
    setAudioGain(activeAudioRoute?.gain ?? 1)
    setAudioMute(activeAudioRoute?.mute ?? false)
    setAudioPan(activeAudioRoute?.pan ?? 0)
  }, [active?.clipId, activeAudioRoute?.gain, activeAudioRoute?.mute, activeAudioRoute?.pan, head?.revisionId])
  const activeEffect = active ? effects[active.clipId] ?? IDENTITY_VIDEO_EFFECT : IDENTITY_VIDEO_EFFECT
  useEffect(() => {
    setBrightness(activeEffect.brightness); setContrast(activeEffect.contrast)
    setSaturation(activeEffect.saturation); setGrayscale(activeEffect.grayscale)
    setFadeIn(activeEffect.fadeInSeconds); setFadeOut(activeEffect.fadeOutSeconds)
    setBlur(activeEffect.blurRadiusPixels ?? 0)
    setEffectEnabled(activeEffect.enabled)
    setTransitionId(active ? `transition-${active.clipId}` : '')
    setIncomingClipId('')
  }, [active?.clipId, activeEffect.brightness, activeEffect.contrast, activeEffect.saturation,
    activeEffect.grayscale, activeEffect.fadeInSeconds, activeEffect.fadeOutSeconds,
    activeEffect.enabled, activeEffect.blurRadiusPixels, head?.revisionId])
  const projection = active && pending ? projectTrim(active, pending.edge, pending.delta) : null

  function commandIdFor(clipId: string, kind: string, deltaValue: Rational, edgeValue?: TrimEdge): string {
    const fingerprint = JSON.stringify([project.projectId, clipId, kind, edgeValue ?? null,
      formatRational(deltaValue), head?.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    return keys.current[fingerprint]
  }

  function beginTrim(clip: ClipGeometry, trimEdge: TrimEdge, event: ReactPointerEvent<HTMLSpanElement>) {
    event.stopPropagation()
    if (!head || !canEdit() || trimDrag.current || moveDrag.current || groupPointer.current !== null) return
    event.preventDefault() // Do not start a native text drag after moving or canceling an edge.
    retireGesture()
    setSelected(clip.clipId); setType('TRIM_CLIP')
    setPreviewed(null); setMessage(''); setActionFailed(false)
    trimDrag.current = { clip, edge: trimEdge, x: event.clientX, pointer: event.pointerId }
    setPending({ edge: trimEdge, delta: ZERO })
    event.currentTarget.focus({ preventScroll: true })
    event.currentTarget.setPointerCapture?.(event.pointerId)
  }

  function trimPlacement(drag: NonNullable<typeof trimDrag.current>, x: number): PendingTrim | null {
    const { clip, edge } = drag
    const pixels = x - drag.x
    if ((edge === 'START' ? pixels : -pixels) <= 0) return null
    const match = snap && !trimOnly ? nearestSnap(
      [{ time: edge === 'START' ? clip.start : clip.end, label: clip.clipId + (edge === 'START' ? ' start' : ' end') }],
      snapTargets(clips, clip.trackId, new Set([clip.clipId]), snapPlayhead), pixels, pixelsPerSecond) : undefined
    const delta = match
      ? edge === 'START' ? match.delta : subtract(ZERO, match.delta)
      : clampTrimDelta(clip, pixelsToDelta(pixels, pixelsPerSecond))
    return { edge, delta, match }
  }

  function moveTrim(event: ReactPointerEvent<HTMLSpanElement>) {
    event.stopPropagation()
    const drag = trimDrag.current
    if (drag?.pointer !== event.pointerId || !drag || !canEdit()) return
    setPending(trimPlacement(drag, event.clientX))
  }

  function cancelTrimDrag(event?: ReactPointerEvent<HTMLSpanElement>) {
    event?.stopPropagation()
    if (!trimDrag.current || (event && event.pointerId !== trimDrag.current.pointer)) return
    trimDrag.current = null
    setPending(null)
    setPreviewed(null)
  }

  function nudgeTrim(event: ReactKeyboardEvent, clip: ClipGeometry, side: TrimEdge) {
    if (event.key !== 'ArrowRight' && event.key !== 'ArrowLeft') return
    event.preventDefault()
    if (!canEdit() || !Number.isSafeInteger(fps) || fps < 1 || locks.includes(clip.trackId)) return
    const inward = (event.key === 'ArrowRight') === (side === 'START')
    const previous = selected === clip.clipId && pending?.edge === side ? pending.delta : ZERO
    const next = add(previous, { numerator: inward ? 1n : -1n, denominator: BigInt(fps) })
    retireGesture()
    setSelected(clip.clipId); setType('TRIM_CLIP'); setEdge(side)
    if (compare(next, ZERO) <= 0) { void cancelTrim(); return }
    const proposed = projectTrim(clip, side, next)
    if (!proposed.valid) { setPreviewed(null); setPending(null); setActionFailed(true); setMessage('Keep at least one sample inside both clip boundaries.'); return }
    void previewTrim(side, next, undefined, clip)
  }

  async function endTrim(event: ReactPointerEvent<HTMLSpanElement>) {
    event.stopPropagation()
    const drag = trimDrag.current
    if (!drag || drag.pointer !== event.pointerId) return
    trimDrag.current = null
    if (Math.abs(event.clientX - drag.x) < DRAG_THRESHOLD_PX || !canEdit()) { setPending(null); return }
    const draft = trimPlacement(drag, event.clientX)
    if (!draft || compare(draft.delta, ZERO) <= 0) {
      setPending(null); setPreviewed(null)
      setMessage('Only shortening is supported. Drag the start right or the end left.')
      return
    }
    setPending(draft)
    if (draft.match) {
      const projected = projectTrim(drag.clip, draft.edge, draft.delta)
      if (!projected.valid) return
    }
    await previewTrim(draft.edge, draft.delta, draft.match, drag.clip)
  }

  async function cancelTrim() {
    if (busyRef.current) return
    trimDrag.current = null
    setPending(null); setPreviewed(null); setActionFailed(false)
    if (!confirmedTrimRef.current) {
      setMessage('Trim preview discarded. No revision was written.')
      return
    }
    setBusy(true)
    let refreshed = false
    try {
      if (onTrimReadback) refreshed = Boolean(await onTrimReadback())
      else { await onRevisionChanged(); refreshed = true }
    } catch {
      // Discard is explicit even if the branch cannot be read back.
    } finally {
      setActionFailed(!refreshed)
      setMessage('Trim retry discarded. The request may already have been applied.'
        + (refreshed ? '' : ' Reload the branch to refresh its current head.'))
      setConfirmedTrim(null)
      trimAccess?.release()
      setBusy(false)
    }
  }

  async function previewTrim(trimEdge: TrimEdge, deltaValue: Rational, match?: SnapMatch, clip: ClipGeometry | null = active) {
    if (!head || !project.tenantId || !clip || !canEdit()) return
    setPreviewed(null); setRetryCommand(null)
    if (compare(deltaValue, { numerator: 0n, denominator: 1n }) <= 0) { setPending(null); return }
    setBusy(true); setMessage(''); setActionFailed(false)
    const epoch = gestureEpoch.current
    const commandId = commandIdFor(clip.clipId, 'TRIM_CLIP', deltaValue, trimEdge)
    const command: ClipEdit = {
      type: 'TRIM_CLIP', refId: trimOnly ? editingBranch : undefined,
      baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      clipId: clip.clipId, delta: formatRational(deltaValue), edge: trimEdge, commandId,
    }
    try {
      const plan = await FormalRenderAPI.previewOperation(project.tenantId, project.projectId, command)
      if (epoch !== gestureEpoch.current || trimAccess?.canStart() === false) return
      setPreviewed({ digest: plan.batchDigest, edge: trimEdge, delta: deltaValue, match, command })
      setPending({ edge: trimEdge, delta: deltaValue, match })
      const projected = projectTrim(clip, trimEdge, deltaValue)
      setMessage(`Preview valid: source ${formatRational(projected.sourceStart)}s → ${formatRational(projected.sourceEnd)}s, `
        + `${toSeconds(projected.duration).toFixed(2)}s visible. Planned changes: ${plan.steps.flatMap(step => step.changes).length}.`)
    } catch (error) { if (epoch === gestureEpoch.current) handleFailure(error, 'Trim preview', null, false) }
    finally { setBusy(false) }
  }

  async function readCommandHead(command: ClipEdit) {
    if (!command.refId) return FormalRenderAPI.head(project.projectId)
    const result = await readEditingBranch(projectId(project.projectId), command.refId)
    if (!result.ok) throw new Error(result.message)
    return result.value.head
  }

  async function applyTrim() {
    if (!head || !project.tenantId || !active || !canEdit() || !previewed || placementLocked) return
    if (previewed.command.clipId !== active.clipId || previewed.command.baseRevisionId !== head.revisionId
        || previewed.command.baseContentHash !== head.contentHash) {
      setPreviewed(null); setActionFailed(true)
      setMessage('The timeline changed after the preview. Preview the trim again.')
      return
    }
    await submitConfirmedTrim({ command: previewed.command, digest: previewed.digest,
      tenantId: project.tenantId, projectId: project.projectId })
  }

  async function submitConfirmedTrim(attempt: ConfirmedTrim) {
    if (busyRef.current || (confirmedTrimRef.current && confirmedTrimRef.current !== attempt)
        || attempt.tenantId !== project.tenantId || attempt.projectId !== project.projectId
        || trimAccess?.claim() === false) return
    setConfirmedTrim(attempt)
    setBusy(true); setMessage(''); setActionFailed(false)
    let retainCommand = false
    try {
      const accepted = await FormalRenderAPI.applyConfirmedClip(attempt.tenantId, attempt.projectId, attempt.command, attempt.digest)
      setPending(null); setPreviewed(null)
      if (!trimOnly) onTrimAccepted?.(attempt.command.baseRevisionId, attempt.command.baseContentHash, accepted)
      try {
        const current = onTrimReadback ? await onTrimReadback() : await readCommandHead(attempt.command)
        if (!onTrimReadback) await onRevisionChanged()
        if (!current) throw new Error('Branch readback unavailable.')
        if (current.revisionId !== accepted.revisionId) {
          setMessage(`Trim applied at revision ${accepted.revisionId}. The branch is now at revision ${current.revisionId}.`)
        } else if (current.contentHash !== accepted.contentHash) {
          setActionFailed(true)
          setMessage(`Trim accepted at revision ${accepted.revisionId}. The current content hash could not be verified.`)
        } else {
          setMessage(`Trim applied at revision ${accepted.revisionId}.`)
        }
      } catch {
        setActionFailed(true)
        setMessage(`Trim accepted at revision ${accepted.revisionId}. Reload the branch to refresh its current head.`)
      }
    } catch (error) {
      const status = httpStatus(error)
      if (isUncertainOutcome(status)) {
        retainCommand = true
        setPending(null); setPreviewed(null); setActionFailed(true)
        showUnconfirmed('Trim', status)
      } else {
        handleFailure(error, 'Trim', null, false, false)
        if (status === 409 || status === 412) await onRevisionChanged()
      }
    } finally {
      if (!retainCommand) {
        setConfirmedTrim(null)
        trimAccess?.release()
      }
      setBusy(false)
    }
  }

  function retryTrim() {
    if (confirmedTrimRef.current) void submitConfirmedTrim(confirmedTrimRef.current)
  }

  async function applySimple() {
    if (!head || !project.tenantId || !selected || !canEdit()) return
    if (type === 'MOVE_CLIP' && multiMove?.ids.includes(selected)) {
      setActionFailed(true); setMessage('Clear the move selection before moving one linked clip.'); return
    }
    if (placementLocked || (type === 'MOVE_CLIP' && locks.includes(destinationTrackId))) {
      setActionFailed(true); setMessage('Unlock the source and destination tracks before moving.'); return
    }
    if (type === 'MOVE_CLIP' && destinationTrackId && !tracks.some(t =>
      t.trackId === destinationTrackId && t.trackId !== activeTrack?.trackId && t.type === activeTrack?.type)) {
      setActionFailed(true); setMessage('Select a compatible destination for this clip.'); return
    }
    const intent = { type, baseRevisionId: head.revisionId, baseContentHash: head.contentHash, clipId: selected,
      ...(type === 'DELETE_CLIP' ? {} : { delta }), ...(type === 'MOVE_CLIP' ? { absolute, ...(destinationTrackId ? { destinationTrackId } : {}) } : {}) }
    const fingerprint = JSON.stringify([project.projectId, intent])
    keys.current[fingerprint] ??= crypto.randomUUID()
    const command: ClipEdit = { ...intent, commandId: keys.current[fingerprint] } as ClipEdit
    await previewAndCommit(command, type === 'MOVE_CLIP' ? 'Move' : 'Delete',
      revision => 'Operation accepted at revision ' + revision + '.')
  }

  async function applyAudio() {
    if (!head || !project.tenantId || !active || !activeTrack || !canEdit()) return
    if (activeTrack.type !== 'AUDIO' && activeTrack.type !== 'VIDEO') return
    if (!Number.isFinite(audioGain) || audioGain < 0 || audioGain > 2) {
      setActionFailed(true); setMessage('Gain must be within 0.0–2.0.'); return
    }
    if (!Number.isFinite(audioPan) || audioPan < -1 || audioPan > 1) {
      setActionFailed(true); setMessage('Pan must be within -1.0–1.0.'); return
    }
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'AUDIO_MIX',
      audioGain, audioMute, audioPan, head.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    const command = { baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      trackId: active.trackId, clipId: active.clipId, gain: audioGain, mute: audioMute,
      pan: audioPan, commandId: keys.current[fingerprint] }
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const accepted = await FormalRenderAPI.applyAudioMix(project.tenantId, project.projectId, command)
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      onCutAccepted?.(head.revisionId, head.contentHash, accepted, 'audio mix')
      await onRevisionChanged()
      setMessage(`Audio mix applied at revision ${authoritative.revisionId}: gain ${audioGain.toFixed(2)}, mute ${audioMute ? 'on' : 'off'}, pan ${audioPan.toFixed(2)}.`)
    } catch (error) { handleFailure(error, 'Audio mix', null, true) }
    finally { setBusy(false) }
  }

  async function applyAspect(resolve: () => CompositionAspectRatio | Promise<CompositionAspectRatio>,
      input?: { artifactId: string; contentDigest: string; streamId: string }) {
    if (!head || !project.tenantId || !aspectRatio || !canEdit()) return
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const next = await resolve()
      if (aspectLabel(next) === aspectLabel(aspectRatio)) {
        setMessage('The composition already uses this exact ratio.')
        return
      }
      const fingerprint = JSON.stringify([project.projectId, head.revisionId, 'composition-aspect', next, input])
      keys.current[fingerprint] ??= crypto.randomUUID()
      const accepted = await FormalRenderAPI.setCompositionAspect(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
        aspectRatio: next, ...(input && { input }), commandId: keys.current[fingerprint] })
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      await onRevisionChanged()
      setMessage('Composition aspect ratio saved.')
    } catch (error) { handleFailure(error, 'Composition aspect ratio', null, true) }
    finally { setBusy(false) }
  }

  function matchSourceAspect() {
    if (!active || activeTrack?.type !== 'VIDEO' || !project.tenantId) return
    void applyAspect(async () => {
      try {
        return await FormalRenderAPI.sourceDisplayAspect(project.tenantId!, project.projectId,
          active.artifactId, active.contentDigest, active.mediaStreamId)
      } catch {
        throw new Error('Match Source unavailable for the selected stream.')
      }
    }, { artifactId: active.artifactId, contentDigest: active.contentDigest, streamId: active.mediaStreamId })
  }

  async function applyEffect() {
    if (!head || !project.tenantId || !active || !canEdit()) return
    if (![brightness, contrast, saturation, fadeIn, fadeOut].every(Number.isFinite)
        || brightness < -1 || brightness > 1 || contrast < 0 || contrast > 2
        || saturation < 0 || saturation > 2 || fadeIn < 0 || fadeOut < 0
        || !Number.isInteger(blur) || blur < 0 || blur > 32) {
      setActionFailed(true); setMessage('Invalid video effect: brightness [-1,1], contrast/saturation [0,2], fades >= 0, blur radius integer [0,32].')
      return
    }
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'VIDEO_EFFECT',
      brightness, contrast, saturation, grayscale, fadeIn, fadeOut, blur, effectEnabled, head.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const accepted = await FormalRenderAPI.applyVideoEffect(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash, clipId: active.clipId,
        brightness, contrast, saturation, grayscale, fadeInSeconds: fadeIn,
        fadeOutSeconds: fadeOut, blurRadiusPixels: blur, enabled: effectEnabled, commandId: keys.current[fingerprint] })
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      onCutAccepted?.(head.revisionId, head.contentHash, accepted, 'effect')
      await onRevisionChanged()
      setMessage(`Video effect applied at revision ${authoritative.revisionId}.`)
    } catch (error) { handleFailure(error, 'Video effect', null, true) }
    finally { setBusy(false) }
  }

  async function removeEffect() {
    if (!head || !project.tenantId || !active || !canEdit()) return
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'REMOVE_VIDEO_EFFECT', head.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const accepted = await FormalRenderAPI.removeVideoEffect(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
        clipId: active.clipId, commandId: keys.current[fingerprint] })
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      onCutAccepted?.(head.revisionId, head.contentHash, accepted, 'effect')
      await onRevisionChanged()
      setMessage(`Video effect removed at revision ${authoritative.revisionId}.`)
    } catch (error) { handleFailure(error, 'Remove video effect', null, true) }
    finally { setBusy(false) }
  }

  const layeredIncoming = tracks.slice(activeTrack ? tracks.indexOf(activeTrack) + 1 : tracks.length)
    .filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const layerGeometryCurrent = !!snapshotScope && loadedScope === snapshotScope
  const selectedLayerTransition = transitions.some(t => t.transitionId === transitionId.trim()
    && t.outgoingClipId === active?.clipId && !t.outgoingHandle)

  async function createTransition() {
    if (!head || !project.tenantId || !active || !canEdit() || !incomingClipId) return
    if (!transitionId.trim() || !transitionDuration.trim()) {
      setActionFailed(true); setMessage('Transition id and exact duration are required.')
      return
    }
    if (!layerGeometryCurrent || !layeredIncoming.some(c => c.clipId === incomingClipId)) return
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'CREATE_TRANSITION',
      transitionId, incomingClipId, transitionDuration, head.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const accepted = await FormalRenderAPI.createTransition(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
        outgoingClipId: active.clipId, transitionId: transitionId.trim(),
        incomingClipId, duration: transitionDuration.trim(), commandId: keys.current[fingerprint] })
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      onTransitionAccepted?.(head.revisionId, head.contentHash, accepted, 'dissolve')
      await onRevisionChanged()
      setMessage(`Cross dissolve created at revision ${authoritative.revisionId}.`)
    } catch (error) { handleFailure(error, 'Create transition', null, true) }
    finally { setBusy(false) }
  }

  async function deleteTransition() {
    if (!head || !project.tenantId || !active || !canEdit() || !transitionId.trim() || !layerGeometryCurrent || !selectedLayerTransition) return
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'DELETE_TRANSITION', transitionId, head.revisionId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    setBusy(true); setMessage(''); setActionFailed(false)
    try {
      const accepted = await FormalRenderAPI.deleteTransition(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
        outgoingClipId: active.clipId, transitionId: transitionId.trim(),
        commandId: keys.current[fingerprint] })
      const authoritative = await FormalRenderAPI.head(project.projectId)
      if (accepted.revisionId !== authoritative.revisionId || accepted.contentHash !== authoritative.contentHash) {
        throw headMismatch()
      }
      onTransitionAccepted?.(head.revisionId, head.contentHash, accepted, 'transition removal')
      await onRevisionChanged()
      setMessage(`Cross dissolve deleted at revision ${authoritative.revisionId}.`)
    } catch (error) { handleFailure(error, 'Delete transition', null, true) }
    finally { setBusy(false) }
  }

  function beginMove(clip: ClipGeometry, event: ReactPointerEvent<HTMLDivElement>) {
    if (!head || !canEdit() || moveDrag.current || trimDrag.current || groupPointer.current !== null) return
    event.stopPropagation()
    event.preventDefault() // Pointer capture owns this gesture, not browser text selection.
    retireGesture()
    if (multiMove?.ids.includes(clip.clipId)) {
      if (!multiMove.begin(clip.clipId, event.pointerId, event.clientX)) return
      groupPointer.current = event.pointerId
    } else {
      moveDrag.current = { clip, x: event.clientX, pointer: event.pointerId }
      setMoving({ clipId: clip.clipId, start: clip.start })
    }
    setSelected(clip.clipId); setType('MOVE_CLIP')
    setPending(null); setPreviewed(null)
    event.currentTarget.focus({ preventScroll: true })
    event.currentTarget.setPointerCapture?.(event.pointerId)
  }

  function singlePlacement(drag: NonNullable<typeof moveDrag.current>, x: number) {
    const pixels = x - drag.x
    const { match } = movePlacement([drag.clip], clips, pixels, pixelsPerSecond, snap, snapPlayhead)
    return { clipId: drag.clip.clipId, match, start: match
      ? add(drag.clip.start, match.delta) : draggedStart(drag.clip, pixels, pixelsPerSecond) }
  }

  function dragMove(event: ReactPointerEvent<HTMLDivElement>) {
    if (groupPointer.current === event.pointerId) {
      multiMove?.move(event.pointerId, event.clientX)
    } else if (moveDrag.current?.pointer === event.pointerId && moveDrag.current && canEdit()) {
      setMoving(singlePlacement(moveDrag.current, event.clientX))
    }
  }

  function cancelMove(event?: ReactPointerEvent<HTMLDivElement>) {
    if (groupPointer.current !== null && (!event || groupPointer.current === event.pointerId)) {
      multiMove?.cancel(groupPointer.current)
      groupPointer.current = null
    }
    if (moveDrag.current && (!event || moveDrag.current.pointer === event.pointerId)) {
      moveDrag.current = null
      setMoving(null)
    }
  }

  async function endMove(event: ReactPointerEvent<HTMLDivElement>) {
    if (groupPointer.current === event.pointerId) {
      groupPointer.current = null
      multiMove?.end(event.pointerId, event.clientX)
      return
    }
    const drag = moveDrag.current
    if (!drag || drag.pointer !== event.pointerId) return
    cancelMove(event)
    if (!canEdit() || Math.abs(event.clientX - drag.x) < DRAG_THRESHOLD_PX) return
    const { start, match } = singlePlacement(drag, event.clientX)
    const projection = projectMove(drag.clip, start)
    if (!projection.valid) { setActionFailed(true); setMessage(projection.reason ?? 'Move rejected.'); return }
    await applyMove(drag.clip, projection.start, match)
  }

  async function refreshPlacementHead(command: ClipEdit) {
    // The workspace's authoritative read also refreshes its revision list and visible timeline.
    if (onTrimReadback) return onTrimReadback()
    const current = await readCommandHead(command)
    await onRevisionChanged()
    return current
  }

  function displayAcceptedClip(accepted: AcceptedClip, current?: { revisionId: string; contentHash: string }) {
    const { attempt, receipt } = accepted
    const prefix = `${attempt.label} accepted at revision ${receipt.revisionId}.`
    setActionFailed(false)
    if (!current || (current.revisionId === receipt.revisionId && current.contentHash !== receipt.contentHash)) {
      setAcceptedReadback(accepted)
      setMessage(prefix + (current
        ? ' The current HEAD content hash could not be verified. Reload HEAD to refresh the editor.'
        : ' Reload HEAD to refresh the editor.'))
      return
    }
    setAcceptedReadback(null)
    setMessage(current.revisionId !== receipt.revisionId
      ? prefix + ` The current HEAD is ${current.revisionId}.`
      : attempt.success(receipt.revisionId))
  }

  // The ordinary workspace Reload HEAD can recover too, without resending the edit.
  useEffect(() => {
    if (!acceptedReadback || !head || head.projectId !== acceptedReadback.attempt.projectId) return
    const { baseRevisionId, baseContentHash } = acceptedReadback.attempt.command
    if (head.revisionId !== baseRevisionId || head.contentHash !== baseContentHash) {
      displayAcceptedClip(acceptedReadback, head)
    }
  }, [head?.revisionId, head?.contentHash, acceptedReadback])

  async function readAcceptedClip(accepted: AcceptedClip) {
    let current
    try { current = await refreshPlacementHead(accepted.attempt.command) }
    catch { /* Apply already returned a receipt. Only readback can be retried here. */ }
    displayAcceptedClip(accepted, current)
  }

  async function recoverAcceptedClip() {
    if (!acceptedReadback || !canRetry()) return
    setBusy(true)
    try { await readAcceptedClip(acceptedReadback) }
    finally { setBusy(false) }
  }

  async function submitConfirmedPlacement(attempt: ConfirmedPlacement) {
    let receipt
    try {
      receipt = await FormalRenderAPI.applyConfirmedClip(attempt.tenantId, attempt.projectId, attempt.command, attempt.digest)
    } catch (error) {
      handleFailure(error, attempt.label, attempt.command, true, false, attempt)
      if ([409, 412].includes(httpStatus(error) ?? 0)) {
        try { await refreshPlacementHead(attempt.command) }
        catch { /* Keep the Apply conflict visible if recovery fails. */ }
      }
      return
    }
    // Acknowledgement ends write retry, even when a subsequent read is unavailable or observes a newer HEAD.
    setRetryCommand(null)
    if (attempt.command.type === 'RIPPLE_DELETE_CLIP') {
      onRippleAccepted?.(attempt.command.baseRevisionId, attempt.command.baseContentHash, receipt)
    } else {
      onCutAccepted?.(attempt.command.baseRevisionId, attempt.command.baseContentHash, receipt,
        attempt.command.type === 'SPLIT_CLIP' ? 'split' : attempt.command.type === 'MOVE_CLIP' ? 'move' : 'delete')
    }
    await readAcceptedClip({ attempt, receipt })
  }

  async function previewAndCommit(command: ClipEdit, label: string, success: (revision: string) => string) {
    if (!project.tenantId || !canEdit()) return
    const tenant = project.tenantId
    const epoch = gestureEpoch.current
    setBusy(true); setMessage(''); setActionFailed(false); setPending(null); setPreviewed(null)
    let claimed = false
    try {
      let plan
      try { plan = await FormalRenderAPI.previewOperation(tenant, project.projectId, command) }
      catch (error) {
        if (epoch !== gestureEpoch.current) return
        handleFailure(error, label + ' preview', null, false, false)
        if (label === 'Move' || [409, 412].includes(httpStatus(error) ?? 0)) {
          try { await onRevisionChanged() } catch { /* Preserve the preview failure. */ }
        }
        return
      }
      if (epoch !== gestureEpoch.current || trimAccess?.claim() === false) return
      claimed = true
      const attempt = { command, label, digest: plan.batchDigest, tenantId: tenant, projectId: project.projectId, success }
      setRetryCommand(attempt)
      await submitConfirmedPlacement(attempt)
    } finally {
      if (claimed && !retryCommandRef.current) trimAccess?.release()
      setBusy(false)
    }
  }

  async function applyMove(clip: ClipGeometry, targetStart: Rational, match?: SnapMatch) {
    if (!head || !canEdit()) return
    await previewAndCommit({
      type: 'MOVE_CLIP', baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      clipId: clip.clipId, delta: formatRational(targetStart), absolute: true,
      commandId: commandIdFor(clip.clipId, 'MOVE_CLIP', targetStart),
    }, 'Move', revision => (match ? snapDescription(match) + ' ' : '')
      + `Clip moved to ${describeMove(projectMove(clip, targetStart))} at revision ${revision}.`)
  }

  async function deleteSelected() {
    if (!head || !selected || !canEdit()) return
    const clipId = selected
    await previewAndCommit({
      type: 'DELETE_CLIP', baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      clipId, commandId: commandIdFor(clipId, 'DELETE_CLIP', ZERO),
    }, 'Delete', revision => `Clip ${clipId} deleted at revision ${revision}. The source media is retained.`)
  }

  async function previewRippleDelete() {
    if (!rippleContext || !active || !head || !project.tenantId || !canEdit()) return
    const command: ClipEdit = {
      type: 'RIPPLE_DELETE_CLIP', baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      clipId: active.clipId, commandId: commandIdFor(active.clipId, 'RIPPLE_DELETE_CLIP', ZERO),
    }
    const request = Symbol()
    rippleRequest.current = request
    setBusy(true); setMessage(''); setActionFailed(false); setRipplePreview(null)
    setPending(null); setPreviewed(null)
    try {
      const shift = formatRational(subtract(active.end, active.start))
      const plan = await FormalRenderAPI.previewOperation(project.tenantId, project.projectId, command)
      if (rippleRequest.current !== request) return
      // The planned changes identify moved clips. The editor never submits an affected set.
      const moved = plan.steps.flatMap(step => step.changes).flatMap(change => change.identity.startsWith('replace(')
        ? [change.identity.slice('replace('.length, change.identity.lastIndexOf(','))] : [])
      setRipplePreview({
        context: rippleContext,
        attempt: { command, digest: plan.batchDigest, tenantId: project.tenantId, projectId: project.projectId,
          label: 'Ripple Delete', success: revision => `Clip ${command.clipId} ripple deleted at revision ${revision}.` },
        shift, moved,
      })
    } catch (error) {
      if (rippleRequest.current !== request) return
      handleFailure(error, 'Ripple Delete preview', null, false, false)
      const detail = (error as { response?: { data?: { detail?: unknown; message?: unknown } } })?.response?.data
      const reason = detail?.detail ?? detail?.message
      if (typeof reason === 'string' && ![409, 412].includes(httpStatus(error) ?? 0)) {
        setMessage('Ripple Delete preview rejected: ' + reason)
      }
      if ([409, 412].includes(httpStatus(error) ?? 0)) {
        try { await onRevisionChanged() } catch { /* Keep the preview conflict visible. */ }
      }
    } finally { setBusy(false) }
  }

  async function confirmRippleDelete() {
    if (!visibleRipple || !canEdit() || trimAccess?.claim() === false) return
    const { attempt } = visibleRipple
    setBusy(true); setMessage(''); setActionFailed(false); setRipplePreview(null)
    setRetryCommand(attempt)
    try { await submitConfirmedPlacement(attempt) }
    finally {
      if (!retryCommandRef.current) trimAccess?.release()
      setBusy(false)
    }
  }

  function headMismatch(): Error {
    return Object.assign(new Error('Operation accepted, but the authoritative HEAD has changed. Reload before editing again.'),
      { response: { status: 409 } })
  }

  function httpStatus(error: unknown) {
    return (error as { response?: { status?: number } })?.response?.status
  }

  function isUncertainOutcome(status?: number) {
    return status === undefined || status >= 500 || status === 429
  }

  function showUnconfirmed(label: string, status?: number) {
    setMessage(`${label} could not be confirmed (${status ?? 'network error'}). The command is retained for a safe retry with the same command ID; no success is claimed.`)
  }

  function handleFailure(error: unknown, label: string, command: ClipEdit | null, keepForRetry: boolean,
    refreshOnConflict = true, confirmedAttempt?: ConfirmedPlacement) {
    const status = httpStatus(error)
    const conflict = status === 409 || status === 412
    setPreviewed(null); setPending(null); setMoving(null)
    setActionFailed(true)
    if (conflict) {
      setRetryCommand(null)
      setMessage(`${label} rejected: the authoritative HEAD has changed since this draft was loaded. Reloading the authoritative revision; re-preview before editing again.`)
      if (refreshOnConflict) void onRevisionChanged()
      return
    }
    if (keepForRetry && command && confirmedAttempt && isUncertainOutcome(status)) {
      setRetryCommand(confirmedAttempt)
      showUnconfirmed(label, status)
      return
    }
    setRetryCommand(null)
    setMessage(error instanceof Error ? error.message : `${label} failed.`)
  }

  async function retryApply() {
    const attempt = retryCommandRef.current
    if (!head || !project.tenantId || !attempt || !canRetry()) return
    if (attempt.tenantId !== project.tenantId || attempt.projectId !== project.projectId) return
    setBusy(true); setMessage(''); setActionFailed(false)
    try { await submitConfirmedPlacement(attempt) }
    finally {
      if (!retryCommandRef.current) trimAccess?.release()
      setBusy(false)
    }
  }

  async function splitSelected() {
    if (!head || !project.tenantId || !active || !canEdit()) return
    const parsed = parseRational(splitTime)
    if (!parsed || compare(parsed, active.start) <= 0 || compare(parsed, active.end) >= 0) {
      setActionFailed(true)
      setMessage('Split time must be strictly inside the selected clip (exclusive start and end).')
      return
    }
    const rightClipId = crypto.randomUUID()
    const fingerprint = JSON.stringify([project.projectId, active.clipId, 'SPLIT_CLIP',
      formatRational(parsed), head.revisionId, rightClipId])
    keys.current[fingerprint] ??= crypto.randomUUID()
    const commandId = keys.current[fingerprint]
    const command: ClipEdit = {
      type: 'SPLIT_CLIP', baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      clipId: active.clipId, splitTime: formatRational(parsed), rightClipId, commandId,
    }
    await previewAndCommit(command, 'Split', revision => {
      setSelected(rightClipId)
      return `Clip split at ${formatRational(parsed)}s; left ${active.clipId} and right ${rightClipId} are independent clips at revision ${revision}.`
    })
  }

  function onSectionKeyDown(event: ReactKeyboardEvent<HTMLElement>) {
    if (event.key === 'Escape' && (trimDrag.current || moveDrag.current || groupPointer.current !== null)) {
      event.preventDefault()
      cancelTrimDrag(); cancelMove()
      return
    }
    if (event.key === 'Escape' && pending && !busy) { event.preventDefault(); void cancelTrim(); return }
    if (event.key !== 'Delete' && event.key !== 'Backspace') return
    const target = event.target as HTMLElement | null
    const tag = target?.tagName?.toLowerCase()
    if (tag === 'input' || tag === 'select' || tag === 'textarea' || target?.isContentEditable
        || target?.closest('[data-timeline-cut], [data-transition-end], [data-cut-inspector], [data-keyframe-inspector]')) return
    if (placementLocked || !selected || !canEdit()) return
    event.preventDefault()
    void deleteSelected()
  }

  async function addTrack(trackType: 'VIDEO' | 'AUDIO') {
    if (!head || !project.tenantId || !canEdit()) return
    let command = trackCommands.current[trackType]
    if (command?.revision !== head.revisionId) {
      command = { revision: head.revisionId, id: crypto.randomUUID() }
      trackCommands.current[trackType] = command
    }
    setBusy(true)
    setMessage('')
    setActionFailed(false)
    try {
      await FormalRenderAPI.addTrack(project.tenantId, project.projectId, {
        baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
        trackId: `track-${command.id}`, trackType, commandId: command.id,
      })
      await onRevisionChanged()
      setMessage(`${trackType === 'VIDEO' ? 'Video' : 'Audio'} track added.`)
    } catch (error) {
      handleFailure(error, 'Add track', null, true)
    } finally {
      setBusy(false)
    }
  }

  const stripWidth = Math.max(240, ...clips.map(clip => toSeconds(clip.end) * pixelsPerSecond + 40))
  const tickStep = Math.max(1, Math.ceil(stripWidth / (pixelsPerSecond * 12)))
  const ticks = Array.from({ length: Math.floor(stripWidth / (pixelsPerSecond * tickStep)) + 1 },
    (_, index) => index * tickStep)
  const previewValid = previewed !== null && pending !== null
    && previewed.command.clipId === active?.clipId && previewed.edge === pending.edge
    && compare(previewed.delta, pending.delta) === 0
  const splitCandidate = type === 'SPLIT_CLIP' && active ? parseRational(splitTime) : null
  const splitMarker = splitCandidate && active
    && compare(splitCandidate, active.start) > 0 && compare(splitCandidate, active.end) < 0
    ? { clipId: active.clipId, at: splitCandidate } : null

  const timeline = <div className="cut-strip">
    {!historicalRevisionId && onLock && <div className="cut-tools">
      <span>Lock placement</span>
      {tracks.map(t => <Button type="button" key={t.trackId} aria-pressed={locks.includes(t.trackId)}
        disabled={editsDisabled}
        onClick={() => onLock(t.trackId)}>{locks.includes(t.trackId) ? 'Unlock' : 'Lock'} {t.name}</Button>)}
      {placementLocked && <span role="status">Unlock this track to move, split or trim.</span>}
      {!trimOnly && exactTime && <Button type="button" disabled={editsDisabled || placementLocked || !active ||
        compare(exactTime, active.start) <= 0 || compare(exactTime, active.end) >= 0}
        title="Place the playhead inside the selected clip, then confirm Split clip"
        onClick={() => { retireGesture(); setType('SPLIT_CLIP'); setSplitTime(formatRational(exactTime)); setPending(null); setPreviewed(null) }}>Set split at playhead</Button>}
    </div>}
    {multiMove?.ids.some(id => locks.includes(clips.find(c => c.clipId === id)?.trackId ?? '')) &&
      <span role="status">Linked move locked. Unlock each selected track or clear the move selection.</span>}
    <div role="group" aria-label="Timeline trim" data-pixels-per-second={pixelsPerSecond}
         style={{ position: 'relative', marginTop: 8, marginBottom: 8, overflowX: 'auto',
                  background: '#111827', border: '1px solid #1f2937', borderRadius: 4 }}>
      <div style={{ position: 'relative', width: stripWidth + 100, margin: 8 }}>
        <div aria-label="Timeline ruler" onPointerDown={event => {
          if (onSeek && event.button === 0) onSeek({ numerator: BigInt(Math.max(0, Math.round(event.clientX - event.currentTarget.getBoundingClientRect().left))), denominator: BigInt(pixelsPerSecond) })
        }} style={{ position: 'relative', height: 24, marginLeft: 100 }}>
          {ticks.map(tick => <span key={tick} style={{ position: 'absolute', left: tick * pixelsPerSecond }}>{tick}s</span>)}
        </div>
        <i aria-label={`Playhead at ${playhead.toFixed(2)} seconds`} style={{ position: 'absolute', top: 20, bottom: 0,
          left: 100 + playhead * pixelsPerSecond, borderLeft: '2px solid #facc15', zIndex: 3, pointerEvents: 'none' }} />
        {currentSnap && <i data-snap-guide aria-hidden="true" style={{ position: 'absolute', top: 20, bottom: 0,
          left: 100 + toSeconds(currentSnap.target.time) * pixelsPerSecond, borderLeft: '2px solid #38bdf8',
          zIndex: 4, pointerEvents: 'none' }} />}
        {(['VIDEO', 'AUDIO'] as const).map(type => {
          const group = tracks.filter(track => track.type === type)
          const ordered = type === 'VIDEO' ? [...group].reverse() : group
          return <div key={type} role="group" aria-label={type === 'VIDEO' ? 'Video tracks' : 'Audio tracks'}>
            {ordered.map(track => {
              const label = `${type === 'VIDEO' ? 'V' : 'A'}${group.indexOf(track) + 1}`
              const cuts = loadedScope === snapshotScope && videoCutSelection
                ? videoCutSelection.cuts.filter(cut => cut.trackId === track.trackId) : []
              const cutLayout = cutMarkerLayout(cuts, pixelsPerSecond)
              const durationEdit = !editsDisabled && transitionDurationEdit?.cut.trackId === track.trackId
                ? transitionDurationEdit : null
              return <div key={track.trackId} style={{ display: 'flex', minHeight: cutLayout.minHeight + (durationEdit ? 49 : 0), borderTop: '1px solid #374151' }}>
                <Button type="button" aria-label={`${label} ${track.name} ${type.toLowerCase()} track`}
                  className="ff-nle-track-label" aria-pressed={selectedTrackId === track.trackId} onClick={() => onSelectTrack?.(track.trackId)}
                  style={{ flex: '0 0 100px', textAlign: 'left' }}>
                  {label}{track.name !== label && ` · ${track.name}`}
                </Button>
                <div style={{ position: 'relative', width: stripWidth }}>
        {clips.filter(clip => clip.trackId === track.trackId).map(clip => {
          const isActive = clip.clipId === selected
          const locked = locks.includes(clip.trackId)
          const projected = isActive && projection?.valid ? projection : null
          const start = projected ? toSeconds(projected.timelineStart) : toSeconds(clip.start)
          const end = projected ? toSeconds(projected.timelineEnd) : toSeconds(clip.end)
          const movingThis = moving?.clipId === clip.clipId
          const moveProjection = movingThis ? projectMove(clip, moving.start) : null
          const grouped = multiMove?.ids.includes(clip.clipId)
          const groupPosition = grouped && multiFeedback ? shiftedRange(clip, multiFeedback.delta) : null
          const left = groupPosition ? toSeconds(groupPosition.start) : movingThis && moveProjection?.valid ? toSeconds(moveProjection.start) : start
          const right = groupPosition ? toSeconds(groupPosition.end) : movingThis && moveProjection?.valid ? toSeconds(moveProjection.end) : end
          const width = (right - left) * pixelsPerSecond
          const compact = width < 40
          const edgeSize = compact ? { width: Math.min(12, width), height: 12 } : { width: 12, height: '100%' }
          return <div key={clip.clipId} data-clip-id={clip.clipId}
                      data-clip-body={clip.clipId} data-multimove-selected={grouped || undefined}
                      tabIndex={historicalRevisionId ? undefined : -1}
                      aria-label={`Timeline clip ${clip.clipId}`}
                      onPointerDown={historicalRevisionId || trimOnly || locked || editsDisabled || retryCommand ? undefined : event => beginMove(clip, event)}
                      onClick={event => {
                        // Editable pointer presses already selected their target. A captured
                        // pointer's trailing click must not restore a retired selection.
                        if (historicalRevisionId || ((locked || trimOnly || !event.detail) && canEdit())) chooseClip(clip.clipId)
                      }}
                      onPointerMove={dragMove}
                      onPointerUp={event => void endMove(event)}
                      onPointerCancel={cancelMove} onLostPointerCapture={cancelMove}
                      title={historicalRevisionId ? undefined : trimOnly ? "Drag a trim handle to preview a trim" : "Drag the clip body to move it; drag an orange edge to trim"}
                      style={{ position: 'absolute', left: left * pixelsPerSecond,
                               width, top: 0, height: 40,
                               background: isActive ? '#1d4ed8aa' : '#374151aa',
                               boxShadow: grouped ? 'inset 0 0 0 2px #38bdf8' : isActive ? 'inset 0 0 0 1px #60a5fa' : 'inset 0 0 0 1px #4b5563', borderRadius: 3,
                               display: 'flex', alignItems: 'center', justifyContent: 'center',
                               fontSize: 11, color: '#e5e7eb', whiteSpace: 'nowrap', overflow: 'hidden',
                               userSelect: historicalRevisionId || trimOnly ? undefined : 'none',
                               touchAction: historicalRevisionId || trimOnly ? undefined : 'none' }}>
            {splitMarker?.clipId === clip.clipId && <span data-split-marker aria-hidden="true"
              style={{ position: 'absolute', left: (toSeconds(splitMarker.at) - left) * pixelsPerSecond - 1,
                       top: -4, width: 2, height: 48, background: '#facc15', zIndex: 2, pointerEvents: 'none' }} />}
            <span aria-hidden="true" style={{ pointerEvents: 'none' }}>{clip.clipId} · {toSeconds(projected ? projected.duration : subtract(clip.end, clip.start)).toFixed(2)}s
              · src {toSeconds(projected ? projected.sourceStart : clip.sourceStart).toFixed(2)}–{toSeconds(projected ? projected.sourceEnd : clip.sourceEnd).toFixed(2)}</span>
            {!historicalRevisionId && !locked && <><span role="slider" tabIndex={editsDisabled ? -1 : 0} aria-disabled={editsDisabled} aria-label={`Trim start edge ${clip.clipId}`} aria-valuetext="trim start"
                  onKeyDown={event => nudgeTrim(event, clip, 'START')}
                  onPointerDown={event => beginTrim(clip, 'START', event)}
                  onPointerMove={moveTrim} onPointerUp={event => void endTrim(event)} onPointerCancel={cancelTrimDrag} onLostPointerCapture={cancelTrimDrag}
                  style={{ position: 'absolute', left: 0, top: 0, ...edgeSize, outlineOffset: -2, cursor: 'ew-resize',
                           background: '#f59e0b', borderRadius: 2, touchAction: 'none', userSelect: 'none' }} />
            <span role="slider" tabIndex={editsDisabled ? -1 : 0} aria-disabled={editsDisabled} aria-label={`Trim end edge ${clip.clipId}`} aria-valuetext="trim end"
                  onKeyDown={event => nudgeTrim(event, clip, 'END')}
                  onPointerDown={event => beginTrim(clip, 'END', event)}
                  onPointerMove={moveTrim} onPointerUp={event => void endTrim(event)} onPointerCancel={cancelTrimDrag} onLostPointerCapture={cancelTrimDrag}
                  style={{ position: 'absolute', right: 0, bottom: 0, ...edgeSize, outlineOffset: -2, cursor: 'ew-resize',
                           background: '#f59e0b', borderRadius: 2, touchAction: 'none', userSelect: 'none' }} /></>}
          </div>
        })}
                  {cutLayout.markers.map(({ cut, top }) => {
                    const saved = transitions.some(t => !t.audioCrossfade && t.outgoingHandle
                      && t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId)
                    const label = `Video cut on ${cutTrackLabel(cut)}: ${cut.left.clipId} to ${cut.right.clipId} at ${formatRational(cut.time)} s`
                    return <button key={cut.key} type="button" className="ff-nle-cut-button" data-timeline-cut={cut.key}
                      style={{ left: toSeconds(cut.time) * pixelsPerSecond, top, width: CUT_MARKER_SIZE, height: CUT_MARKER_SIZE }}
                      title={label} aria-label={label} aria-controls={videoCutSelection?.inspectorId}
                      aria-pressed={videoCutSelection?.selected === cut.key} disabled={videoCutSelection?.locked}
                      onClick={() => videoCutSelection?.select(cut.key)}>
                      <span aria-hidden="true">{saved ? '◆' : '◇'}</span>
                    </button>
                  })}
                  {durationEdit && <TransitionDurationHandle pixels={pixelsPerSecond} key={durationEdit.identity} edit={durationEdit} top={cutLayout.minHeight} />}
                </div>
              </div>
            })}
          </div>
        })}
      </div>
    </div>

  </div>
  return <section aria-label={historicalRevisionId ? "Historical timeline" : "Edit existing clip"}
    data-viewed-revision={viewedRevisionId} tabIndex={historicalRevisionId ? undefined : 0}
    onKeyDown={historicalRevisionId || trimOnly ? undefined : onSectionKeyDown} onChangeCapture={event => { if (!(event.target as Element).closest('[data-cut-inspector], [data-keyframe-inspector]') && canEdit()) setFormChanged(true) }}>
    {!historicalRevisionId && <><div className="ff-nle-buttons">
    <Button type="button" disabled={!head || editsDisabled} onClick={() => { if (canEdit()) void refresh() }}>Refresh clips</Button>
    {!trimOnly && <><Button type="button" disabled={!head || editsDisabled || !project.tenantId} onClick={() => void addTrack('VIDEO')}>Add video track</Button>
    <Button type="button" disabled={!head || editsDisabled || !project.tenantId} onClick={() => void addTrack('AUDIO')}>Add audio track</Button></>}
    </div>
    <label className="ff-nle-clip-picker">Clip <select className="ff-input" aria-label="Clip" disabled={editsDisabled || retryCommand !== null} value={selected} onChange={event => { if (!canEdit()) return; chooseClip(event.target.value) }}>
      {clips.map(clip => <option key={clip.clipId} value={clip.clipId}>{clip.clipId} {clip.trackId && `(${clip.trackId})`}</option>)}
    </select></label></>}

    {timelineDock ? createPortal(timeline, timelineDock) : timeline}
    {cutInspector}
    {renderKeyframes && <div data-keyframe-inspector>{renderKeyframes(active?.clipId ?? '')}</div>}
    {currentSnap && <p role="status" data-snap-feedback>{snapDescription(currentSnap)}</p>}
    {historicalRevisionId && message && <p role="alert">{message}</p>}
    {!historicalRevisionId && <>{projection && !projection.valid && <p role="alert">{projection.reason}</p>}
    {multiFeedback && <p role="status">Moving {multiMove?.ids.length} selected clips by {formatRational(multiFeedback.delta)}s.</p>}
    {moving && (() => { const clip = clips.find(row => row.clipId === moving.clipId); const projection = clip ? projectMove(clip, moving.start) : null; return projection
      ? <p role="status">Moving {moving.clipId} to {projection.valid ? describeMove(projection) : projection.reason}</p> : null })()}
    <fieldset disabled={placementLocked} className="cut-inspector">
    {!trimOnly && <><Button type="button" aria-label="Delete selected clip" disabled={!head || !selected || !project.tenantId || editsDisabled}
            onClick={() => void deleteSelected()}>Delete selected clip</Button>
    <Button type="button" disabled={!rippleContext || editsDisabled}
      onClick={() => void previewRippleDelete()}>Preview ripple delete</Button>
    {visibleRipple && <div aria-label="Ripple Delete preview">
      <p role="status">Remove {visibleRipple.attempt.command.clipId}. {visibleRipple.moved.length
        ? `Shift ${visibleRipple.moved.join(', ')} left by ${visibleRipple.shift}s on this track.`
        : 'No later clips on this track will move.'}</p>
      <Button type="button" disabled={editsDisabled} onClick={() => void confirmRippleDelete()}>Confirm ripple delete</Button>
      <Button type="button" disabled={editsDisabled} onClick={() => setRipplePreview(null)}>Cancel ripple delete</Button>
    </div>}
    <fieldset disabled={!head || !project.tenantId || !aspectRatio || editsDisabled}>
      <legend>Composition aspect</legend>
      <label>Composition aspect ratio
        <select className="ff-input" aria-label="Composition aspect ratio"
          value={aspectRatio ? aspectLabel(aspectRatio) : ''}
          onChange={event => {
            const preset = COMPOSITION_PRESETS.find(item => aspectLabel(item.ratio) === event.target.value)
            if (preset) void applyAspect(() => preset.ratio)
          }}>
          <option value="" disabled>Aspect unavailable</option>
          {aspectRatio && !COMPOSITION_PRESETS.some(preset => aspectLabel(preset.ratio) === aspectLabel(aspectRatio))
            && <option value={aspectLabel(aspectRatio)}>Custom {aspectLabel(aspectRatio)}</option>}
          {COMPOSITION_PRESETS.map(preset => <option key={aspectLabel(preset.ratio)} value={aspectLabel(preset.ratio)}>
            {preset.label}
          </option>)}
        </select>
      </label>
      <div className="ff-nle-transform-grid">
        <label>Custom aspect width <Input aria-label="Custom aspect width" inputMode="numeric" value={aspectWidth}
          onChange={event => setAspectWidth(event.target.value)} /></label>
        <label>Custom aspect height <Input aria-label="Custom aspect height" inputMode="numeric" value={aspectHeight}
          onChange={event => setAspectHeight(event.target.value)} /></label>
      </div>
      <Button type="button" disabled={editsDisabled} onClick={() => void applyAspect(() => customCompositionAspect(aspectWidth, aspectHeight))}>
        Apply custom aspect
      </Button>
      <Button type="button" disabled={editsDisabled || activeTrack?.type !== 'VIDEO'} onClick={matchSourceAspect}>Match Source</Button>
    </fieldset>
    {active && activeTrack?.type === 'VIDEO' && <fieldset className="ff-nle-effect-controls" aria-label="Video effect controls" disabled={!head || !project.tenantId || editsDisabled}>
      <legend>Video effect · {active.clipId}</legend>
      <div className="ff-nle-transform-grid">
        <label>Brightness <Input aria-label="Video brightness" type="number" step={0.05} min={-1} max={1} value={brightness} onChange={event => setBrightness(Number(event.target.value))} /></label>
        <label>Contrast <Input aria-label="Video contrast" type="number" step={0.05} min={0} max={2} value={contrast} onChange={event => setContrast(Number(event.target.value))} /></label>
        <label>Saturation <Input aria-label="Video saturation" type="number" step={0.05} min={0} max={2} value={saturation} onChange={event => setSaturation(Number(event.target.value))} /></label>
        <label>Fade in (s) <Input aria-label="Video fade in" type="number" step={0.1} min={0} value={fadeIn} onChange={event => setFadeIn(Number(event.target.value))} /></label>
        <label>Fade out (s) <Input aria-label="Video fade out" type="number" step={0.1} min={0} value={fadeOut} onChange={event => setFadeOut(Number(event.target.value))} /></label>
        <label>Blur radius (source pixels) <Input aria-label="Video blur radius" type="number" min={0} max={32} step={1} value={blur} onChange={event => setBlur(Number(event.target.value))} /></label>
        <label><Input aria-label="Video grayscale" type="checkbox" checked={grayscale} onChange={event => setGrayscale(event.target.checked)} /> Grayscale</label>
        <label><Input aria-label="Video effect enabled" type="checkbox" checked={effectEnabled} onChange={event => setEffectEnabled(event.target.checked)} /> Effect enabled</label>
      </div>
      <Button type="button" disabled={!head || editsDisabled} onClick={() => void applyEffect()}>Apply video effect</Button>
      <Button type="button" disabled={editsDisabled} onClick={() => void removeEffect()}>Remove video effect</Button>
      <p role="status">Canonical effect: brightness {activeEffect.brightness.toFixed(2)} · contrast {activeEffect.contrast.toFixed(2)} · saturation {activeEffect.saturation.toFixed(2)} · grayscale {String(activeEffect.grayscale)} · fade {activeEffect.fadeInSeconds}/{activeEffect.fadeOutSeconds}s · blur radius {activeEffect.blurRadiusPixels ?? 0} source pixels · enabled {String(activeEffect.enabled)}</p>
    </fieldset>}
    {active && activeTrack?.type === 'VIDEO' && <fieldset className="ff-nle-transition-controls" aria-label="Transition controls" disabled={!head || !project.tenantId || editsDisabled}>
      <legend>Cross dissolve · outgoing {active.clipId}</legend>
      <div className="ff-nle-transform-grid">
        <label>Transition id <Input aria-label="Transition id" value={transitionId} onChange={event => setTransitionId(event.target.value)} /></label>
        <label>Incoming clip <select aria-label="Transition incoming clip" value={incomingClipId} onChange={event => setIncomingClipId(event.target.value)}>
          <option value="">Select video clip</option>
          {layeredIncoming
            .map(clip => <option key={clip.clipId} value={clip.clipId}>{clip.clipId} · {clip.trackId}</option>)}
        </select></label>
        <label>Duration <Input aria-label="Transition duration" value={transitionDuration} onChange={event => setTransitionDuration(event.target.value)} /></label>
      </div>
      <Button type="button" disabled={!head || editsDisabled || !layerGeometryCurrent || !layeredIncoming.some(c => c.clipId === incomingClipId)} onClick={() => void createTransition()}>Create cross dissolve</Button>
      <Button type="button" disabled={editsDisabled || !layerGeometryCurrent || !selectedLayerTransition} onClick={() => void deleteTransition()}>Delete cross dissolve</Button>
      <ul aria-label="Canonical transitions">
        {transitions.map(transition => <li key={transition.transitionId}>{transition.transitionId}: {transition.outgoingClipId} → {transition.incomingClipId} ({formatRational(transition.duration)}s)</li>)}
      </ul>
    </fieldset>}
    {active && (activeTrack?.type === 'AUDIO' || activeTrack?.type === 'VIDEO') && <fieldset className="ff-nle-audio-controls" aria-label="Audio mix controls" disabled={!head || !project.tenantId || editsDisabled}>
      <legend>Audio mix · {active.clipId}</legend>
      <label>Gain <Input aria-label="Audio gain" type="number" min={0} max={2} step={0.05} value={audioGain}
        onChange={event => setAudioGain(Number(event.target.value))} /></label>
      <label><input aria-label="Mute clip" type="checkbox" checked={audioMute}
        onChange={event => setAudioMute(event.target.checked)} /> Mute</label>
      <label>Pan <input aria-label="Audio pan" type="range" min={-1} max={1} step={0.05} value={audioPan}
        onChange={event => setAudioPan(Number(event.target.value))} /> <output>{audioPan.toFixed(2)}</output></label>
      <Button type="button" disabled={!head || !active || editsDisabled} onClick={() => void applyAudio()}>Apply audio mix</Button>
      <p role="status">{activeAudioRoute
        ? `Canonical route: gain ${activeAudioRoute.gain.toFixed(2)}, mute ${activeAudioRoute.mute ? 'on' : 'off'}, pan ${activeAudioRoute.pan.toFixed(2)}`
        : 'No canonical audio route yet; applying a value creates the route (including embedded video audio).'}</p>
    </fieldset>}
    </>}
    {trimOnly && <p>Trim is available on this editing branch. Other clip and track edits are available on main.</p>}
    {pending && active && <p role="status">
      Pending {pending.edge === 'START' ? 'left' : 'right'} trim by {formatRational(pending.delta)}s
      {' '}(source {formatRational(projectTrim(active, pending.edge, pending.delta).sourceStart)}s →
      {formatRational(projectTrim(active, pending.edge, pending.delta).sourceEnd)}s).
    </p>}
    {(pending || confirmedTrim) && <Button type="button" disabled={busy} onClick={() => void cancelTrim()}>Cancel trim</Button>}
    <Button type="button" disabled={editsDisabled || !pending || !previewValid} onClick={() => void applyTrim()}>Apply trim</Button>

    {!trimOnly && <div className="ff-nle-clip-controls">
    <label>Operation <select className="ff-input" aria-label="Clip operation" value={type} disabled={editsDisabled} onChange={event => { if (!canEdit()) return; retireGesture(); setType(event.target.value as typeof type) }}>
      <option value="MOVE_CLIP">Move</option><option value="TRIM_CLIP">Trim</option><option value="DELETE_CLIP">Delete</option><option value="SPLIT_CLIP">Split</option>
    </select></label>
    {type !== 'DELETE_CLIP' && type !== 'SPLIT_CLIP' && <label>Exact time <Input aria-label="Exact time" disabled={editsDisabled} value={delta} onChange={event => { setDelta(event.target.value); setPreviewed(null); setPending(null) }} /></label>}
    {type === 'SPLIT_CLIP' && <label>Split time <Input aria-label="Split time" disabled={editsDisabled} value={splitTime} onChange={event => setSplitTime(event.target.value)} /></label>}
    {type === 'MOVE_CLIP' && <>
      <label><input type="checkbox" checked={absolute} disabled={editsDisabled} onChange={event => setAbsolute(event.target.checked)} /> Absolute position</label>
      <label>Destination track <select className="ff-input" aria-label="Destination track" disabled={editsDisabled} value={destinationTrackId} onChange={event => setDestinationTrackId(event.target.value)}>
        <option value="">Current track</option>
        {tracks.filter(track => track.type === activeTrack?.type && track.trackId !== activeTrack?.trackId).map(track =>
          <option key={track.trackId} value={track.trackId}>{track.name}</option>)}
      </select></label>
    </>}
    {type === 'TRIM_CLIP' && <label>Edge <select className="ff-input" aria-label="Trim edge" disabled={editsDisabled} value={edge} onChange={event => { retireGesture(); setEdge(event.target.value as TrimEdge); setPreviewed(null); setPending(null) }}><option value="START">START</option><option value="END">END</option></select></label>}
    {type === 'TRIM_CLIP'
      ? <>
          <Button type="button" disabled={!head || !selected || !project.tenantId || editsDisabled}
                  onClick={() => { const parsed = parseRational(delta); if (parsed) void previewTrim(edge, parsed) }}>Preview trim</Button>
          <span> (drag a clip edge above, then apply) </span>
        </>
      : type === 'SPLIT_CLIP'
        ? <Button type="button" aria-label="Split selected clip" disabled={!head || !selected || !project.tenantId || editsDisabled}
                  onClick={() => void splitSelected()}>Split clip</Button>
        : <Button type="button" disabled={!head || !selected || !project.tenantId || editsDisabled} onClick={() => void applySimple()}>Apply operation</Button>}
    </div>}
    {clips.length === 0 && <p>No clips in this revision.</p>}
    {message && <p role={actionFailed ? 'alert' : 'status'}>{message}</p>}
    </fieldset>
    {acceptedReadback && <Button type="button" disabled={writeBlocked} onClick={() => void recoverAcceptedClip()}>
      Reload HEAD after accepted edit
    </Button>}
    {confirmedTrim && !busy && <Button type="button" disabled={trimBlocked} onClick={retryTrim}>Retry Trim with the same command ID</Button>}
    {retryCommand && <Button type="button" disabled={writeBlocked} onClick={() => void retryApply()}>Retry {retryCommand.label} with the same command ID</Button>}</>}
  </section>
}
