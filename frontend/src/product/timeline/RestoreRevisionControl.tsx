import { timelineRejection } from '../../api/creative-revisions'
import { readEditingBranch } from '../../api/app/timeline-query.gateway'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { projectSnapshotJson } from './timeline-projection'
import { formatRational } from './trim'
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
  intent?: 'restore' | 'undo' | 'adopt'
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
    {!plan && <Button disabled={access.blocked || phase !== 'idle'} onClick={() => void preview()}>{intent === 'adopt' ? '预览采纳' : 'Preview '+intent}</Button>}
    {plan && <>
      <PropertyRow label={undo ? "Revision before the edit" : "Restore source"}><code>{source}</code></PropertyRow>
      <PropertyRow label="Expected editing head"><code>{plan.body.baseRevisionId}</code></PropertyRow>
      <PropertyRow label="Restored content hash"><code>{plan.candidateHash}</code></PropertyRow>
      <p>{plan.noOp ? 'The content already matches the editing head.' : 'Confirm to append this content as a new revision.'}</p>
      <Button variant="primary" disabled={access.blocked || phase === 'applying'} onClick={() => void apply()}>
        {phase === 'retry' ? `Retry confirmed ${intent}` : intent === 'adopt' ? '确认采纳剪辑' : 'Confirm '+intent}
      </Button>
      <Button disabled={access.blocked || phase === 'applying'} onClick={() => { setPlan(null); setPhase('idle'); setMessage(''); access.release() }}>Discard {intent}</Button>
    </>}
    {message && <p role="alert">{message}</p>}
  </section>
}

function timings(json: string) {
  return new Map(projectSnapshotJson(json).clips.map(clip => {
    const e = clip.effect
    return [clip.clipId, [clip.trackId, clip.artifactId,
      '位置 ' + formatRational(clip.start) + '…' + formatRational(clip.end),
      '取材 ' + formatRational(clip.sourceStart) + '…' + formatRational(clip.sourceEnd),
      '亮度 / 对比度 / 饱和度 ' + [e.brightness, e.contrast, e.saturation].join(' / '),
      '灰度 ' + e.grayscale + ' · 模糊 ' + (e.blurRadiusPixels ?? 0),
      '淡入 / 淡出 ' + e.fadeInSeconds + ' / ' + e.fadeOutSeconds].join(' · ')] as const
  }))
}

export function TimelineCandidates({ branches, head, tenantId, access, onRefresh, onDraft }: {
  branches: string[]
  head: CanonicalHeadReference
  tenantId: string
  access: EditorCommandAccess
  onRefresh: (message: string) => Promise<void>
  onDraft: (hasDraft: boolean) => void
}) {
  const [pin, setPin] = useState<{ branch: string; revision: string; digest: string; rejected: boolean; rows: string[] }>()
  const [busy, setBusy] = useState(false)
  const [failed, setFailed] = useState(false)
  const [draft, setDraft] = useState(false)
  async function compareBranch(branch: string) {
    setBusy(true); setFailed(false); setPin(undefined)
    try {
      const branchView = await readEditingBranch(head.projectId, branch)
      if (!branchView.ok) throw Error()
      const candidate = branchView.value.head
      const [left, right] = await Promise.all([head, candidate].map(async ref => {
        const saved = await FormalRenderAPI.snapshot(ref.projectId, ref.revisionId)
        if (!await verifySavedSnapshotContent(saved.canonicalTimelineJson, ref.contentHash)) throw Error()
        return timings(saved.canonicalTimelineJson)
      }))
      const rows = Array.from(new Set([...left.keys(), ...right.keys()])).filter(key => left.get(key) !== right.get(key))
        .map(key => key + ' · ' + (left.get(key) ?? '无') + ' → ' + (right.get(key) ?? '无'))
      const rejected = await timelineRejection(tenantId, head.projectId, candidate.revisionId, candidate.contentHash)
      setPin({ branch, revision: candidate.revisionId, digest: candidate.contentHash, rejected, rows })
    } catch { setFailed(true) } finally { setBusy(false) }
  }
  async function reject() {
    if (!pin) return
    setBusy(true); setFailed(false)
    try {
      const rejected = await timelineRejection(tenantId, head.projectId, pin.revision, pin.digest, true)
      setPin({ ...pin, rejected })
    } catch { setFailed(true) } finally { setBusy(false) }
  }
  return <details className="revision-desk"><summary>剪辑候选 · 比较与采纳</summary>
    {branches.filter(branch => branch !== 'main').map(branch =>
      <Button key={branch} disabled={busy || draft || access.blocked} onClick={() => void compareBranch(branch)}>比较 {branch}</Button>)}
    {failed && <p role="alert">无法核对候选，请重试。</p>}
    {pin && <>
      <p>{pin.branch} · 固定修订 {pin.revision} · {pin.digest}</p>
      <p>当前 → 候选 · {pin.rows.length} 处片段时序或基础效果差异。采纳将恢复整份剪辑，请核对双屏预览。</p>
      {pin.rows.map(row => <p key={row}>{row}</p>)}
      {pin.rejected ? <p>已否决该版本，保留分支与历史。</p> : <>
        <Button disabled={busy || draft || access.blocked} onClick={() => void reject()}>否决此剪辑版本</Button>
        {!busy && <RestoreRevisionControl key={pin.revision} head={head} source={pin.revision} tenantId={tenantId}
          access={access} intent="adopt" onDraft={setDraft} onRefresh={onRefresh} />}
      </>}
    </>}
    <DraftNotice active={draft} notify={onDraft} />
  </details>
}

function DraftNotice({ active, notify }: { active: boolean; notify(value: boolean): void }) {
  useEffect(() => { notify(active); return () => notify(false) }, [active, notify])
  return null
}
