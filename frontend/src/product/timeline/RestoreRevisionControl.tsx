import { useEffect, useRef, useState } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { Button, PropertyRow } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'

interface RestorePreview {
  body: SemanticBatch
  digest: string
  candidateHash: string
  noOp: boolean
}

export function RestoreRevisionControl({ head, source, tenantId, access, onRefresh, onDraft, intent = 'restore' }: {
  head: CanonicalHeadReference
  source: string
  tenantId: string
  access: EditorCommandAccess
  onDraft?: (hasDraft: boolean) => void
  intent?: 'restore' | 'undo'
  onRefresh: (message: string) => Promise<void>
}) {
  const undo = intent === 'undo'
  const action = undo ? 'Undo' : 'Restore'
  const [plan, setPlan] = useState<RestorePreview | null>(null)
  const [phase, setPhase] = useState<'idle' | 'previewing' | 'applying' | 'retry'>('idle')
  const [message, setMessage] = useState('')
  const request = useRef<AbortController | null>(null)
  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => {
    onDraft?.(Boolean(plan) || phase === 'previewing')
    return () => onDraft?.(false)
  }, [onDraft, phase, plan])

  async function preview() {
    if (request.current || phase !== 'idle' || !access.canStart()) return
    const controller = new AbortController()
    request.current = controller
    setPhase('previewing')
    setMessage('')
    setPlan(null)
    const body: SemanticBatch = {
      batchId: crypto.randomUUID(), baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      operations: [{ definitionId: 'timeline.revision.restore', version: '1.0', parameters: { sourceRevisionId: source } }],
    }
    try {
      const result = await FormalRenderAPI.previewRestore(tenantId, head.projectId, body, controller.signal)
      if (!controller.signal.aborted) setPlan({
        body, digest: result.batchDigest, candidateHash: result.finalCandidateHash, noOp: result.noOp,
      })
    } catch {
      if (!controller.signal.aborted) setMessage(`${action} preview unavailable.`)
    } finally {
      if (!controller.signal.aborted) setPhase('idle')
      request.current = null
    }
  }

  async function apply() {
    if (!plan || request.current || !access.claim()) return
    const controller = new AbortController()
    request.current = controller
    setPhase('applying')
    setMessage('')
    let retainOwnership = false
    try {
      const accepted = await FormalRenderAPI.commitBatch(tenantId, head.projectId, plan.body,
        plan.body.baseRevisionId, plan.digest, controller.signal)
      if (controller.signal.aborted) return
      setPlan(null)
      await onRefresh(plan.noOp ? 'The editing head already has this content. No revision was created.'
        : `${action} accepted as revision ${accepted.revisionId}.`)
    } catch (error) {
      if (controller.signal.aborted) return
      const status = (error as { response?: { status?: number } })?.response?.status
      if (status === 409 || status === 412) {
        setPlan(null)
        await onRefresh(undo ? 'The undo confirmation is stale. The newer edit was preserved.'
          : 'The restore confirmation is stale. Select the source and preview again.')
      } else if (status === undefined || status >= 500 || status === 429) {
        retainOwnership = true
        setPhase('retry')
        setMessage(`${action} could not be confirmed. Retry sends the original confirmed request.`)
        return
      } else {
        setPlan(null)
        setMessage(`${action} was rejected (HTTP ${status}).`)
      }
    } finally {
      request.current = null
      if (!retainOwnership) access.release()
    }
    if (!controller.signal.aborted) setPhase('idle')
  }

  return <section aria-label={undo ? "Undo accepted edit" : "Restore historical revision"}>
    {!plan && <Button disabled={access.blocked || phase !== 'idle'} onClick={() => void preview()}>Preview {intent}</Button>}
    {plan && <>
      <PropertyRow label={undo ? "Revision before the edit" : "Restore source"}><code>{source}</code></PropertyRow>
      <PropertyRow label="Expected editing head"><code>{plan.body.baseRevisionId}</code></PropertyRow>
      <PropertyRow label="Restored content hash"><code>{plan.candidateHash}</code></PropertyRow>
      <p>{plan.noOp ? 'The content already matches the editing head.' : 'Confirm to append this content as a new revision.'}</p>
      <Button variant="primary" disabled={access.blocked || phase === 'applying'} onClick={() => void apply()}>
        {phase === 'retry' ? `Retry confirmed ${intent}` : `Confirm ${intent}`}
      </Button>
      <Button disabled={access.blocked || phase === 'applying'} onClick={() => { setPlan(null); setPhase('idle'); setMessage(''); access.release() }}>Discard {intent}</Button>
    </>}
    {message && <p role="alert">{message}</p>}
  </section>
}
