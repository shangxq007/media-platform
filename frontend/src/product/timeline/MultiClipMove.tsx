import { subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { ProjectedTrack } from './timeline-projection'
import { add, compare, formatRational, parseRational, type Rational } from './trim'
import { DRAG_THRESHOLD_PX, TIMELINE_PIXELS_PER_SECOND, movePlacement, shiftedRange, snapDescription, type SnapClip, type SnapMatch } from './snapping'

export interface MultiMoveGesture {
  ids: readonly string[]
  begin: (id: string, pointer: number, x: number) => boolean
  move: (pointer: number, x: number) => void
  end: (pointer: number, x: number) => void
  invalidate: () => void
  cancel: (pointer?: number) => void
  feedback: { delta: Rational; match?: SnapMatch } | null
}

const INVALID_OFFSET = 'Enter a rational offset with at most one sign, such as +2/60, -2/60, or 0.'

interface Plan {
  tenant: string
  project: string
  body: SemanticBatch
  hash?: string
  digest: string
  ids: readonly string[]
  match?: SnapMatch
  destinations: { id: string; start: string; end: string }[]
}
function response(error: unknown) {
  return (error as { response?: { status?: number; data?: { detail?: string } } })?.response
}

export function MultiClipMove({ pixels = TIMELINE_PIXELS_PER_SECOND, locks = [], accepted, head, tenant, tracks, visible, disabled, access, readback, snap, playhead, children }: {
  pixels?: number
  locks?: readonly string[]
  accepted?: (base: string, hash: string, result: { revisionId: string; contentHash: string }) => void
  head: CanonicalHeadReference | null
  tenant: string | null
  tracks: readonly ProjectedTrack[]
  visible: boolean
  disabled: boolean
  access: EditorCommandAccess
  readback: () => Promise<CanonicalHeadReference | undefined>
  snap: boolean
  playhead: Rational | null
  children: (gesture: MultiMoveGesture | undefined) => ReactNode
}) {
  const [trackId, setTrackId] = useState('')
  const [moveDraft, setMoveDraft] = useState<{ revision: string; hash: string; ids: string[] }>()
  const [recovery, setRecovery] = useState<{ ids: readonly string[]; offset: string; sources: string }>()
  const [offset, setOffset] = useState('')
  const [invalidOffset, setInvalidOffset] = useState(false)
  const [preview, setPreview] = useState<Plan | null>(null)
  const [retry, setRetry] = useState<Plan | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [failed, setFailed] = useState(false)
  const request = useRef<AbortController | null>(null)
  // A lock round trip also invalidates a preview that is still in flight.
  const placementEpoch = useRef(0)
  const lockKey = JSON.stringify(locks)
  const drag = useRef<{ pointer: number; x: number; ids: readonly string[] } | null>(null)
  const [feedback, setFeedback] = useState<MultiMoveGesture['feedback']>(null)
  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => {
    drag.current = null
    setFeedback(null); setMoveDraft(undefined); setPreview(null); setOffset(''); setInvalidOffset(false)
  }, [tenant, head?.revisionId, head?.contentHash, visible])
  const invalidate = useCallback(() => {
    placementEpoch.current++
    drag.current = null
    setFeedback(null)
    setPreview(null)
  }, [])
  useLayoutEffect(() => subscribeOidcSessionRetirement(invalidate), [invalidate])
  useLayoutEffect(invalidate, [invalidate, pixels, lockKey, tenant, head?.projectId, head?.revisionId, head?.contentHash, visible])
  const track = tracks.find(t => t.trackId === trackId) ?? tracks.find(t => t.clips.length > 0) ?? tracks[0]
  const ids = moveDraft?.revision === head?.revisionId && moveDraft?.hash === head?.contentHash
    ? moveDraft?.ids ?? [] : []
  const clips = tracks.flatMap(t => t.clips)
  const sources = (selection: readonly string[]) => JSON.stringify(selection.map(id => {
    const c = clips.find(item => item.clipId === id)
    return c && [c.trackId, c.artifactId, c.mediaStreamId, c.contentDigest, formatRational(c.sourceStart), formatRational(c.sourceEnd)]
  }))
  const protectedMove = clips.some(c => ids.includes(c.clipId) && locks.includes(c.trackId))
  const locked = disabled || busy || access.blocked || !visible
  const editable = () => !locked && !retry && !request.current && access.canStart()
  const matches = (plan: Plan) => head?.revisionId === plan.body.baseRevisionId
    && head.contentHash === plan.body.baseContentHash && plan.ids === ids


  async function prepare(delta: Rational | null, match?: SnapMatch) {
    if (protectedMove || !editable() || !head || !tenant || ids.length < 2) return
    if (!delta) { setInvalidOffset(true); setPreview(null); return }
    setInvalidOffset(false)
    const selected = clips.filter(c => ids.includes(c.clipId))
    if (selected.length !== ids.length) return
    if (selected.some(c => c.trackId !== selected[0].trackId) && selected.some(c => add(c.start, delta).numerator < 0n)) {
      setFailed(true); setMessage('The selection would start before zero.'); setPreview(null); return
    }
    // A same-lane multi-selection is a standalone operation. Across lanes use
    // one batch of absolute placements, vacating occupied ranges first.
    const epoch = placementEpoch.current
    const operations: SemanticBatch['operations'] = selected.every(c => c.trackId === selected[0].trackId)
      ? [{ definitionId: 'timeline.move', version: '1.0', target: { clipIds: ids },
        parameters: { delta: formatRational(delta), absolute: false } }]
      : selected.sort((a, b) => compare(a.start, b.start) * (delta.numerator > 0n ? -1 : 1))
        .map(c => ({ definitionId: 'timeline.move', version: '1.0', target: { clipId: c.clipId },
          parameters: { delta: formatRational(add(c.start, delta)), absolute: true } }))
    const body: SemanticBatch = { batchId: crypto.randomUUID(), baseRevisionId: head.revisionId,
      baseContentHash: head.contentHash, operations }
    const controller = new AbortController()
    request.current = controller
    setBusy(true); setPreview(null); setMessage(''); setFailed(false)
    try {
      const result = await FormalRenderAPI.previewBatch(tenant, head.projectId, body, controller.signal)
      if (operations.length > 1 && (result.batchId !== body.batchId || result.baseRevisionId !== body.baseRevisionId ||
          result.baseContentHash !== body.baseContentHash || !result.finalCandidateHash || result.steps.length !== operations.length)) {
        throw new Error('Unverified linked move')
      }
      if (!controller.signal.aborted && epoch === placementEpoch.current) setPreview({
        tenant, project: head.projectId, body, digest: result.batchDigest, hash: result.finalCandidateHash, ids, match,
        destinations: clips.filter(clip => ids.includes(clip.clipId)).map(clip => {
          const { start, end } = shiftedRange(clip, delta)
          return { id: clip.clipId, start: formatRational(start), end: formatRational(end) }
        }),
      })
    } catch (error) {
      if (!controller.signal.aborted && epoch === placementEpoch.current) {
        setFailed(true)
        if ([409, 412].includes(response(error)?.status ?? 0)) {
          setRecovery({ ids, offset: formatRational(delta), sources: sources(ids) })
        }
        setMessage((match ? snapDescription(match) + ' ' : '') + 'Move preview rejected: ' + (response(error)?.data?.detail ?? 'Placement could not be verified.'))
      }
    } finally {
      request.current = null
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  async function confirm() {
    const plan = retry ?? preview
    if (!plan || !head || !tenant || !visible || request.current
        || (!retry && (protectedMove || !editable() || !matches(plan))) || !access.claim()) return
    const controller = new AbortController()
    request.current = controller
    setBusy(true); setMessage(''); setFailed(false)
    let retain = false
    try {
      const result = await FormalRenderAPI.commitBatch(plan.tenant, plan.project, plan.body, plan.body.baseRevisionId,
        plan.digest, controller.signal)
      if (controller.signal.aborted) return
      if (plan.hash && result.contentHash !== plan.hash) throw new Error('Move receipt mismatch')
      if (result.revisionId !== plan.body.baseRevisionId) accepted?.(plan.body.baseRevisionId, plan.body.baseContentHash, result)
      setRecovery(undefined)
      setRetry(null); setPreview(null)
      const current = await readback().catch(() => undefined)
      setMessage(result.revisionId === plan.body.baseRevisionId ? 'Move made no change. No revision was added.'
        : 'Move accepted at revision ' + result.revisionId + '.'
          + (current?.revisionId === result.revisionId && current.contentHash === result.contentHash
            ? '' : ' Reload HEAD to refresh the editor.'))
    } catch (error) {
      if (controller.signal.aborted) return
      const status = response(error)?.status
      setFailed(true)
      if (status === undefined || status >= 500 || status === 429) {
        if (retry) {
          setRetry(null); setPreview(null)
          const current = await readback().catch(() => undefined)
          setMessage(current && plan.hash && current.contentHash === plan.hash
            ? 'HEAD matches the preview at ' + current.revisionId + '. No further replay.'
            : 'Outcome uncertain. Check revision history before making another move.')
          return
        }
        retain = true
        setRetry(plan)
        setMessage('Move could not be confirmed. Retry sends the original confirmed batch.')
      } else {
        setRetry(null); setPreview(null)
        if (status === 409 || status === 412) setRecovery({ ids: plan.ids, offset, sources: sources(plan.ids) })
        setMessage(status === 409 || status === 412 ? 'Move conflict (HTTP ' + status + '). Reload HEAD and select again.'
          : 'Move rejected: ' + (response(error)?.data?.detail ?? 'HTTP ' + status))
      }
    } finally {
      request.current = null
      if (!retain) access.release()
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  function cancel(pointer?: number) {
    if (!drag.current || (pointer !== undefined && drag.current.pointer !== pointer)) return
    drag.current = null
    setFeedback(null)
  }

  function placement(x: number) {
    const selected: readonly SnapClip[] = clips.filter(clip => ids.includes(clip.clipId))
    return movePlacement(selected, clips, x - drag.current!.x, pixels, snap, playhead)
  }

  const gesture: MultiMoveGesture | undefined = visible && ids.length > 1 ? {
    ids, feedback, cancel, invalidate,
    begin: (id, pointer, x) => {
      if (protectedMove || !editable() || drag.current || !ids.includes(id)) return false
      drag.current = { pointer, x, ids }
      setFeedback(null); setPreview(null); setMessage('')
      return true
    },
    move: (pointer, x) => {
      if (drag.current?.pointer !== pointer) return
      if (protectedMove || !editable() || drag.current.ids !== ids) { cancel(pointer); return }
      setFeedback(placement(x))
    },
    end: (pointer, x) => {
      const current = drag.current
      if (!current || current.pointer !== pointer) return
      const eligible = !protectedMove && editable() && current.ids === ids && Math.abs(x - current.x) >= DRAG_THRESHOLD_PX
      const final = eligible ? placement(x) : null
      cancel(pointer)
      if (!final) return
      setOffset(formatRational(final.delta))
      void prepare(final.delta, final.match)
    },
  } : undefined

  return <>{visible && <section aria-label="Move selected clips">
    <fieldset className="cut-link" disabled={locked || !!retry || !head || !track}>
      <legend>Link selected picture and sound for one move</legend>
      {recovery && <div role="status">Unsaved move {recovery.ids.join(', ')} · {recovery.offset}s.
        {sources(recovery.ids) === recovery.sources && head
          ? <Button type="button" onClick={() => {
            setMoveDraft({ revision: head.revisionId, hash: head.contentHash, ids: [...recovery.ids] })
            setOffset(recovery.offset); setPreview(null); setRecovery(undefined); setMessage('Preview again before confirming.')
          }}>Restore move draft</Button> : 'Source versions differ. Select again.'}
        <Button type="button" onClick={() => setRecovery(undefined)}>Discard move draft</Button>
      </div>}
      <label>Move track <select aria-label="Move track" value={track?.trackId ?? ''} onChange={event => {
        cancel(); setTrackId(event.target.value); setPreview(null)
      }}>{tracks.map(t => <option key={t.trackId} value={t.trackId}>{t.name}</option>)}</select></label>
      {track?.clips.map(clip => <label key={clip.clipId}>
        <input type="checkbox" checked={ids.includes(clip.clipId)} onChange={event => {
          if (!head || !editable()) return
          cancel()
          setMoveDraft({ revision: head.revisionId, hash: head.contentHash,
            ids: event.target.checked ? [...ids, clip.clipId] : ids.filter(id => id !== clip.clipId) })
          setPreview(null)
        }} /> Select for move {clip.clipId}
      </label>)}
      {protectedMove && <p role="status">Unlock the selected tracks before moving.</p>}
      <p role="status">{ids.length} selected{ids.length === 1 && '. Use the existing clip drag to move one clip.'}</p>
      {ids.length >= 2 && !protectedMove && <p>Drag any selected clip to move them together, or enter an exact offset.</p>}
      <Button type="button" disabled={!ids.length} onClick={() => { cancel(); setMoveDraft(undefined); setPreview(null) }}>Clear move selection</Button>
      <label>Move offset (seconds) <Input value={offset} aria-invalid={invalidOffset}
        onChange={event => {
          const value = event.target.value
          cancel(); setOffset(value); setPreview(null); setMessage('')
          setInvalidOffset(value.trim() !== '' && !parseRational(value))
        }} /></label>
      {invalidOffset && <p role="alert">{INVALID_OFFSET}</p>}
      <Button type="button" disabled={protectedMove || ids.length < 2 || !offset}
        onClick={() => void prepare(parseRational(offset))}>Preview selected move</Button>
    </fieldset>
    {preview && !retry && matches(preview) && <>
      <Button type="button" disabled={locked} onClick={() => { cancel(); setPreview(null); setMessage('Move preview discarded.') }}>Cancel selected move</Button>
      {preview.match && <p role="status">{snapDescription(preview.match)}</p>}
      <p>Previewed destinations (seconds)</p>
      <ul>{preview.destinations.map(clip => <li key={clip.id}>{clip.id} · {clip.start} to {clip.end}</li>)}</ul>
      <Button type="button" disabled={protectedMove || locked} onClick={() => void confirm()}>Confirm selected move</Button>
    </>}
    {retry && <Button type="button" disabled={busy || access.blocked} onClick={() => void confirm()}>Retry confirmed move</Button>}
    {message && <p role={failed ? 'alert' : 'status'}>{message}</p>}
  </section>}{children(gesture)}</>
}
