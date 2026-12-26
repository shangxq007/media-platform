import { useTranslation } from '../../localization'
import { timelineQueryGateway } from '../../api/app/timeline-query.gateway'
import { getOidcSessionKey, subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { prepareProposalBasis, type StepProposalBasis } from './proposal-basis'
import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { FormalRenderAPI, type SemanticBatchPreview } from '../../api/formal-render'
import { Button } from '../../components/design-system'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { ReactNode } from 'react'
import { verifySavedSnapshotContent } from './snapshot-integrity'

interface RangePlan {
  tenant: string
  project: string
  context: string
  body: SemanticBatch
  display: SemanticBatch
  digest: string
  ranges: string[]
  candidate?: string
  canonicalSnapshot?: string
}

type DraftProposal = ({ step: SemanticStep } | { steps: [SemanticStep, ...SemanticStep[]] }) & {
  ranges: string[]; pictureEnd?: string; proposalBasis?: StepProposalBasis[];
  pinnedCandidate?: { batchId: string; digest: string; contentHash: string; canonicalSnapshot: string; message?: string }
}

export interface ConfirmedEditProps {
  head: CanonicalHeadReference | null
  tenant: string | null
  disabled: boolean
  access: EditorCommandAccess
  readback: () => Promise<CanonicalHeadReference | undefined>
  onAccepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }, step: SemanticStep, operations: readonly SemanticStep[]) => void
}

export function ConfirmedClipEdit({ edit, rangeScope, rangeDenied, rangeLabels, confirmLabel, head, tenant, refId, disabled, access, readback, onAccepted, inputIdentity, draft, previewDisabled = false, onPreview, onDiscardDraft, onConflict, validatePreview, previewFailure, keepRejectedDraft = false, useServerCandidate = false, staleMessage, staleShotLabelMessage, verifyBasis, expectedShotLabelVersion, children }: ConfirmedEditProps & {
  rangeScope?: string
  rangeDenied?: () => void
  rangeLabels?: { preview: string; cancel: string; retry: string; result: string; unknown: string; verified: string }
  edit: string
  confirmLabel?: string
  refId?: string
  inputIdentity: string
  draft: ((signal: AbortSignal) => DraftProposal | Promise<DraftProposal>) | null
  previewDisabled?: boolean
  keepRejectedDraft?: boolean
  useServerCandidate?: boolean
  onPreview?: (batch: SemanticBatch | null, canonicalSnapshot?: string) => void
  onDiscardDraft?: () => void
  onConflict?: () => void
  validatePreview?: (body: SemanticBatch, result: SemanticBatchPreview) => string | undefined
  previewFailure?: (error: unknown) => string | undefined
  staleMessage?: string
  staleShotLabelMessage?: string
  expectedShotLabelVersion?: number
  verifyBasis?: (signal: AbortSignal) => Promise<string | undefined>
  children: ReactNode
}) {
  const zh = useTranslation().locale.startsWith('zh')
  const picture = edit === 'picture update'
  const label = picture && zh ? '画面替换' : edit[0].toUpperCase() + edit.slice(1)
  const locked = disabled || access.blocked
  const context = !locked && tenant && head && draft
    ? JSON.stringify([tenant, head.projectId, refId, head.revisionId, head.contentHash, inputIdentity, expectedShotLabelVersion]) : null
  const [plan, setPlan] = useState<RangePlan | null>(null)
  const [retry, setRetry] = useState<RangePlan | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [failed, setFailed] = useState(false)
  const reading = useRef<AbortController | null>(null)
  const writing = useRef<AbortController | null>(null)
  useLayoutEffect(() => {
    setPlan(null)
    if (rangeLabels && !retry && !writing.current) setMessage('')
    if (!writing.current) setBusy(false)
    return () => {
      reading.current?.abort()
      reading.current = null
    }
  }, [context])
  const unlock=useRef(access.release)
  unlock.current=access.release
  const pending=useRef(false)
  pending.current=!!retry
  useEffect(() => () => {
    if(writing.current || pending.current)unlock.current()
    writing.current?.abort()
  }, [])
  useEffect(() => subscribeOidcSessionRetirement(() => {
    reading.current?.abort()
    writing.current?.abort()
    setPlan(null); setRetry(null); setRecovery(undefined); setBusy(false); setMessage('')
    if (retry || writing.current) access.release()
  }), [retry, access])
  // Store only the confirmed immutable request in the same verified tab/session.
  // Never restore the search text, preview or draft. A read alone cannot confirm a write.
  const [recovery, setRecovery] = useState<{scope:string;key:string}>()
  const recoveryKey = recovery && recovery.scope===rangeScope ? recovery.key : null
  useEffect(() => {
    let live = true
    setRecovery(undefined)
    if (rangeScope) void getOidcSessionKey().then(key => {
      if (live && key) setRecovery({scope:rangeScope,key:'range-request-v1:' + JSON.stringify([key, rangeScope])})
    }).catch(() => undefined)
    return () => { live = false }
  }, [rangeScope])
  useLayoutEffect(() => {
    if (!recoveryKey || refId && refId!=='main' || !head || locked || retry || writing.current || !rangeLabels) return
    try {
      const value = sessionStorage.getItem(recoveryKey)
      if (!value) return
      const pending: RangePlan = JSON.parse(value)
      const { body } = pending
      if (pending.tenant === tenant && pending.project === head.projectId && !body.refId &&
          pending.candidate && /^[a-f0-9]{64}$/.test(pending.digest) && body.batchId &&
          body.operations.length > 0 && body.operations.length <= 3 &&
          (picture ? body.operations.length<=2 && body.operations[0].definitionId==='timeline.clip.picture-source.replace' &&
            (body.operations.length===1 || body.operations[1].definitionId==='timeline.clip.transform.set' &&
              JSON.stringify(body.operations[0].target)===JSON.stringify(body.operations[1].target))
            : body.operations.every(op => ['timeline.trim','timeline.clip.split','timeline.delete'].includes(op.definitionId))) &&
          access.claim()) {
        setRetry({ ...pending, display: body, ranges: [] })
        setMessage(rangeLabels.unknown)
      }
    } catch { /* No valid local recovery record. */ }
  }, [recoveryKey, head, tenant, locked, retry, refId])
  const visible = plan && plan.context === context ? plan : null

  useLayoutEffect(() => {
    if (!onPreview) return
    if (visible?.canonicalSnapshot) onPreview(visible.display, visible.canonicalSnapshot)
    else onPreview(visible?.display ?? null)
    return () => onPreview(null)
  }, [visible, onPreview])

  async function preview() {
    if (!context || !tenant || !head || !draft || reading.current || writing.current || retry || !access.canStart()) return
    const request = new AbortController()
    reading.current = request
    setBusy(true); setPlan(null); setMessage(''); setFailed(false)
    try {
      const draftResult = draft(request.signal)
      const proposal = draftResult instanceof Promise ? await draftResult : draftResult
      if (request.signal.aborted || reading.current !== request) return
      const operations = 'steps' in proposal ? proposal.steps : [proposal.step]
      const step = operations[0]
      const { ranges, pinnedCandidate } = proposal
      const basis = proposal.proposalBasis?.length ? await prepareProposalBasis(proposal.proposalBasis) : []
      if (request.signal.aborted || reading.current !== request) return
      const versions = new Set(basis.flatMap(item => item.savedLabelVersion ?? []))
      if (versions.size > 1) throw new Error('The selected suggestions use different saved label versions.')
      const labelVersion = versions.values().next().value ?? expectedShotLabelVersion
      const body: SemanticBatch = { batchId: pinnedCandidate?.batchId ?? crypto.randomUUID(), baseRevisionId: head.revisionId,
        baseContentHash: head.contentHash, ...(refId ? { refId } : {}),
        ...(pinnedCandidate?.message ? { message: pinnedCandidate.message } : {}),
        ...(labelVersion === undefined ? {} : { expectedShotLabelVersion: labelVersion }),
        ...(basis.length ? { proposalBasis: basis } : {}), operations }
      if (verifyBasis) {
        const issue = await verifyBasis(request.signal)
        if (request.signal.aborted || reading.current !== request) return
        if (issue) { setFailed(true); setMessage(issue); return }
      }
      const result = await FormalRenderAPI.previewBatch(tenant, head.projectId, body, request.signal)
      if (request.signal.aborted || reading.current !== request) return
      if (verifyBasis) {
        const issue = await verifyBasis(request.signal)
        if (request.signal.aborted || reading.current !== request) return
        if (issue) { setFailed(true); setMessage(issue); return }
      }
      const mismatch = pinnedCandidate && (pinnedCandidate.digest !== result.batchDigest
        || pinnedCandidate.contentHash !== result.finalCandidateHash
        || result.batchId !== body.batchId || result.baseRevisionId !== body.baseRevisionId
        || result.baseContentHash !== body.baseContentHash)
      const issue = mismatch ? 'The candidate and Batch preview differ. Preview again before confirming.'
        : validatePreview?.(body, result)
      if (issue) {
        setFailed(true)
        setMessage(issue)
        return
      }
      let display = body
      if (step.definitionId === 'timeline.subtitle.cue.set') {
        const font = result.resolvedSubtitleFont
        if (!font) throw new Error('Subtitle preview did not resolve a font')
        // Keep the submitted body (including omitted/default intent) intact for Apply/replay.
        display = { ...body, operations: [{ ...step, parameters: { ...step.parameters, fontProfile: font.id } }] }
        ranges.push(`Preview font: ${font.label} (${font.id})`)
      }
      let canonicalSnapshot = pinnedCandidate?.canonicalSnapshot
      // Picture previews expose the ordered step hashes, not a canonical snapshot.
      const placement = step.definitionId==='timeline.clip.picture-source.replace' && 'clipId' in step.target ? step.target.clipId : undefined
      if (picture && (!placement || result.outcomes?.length!==operations.length ||
          result.outcomes.some((out,i)=>out.index!==i || out.status!=='APPLIED') ||
          !proposal.pictureEnd || result.steps.some(part=>part.changes.length!==1 ||
            !part.changes[0].primary || part.changes[0].identity!=='replace('+placement+','+proposal.pictureEnd+')') ||
          result.batchId !== body.batchId || result.baseRevisionId !== body.baseRevisionId ||
          result.baseContentHash !== body.baseContentHash || result.noOp !== false || !result.finalCandidateHash ||
          result.steps.length !== operations.length || result.steps[result.steps.length-1]?.candidateHash !== result.finalCandidateHash ||
          result.steps.some((step,i)=>step.index!==i || step.definitionId!==operations[i].definitionId))) {
        throw new Error(zh ? '画面预览不匹配，请重新选择位置并核对。' : 'Picture preview mismatch. Select and review the placement again.')
      }
      if (useServerCandidate) {
        if (result.batchId !== body.batchId || result.baseRevisionId !== body.baseRevisionId
            || result.baseContentHash !== body.baseContentHash || !result.canonicalTimelineJson || !result.finalCandidateHash
            || !await verifySavedSnapshotContent(result.canonicalTimelineJson, result.finalCandidateHash)) {
          throw new Error('The server preview could not be verified on this revision.')
        }
        if (request.signal.aborted || reading.current !== request) return
        canonicalSnapshot = result.canonicalTimelineJson
      }
      setPlan({ tenant, project: head.projectId, context, body, display, candidate: rangeLabels ? result.finalCandidateHash : undefined, digest: result.batchDigest, ranges, canonicalSnapshot })
    } catch (error) {
      if (!request.signal.aborted) {
        setFailed(true)
        const status = (error as {response?: { status?: number }})?.response?.status
        if (status === 401 || status === 403) rangeDenied?.()
        setMessage(previewFailure?.(error) ?? (error as {response?: {data?: {detail?: string}}}).response?.data?.detail
          ?? (error instanceof Error ? error.message : label + ' preview unavailable.'))
        if (!keepRejectedDraft && (error as { response?: { status?: number } }).response?.status === 422) onDiscardDraft?.()
      }
    } finally {
      if (reading.current === request) {
        reading.current = null
        setBusy(false)
      }
    }
  }

  function clearPending() {
    if (recoveryKey) sessionStorage.removeItem(recoveryKey)
  }
  async function confirm() {
    const attempt = retry ?? visible
    if (!attempt || (rangeLabels && (!access.canStart() || access.blocked)) || writing.current || reading.current || (!retry && locked) || !access.claim()) return
    if (retry && (attempt.tenant !== tenant || (head && attempt.project !== head.projectId) || attempt.body.refId !== refId)) {
      setRetry(null); access.release(); setMessage('Editing scope changed. Check revision history.'); return
    }
    const request = new AbortController()
    writing.current = request
    setBusy(true); setMessage(''); setFailed(false)
    let retain = false
    try {
      if (rangeLabels) {
        const session = await getOidcSessionKey().catch(()=>null)
        if(request.signal.aborted || !session || recoveryKey!=='range-request-v1:'+JSON.stringify([session,rangeScope])) {
          setMessage(rangeLabels.unknown); return
        }
      }
      if (retry && rangeLabels) {
        // Never retry on stale access. The original immutable batch is the only permitted replay.
        retain = true
        const authorized = await readback().catch(() => undefined)
        if (request.signal.aborted || authorized?.projectId !== attempt.project || (refId ?? 'main') !== (attempt.body.refId ?? 'main')) {
          setMessage(rangeLabels.unknown)
          return
        }
        retain = false
      }
      if (!retry && verifyBasis) {
        const issue = await verifyBasis(request.signal)
        if (request.signal.aborted) return
        if (issue) { setPlan(null); setFailed(true); setMessage(issue); return }
      }
      if (rangeLabels && !retry) {
        if (!recoveryKey) { setMessage(rangeLabels.unknown); return }
        const { body, digest, tenant, project, candidate } = attempt
        try {
          if(sessionStorage.getItem(recoveryKey)){setMessage(rangeLabels.unknown);return}
          sessionStorage.setItem(recoveryKey, JSON.stringify({ body, digest, tenant, project, candidate })) }
        catch { setMessage(rangeLabels.unknown); return }
      }
      const receipt = await FormalRenderAPI.commitBatch(attempt.tenant, attempt.project, attempt.body,
        attempt.body.baseRevisionId, attempt.digest, request.signal, ...(attempt.candidate ? [attempt.candidate] : []))
      if (request.signal.aborted) return
      clearPending()
      setPlan(null); setRetry(null)
      const operations = attempt.body.operations
      onAccepted(attempt.body.baseRevisionId, attempt.body.baseContentHash, receipt, operations[operations.length - 1], operations)
      const current = await readback().catch(() => undefined)
      setMessage(rangeLabels ? rangeLabels.verified + ' ' + receipt.revisionId : (receipt.revisionId === attempt.body.baseRevisionId ? label + ' created no revision at ' : label + ' accepted at revision ')
        + receipt.revisionId + '.' + (current ? (current.revisionId === receipt.revisionId && current.contentHash === receipt.contentHash
          ? '' : ' Current HEAD is ' + current.revisionId + '.') : ' Reload HEAD to refresh the editor.'))
    } catch (error) {
      if (request.signal.aborted) return
      const response = (error as {response?: {status: number; data?: {detail?: string; errorCode?: string}}}).response
      setFailed(true); setPlan(null)
      if (rangeLabels && (response?.status === 401 || response?.status === 403)) {
        if (retry) { retain = true; setRetry(attempt) }
        else clearPending()
        rangeDenied?.()
        return
      }
      if (!response || response.status >= 500 || response.status === 429) {
        const latest = await readback().catch(() => undefined)
        if (request.signal.aborted) return
        if (latest && latest.revisionId !== attempt.body.baseRevisionId) {
          setRetry(null)
          const detail = await timelineQueryGateway.getRevision(latest.projectId, latest.revisionId).catch(() => undefined)
          if (request.signal.aborted) return
          const trace = detail?.ok && detail.value.authoredByCaller ? detail.value.editReceipt : undefined
          if (latest.projectId === attempt.project && trace?.batchId === attempt.body.batchId &&
              trace.batchDigest === attempt.digest && trace.baseRevisionId === attempt.body.baseRevisionId &&
              trace.finalCandidateHash === latest.contentHash && (!attempt.candidate || latest.contentHash === attempt.candidate)) {
            const operations = attempt.body.operations
            clearPending()
            onAccepted(trace.baseRevisionId, attempt.body.baseContentHash, latest, operations[operations.length - 1], operations)
            await readback().catch(() => undefined)
            setFailed(false); setMessage((rangeLabels?.verified ?? label + ' confirmed from revision ') + latest.revisionId + '.')
          } else {
            if (rangeLabels) {
              retain = true
              setRetry(attempt)
              setMessage(rangeLabels.unknown)
              return
            }
            onConflict?.()
            setMessage(label + ' outcome unknown. HEAD advanced. Inspect history before previewing again.')
          }
          return
        }
        retain = true
        setRetry(attempt)
        setMessage(rangeLabels?.unknown ?? label + ' outcome unknown. Retry sends the original confirmed request.')
      } else {
        clearPending()
        setRetry(null)
        if (response.status === 409 && response.data?.errorCode === 'SHOT_LABEL_VERSION_CHANGED') {
          setMessage(staleShotLabelMessage ?? 'Saved shot labels changed. Plan the editorial template again and Preview.')
          return
        }
        if ((response.status === 409 || response.status === 412) && onConflict) {
          onConflict()
          const latest = await readback().catch(() => undefined)
          if (request.signal.aborted) return
          setMessage(latest
            ? label + ' conflict. Current HEAD is ' + latest.revisionId + '. Review the latest content and preview again.'
            : label + ' conflict. Reload HEAD before previewing again.')
          return
        }
        setMessage(response.status === 409 || response.status === 412 ? (staleMessage ?? label + ' conflict. Reload HEAD and preview again.')
          : response.data?.detail ?? label + ' rejected.')
      }
    } finally {
      writing.current = null
      if (!retain) access.release()
      setBusy(false)
    }
  }

  if (rangeLabels && !children && !retry && !message && !busy) return null
  return <section aria-label={rangeLabels ? label : label + ' edit'}>
    <fieldset disabled={locked || !!retry || !!writing.current}>
      <legend>{rangeLabels ? label : label + ' edit'}</legend>
      {rangeLabels && !retry && <small>{zh
        ? '如果上次提交后切换了账号、会话或分支，请先在原项目的修订历史中核对结果，再决定是否编辑。'
        : 'Changed account, session or branch after submitting? Check revision history in the original project before editing again.'}</small>}
      {rangeLabels && retry ? null : children}
      <Button hidden={!!rangeLabels && (!!retry || !children)} disabled={busy || !context || previewDisabled} onClick={() => void preview()}>{rangeLabels?.preview ?? 'Preview ' + edit}</Button>
      {visible && <div aria-label={label + ' preview'}>{visible.ranges.map(line => <p key={line}>{line}</p>)}
        {rangeLabels && <p>{rangeLabels.result} · {visible.candidate} · {visible.body.batchId} · {visible.digest}</p>}
        <Button disabled={busy || (!!rangeLabels && !recoveryKey)} onClick={() => void confirm()}>{confirmLabel ?? 'Confirm ' + edit}</Button>
        <Button disabled={busy} onClick={() => { setPlan(null); onDiscardDraft?.() }}>{rangeLabels?.cancel ?? 'Cancel ' + edit}</Button>
      </div>}
    </fieldset>
    {retry && <Button disabled={busy || access.blocked} onClick={() => void confirm()}>{rangeLabels?.retry ?? 'Retry confirmed ' + edit}</Button>}
    {message && <p role={failed ? 'alert' : 'status'}>{message}</p>}
  </section>
}
