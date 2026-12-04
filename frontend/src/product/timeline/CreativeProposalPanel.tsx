import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import { proposalLibrary, type ProposalDraft, type ProposalReview, type ProposalOutcome, type ProposalVersion, type ProposalSummary } from '../../api/creative-proposals'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { verifySavedSnapshotContent } from './snapshot-integrity'

interface Props {
  head: CanonicalHeadReference; tenant: string; timeline: TimelineProjection; disabled: boolean; access: EditorCommandAccess
  drawCandidate: (v: { revisionId: string; canonicalTimelineJson: string; kind: 'recipe' } | null) => void
  accepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }) => void
  readback: () => Promise<unknown>
}
function failure(err: unknown) {
  const e = err as { response?: { data?: { detail?: string } }; message?: string }
  return e.response?.data?.detail || e.message || 'Proposal request failed'
}
export function CreativeProposalPanel({ head,tenant,timeline,disabled,access,drawCandidate,accepted,readback }: Props) {
  const api = useMemo(() => proposalLibrary(tenant,head.projectId),[tenant,head.projectId])
  const [open,setOpen] = useState(false)
  const [rows,setRows] = useState<ProposalSummary[]>([])
  const [versions,setVersions] = useState<ProposalVersion[]>([])
  const [saved,setSaved] = useState<ProposalVersion>()
  const [draft,setDraft] = useState<ProposalDraft>()
  const [review,setReview] = useState<ProposalReview>()
  const [outcome,setOutcome] = useState<ProposalOutcome>()
  const [undo,setUndo] = useState<Awaited<ReturnType<typeof api.undoReview>>>()
  const [suggestion,setSuggestion] = useState<Awaited<ReturnType<typeof api.ask>>>()
  const [target,setTarget] = useState('')
  const [time,setTime] = useState('')
  const [position,setPosition] = useState('')
  const [prompt,setPrompt] = useState('')
  const [message,setMessage] = useState('')
  const [busy,setBusy] = useState(false)
  const epoch = useRef(0)
  const clips = timeline.tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const pending = JSON.stringify(draft) !== JSON.stringify(saved?.draft)
  const current = rows.find(p => p.proposalId === saved?.proposalId)
  const editable = !current?.closed && !current?.acceptedVersion && (!saved || saved.version === current?.currentVersion)
  function invalidate() { epoch.current++; setReview(undefined); setUndo(undefined); setSuggestion(undefined); setMessage('') }
  useLayoutEffect(() => { invalidate(); return () => { epoch.current++ } },[head.revisionId,head.contentHash,disabled,access.blocked])
  useLayoutEffect(() => {
    const pic = review?.preview ?? undo
    if (!open || !pic || disabled || access.blocked) return
    drawCandidate({ revisionId: pic.baseRevisionId,canonicalTimelineJson:pic.canonicalTimelineJson,kind:'recipe' })
    return () => drawCandidate(null)
  },[open,review,undo,drawCandidate,disabled,access.blocked])
  useEffect(() => {
    if (!open) return
    let active = true
    void api.list().then(values => { if (active) setRows(values) }).catch(e => { if (active) setMessage(failure(e)) })
    return () => { active = false }
  },[open,api])
  function edit(next: ProposalDraft) { invalidate(); setDraft(next) }
  function adoptVersion(v?: ProposalVersion) {
    invalidate(); setSaved(v); setDraft(v?.draft); setTarget(v?.draft.split?.placement.clipId ?? v?.draft.recipe?.bindings[0]?.clipId ?? '')
    setTime(v?.draft.split?.timelineTime ?? ''); setPosition(''); setPrompt('')
  }
  async function openId(id: string) {
    invalidate(); setVersions([]); setOutcome(undefined); adoptVersion()
    if (!id) return
    const visit = epoch.current
    try {
      const [all,result] = await Promise.all([api.history(id),api.outcome(id)])
      if (visit !== epoch.current) return
      setVersions(all); setOutcome(result); adoptVersion(all[0])
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  async function save(value: ProposalDraft, origin: 'MANUAL' | 'PAGE_AI') {
    invalidate(); const visit = epoch.current; setBusy(true)
    try {
      const v = await api.save(value,origin,saved)
      const [all,list,result] = await Promise.all([api.history(v.proposalId),api.list(),api.outcome(v.proposalId)])
      if (visit !== epoch.current) return
      setVersions(all); setRows(list); setOutcome(result); adoptVersion(v); setMessage('Saved proposal version ' + v.version)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) } finally { setBusy(false) }
  }
  function plainDraft(): ProposalDraft | undefined {
    const clip = clips.find(c => c.clipId === target)
    if (!clip || !time) return
    return { title: draft?.title ?? 'Split ' + clip.clipId, refId:'main', baseRevisionId:draft?.baseRevisionId ?? head.revisionId,
      baseContentHash:draft?.baseContentHash ?? head.contentHash,split:{ placement:{ slot:'',clipId:clip.clipId,artifactId:clip.artifactId,
        contentDigest:clip.contentDigest,streamId:clip.mediaStreamId },timelineTime:time },adjustments:[] }
  }
  async function preview() {
    if (!saved || pending) return
    invalidate(); const visit = epoch.current
    try {
      const result = await api.preview(saved)
      if (result.version.contentDigest !== saved.contentDigest || result.version.proposalId !== saved.proposalId || result.version.version !== saved.version
          || result.preview.baseRevisionId !== head.revisionId || result.preview.baseContentHash !== head.contentHash
          || !await verifySavedSnapshotContent(result.baseTimelineJson,head.contentHash)
          || !await verifySavedSnapshotContent(result.preview.canonicalTimelineJson,result.preview.finalCandidateHash)) throw Error('Proposal preview pin mismatch')
      if (visit === epoch.current) setReview(result)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  async function confirm(direction: 'adopt' | 'undo') {
    if (!saved || (direction === 'adopt' ? !review : !undo) || !access.claim()) return
    setBusy(true)
    try {
      const plan = direction === 'adopt' ? review!.preview : undo!
      const result = direction === 'adopt' ? await api.confirm(saved,review!.reviewDigest) : await api.undo(saved.proposalId,plan.batchDigest)
      if (result.batchId !== plan.batchId || result.batchDigest !== plan.batchDigest || result.baseRevisionId !== plan.baseRevisionId
          || result.newContentHash !== plan.finalCandidateHash) throw Error('Receipt differs from the reviewed plan')
      if (direction === 'adopt' && result.newRevisionId && !result.replayed) accepted(plan.baseRevisionId,plan.baseContentHash,{ revisionId:result.newRevisionId,contentHash:result.newContentHash })
      invalidate(); setOutcome(await api.outcome(saved.proposalId)); setRows(await api.list()); setMessage('Recorded ' + result.status); await readback()
    } catch (e) { invalidate(); setMessage(failure(e)) } finally { setBusy(false); access.release() }
  }
  async function prepareUndo() {
    if (!saved) return
    invalidate(); const visit = epoch.current
    try {
      const plan = await api.undoReview(saved.proposalId)
      if (plan.baseRevisionId !== head.revisionId || plan.baseContentHash !== head.contentHash
          || !await verifySavedSnapshotContent(plan.canonicalTimelineJson,plan.finalCandidateHash)) throw Error('Timeline advanced; inspect revision history')
      if (visit === epoch.current) setUndo(plan)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  async function ask() {
    invalidate(); const visit = epoch.current
    try {
      const result = await api.ask(prompt,head.revisionId,target || null,saved)
      if (visit === epoch.current && result.expectedVersion === (saved?.version ?? 0) && (result.proposalId ?? null) === (saved?.proposalId ?? null)) setSuggestion(result)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  const bound = draft?.recipe?.bindings.map(b => b.clipId)
  return <section aria-label="Shared creative proposals">
    <Button type="button" aria-expanded={open} onClick={() => { invalidate(); setOpen(!open) }}>Shared proposals</Button>
    {open && <fieldset disabled={busy || disabled || access.blocked}>
      <legend>Project proposals</legend>
      <label>Proposal <select aria-label="Project proposal" value={saved?.proposalId ?? ''} onChange={e => void openId(e.target.value)}>
        <option value="">New proposal</option>{rows.map(p => <option key={p.proposalId} value={p.proposalId}>{p.title} · v{p.currentVersion}{p.acceptedVersion ? ' · adopted' : p.closed ? ' · closed' : ''}</option>)}
      </select></label>
      <Button type="button" onClick={() => void api.list().then(setRows).catch(e => setMessage(failure(e)))}>Refresh proposals</Button>
      {saved && <label>Version <select aria-label="Proposal version" value={saved.version} onChange={e => adoptVersion(versions.find(v => v.version === Number(e.target.value)))}>
        {versions.map(v => <option key={v.version} value={v.version}>v{v.version} · {v.origin} · {v.authorId}</option>)}</select></label>}
      {saved && <p>Saved basis <code>{saved.draft.baseRevisionId}</code> · <code>{saved.contentDigest}</code></p>}
      {editable && <>
        <label>Picture <select aria-label="Proposal picture" value={target} onChange={e => { invalidate(); setTarget(e.target.value); setPosition('') }}>
          <option value="">Choose a placement</option>{clips.filter(c => !bound || bound.includes(c.clipId)).map(c => <option key={c.clipId} value={c.clipId}>{c.clipId}</option>)}
        </select></label>
        {draft?.recipe ? <>
          <label>Horizontal position (composition micros) <Input type="number" value={position} onChange={e => { invalidate(); setPosition(e.target.value) }} /></label>
          <Button type="button" disabled={!target || position === '' || !Number.isInteger(Number(position))} onClick={() => {
            edit({ ...draft,adjustments:[...draft.adjustments.filter(a => a.clipId !== target || a.field !== 'POSITION_X_MICROS'),
              { clipId:target,field:'POSITION_X_MICROS',value:Number(position) }] }); setPosition('')
          }}>Stage position</Button>
          {draft.adjustments.map((a,i) => <p key={a.clipId + a.field + a.keyTime}>{a.clipId} · {a.field} {a.keyTime} → {a.value}
            <Button type="button" onClick={() => edit({ ...draft,adjustments:draft.adjustments.filter((_,n) => n !== i) })}>Remove adjustment</Button></p>)}
        </> : <>
          <label>Split at timeline seconds (ticks/scale) <Input value={time} onChange={e => { invalidate(); setTime(e.target.value) }} /></label>
          <Button type="button" disabled={!target || !time} onClick={() => { const next = plainDraft(); if (next) edit(next) }}>Stage split</Button>
        </>}
        {draft && draft.baseRevisionId !== head.revisionId && <Button type="button" onClick={() => edit({ ...draft,baseRevisionId:head.revisionId,baseContentHash:head.contentHash })}>Rebind draft to current timeline</Button>}
        <Button type="button" disabled={!draft || !pending} onClick={() => { if (draft) void save(draft,'MANUAL') }}>Save proposal version</Button>
        <label>Ask page AI <textarea aria-label="Proposal conversation" value={prompt} onChange={e => { invalidate(); setPrompt(e.target.value) }} /></label>
        <Button type="button" disabled={!prompt.trim() || pending} onClick={() => void ask()}>Suggest adjustment</Button>
        {suggestion && <div role="status">{suggestion.message}
          {suggestion.draft && <Button type="button" onClick={() => { if (suggestion.draft) void save(suggestion.draft,'PAGE_AI') }}>Save AI suggestion as version</Button>}
          <Button type="button" onClick={invalidate}>Decline suggestion</Button></div>}
        {saved && <Button type="button" disabled={pending || position !== '' || (draft?.split && time !== draft.split.timelineTime) || undefined} onClick={() => void preview()}>Review shared proposal</Button>}
      </>}
      {saved && <details><summary>Version changes and source pins</summary><pre>{JSON.stringify({ previous: versions.find(v => v.version === saved.predecessor)?.draft, current: draft },null,2)}</pre></details>}
      {review && <><ol aria-label="Reviewed proposal operations">{review.effective.operations.map((op,i) => <li key={i}>{op.target.clipId} · {op.definitionId}
        <details><summary>Saved placement, recipe defaults and proposed values</summary><pre>{JSON.stringify({ saved:JSON.parse(review.baseTimelineJson).tracks.flatMap((t: { clips: { clipId: string }[] }) => t.clips).find((c: { clipId: string }) => c.clipId === op.target.clipId),
          from:review.defaults[i].parameters,to:op.parameters },null,2)}</pre></details></li>)}</ol>
        <p>{review.approvingActor} · <code>{review.preview.finalCandidateHash}</code></p>
        <Button type="button" onClick={() => void confirm('adopt')}>Confirm shared proposal</Button></>}
      {outcome?.receipt && <><p>Adopted v{outcome.acceptedVersion} by {outcome.acceptedBy} · {outcome.receipt.status} · <code>{outcome.receipt.newRevisionId}</code></p>
        {outcome.receipt.newRevisionId === head.revisionId && <Button type="button" onClick={() => void prepareUndo()}>Review proposal Undo</Button>}</>}
      {undo && <Button type="button" onClick={() => void confirm('undo')}>Confirm proposal Undo</Button>}
      {saved && !current?.closed && <Button type="button" onClick={() => { invalidate(); void api.close(saved).then(async result => {
        setOutcome(result); setRows(await api.list())
      }).catch(e => setMessage(failure(e))) }}>Close proposal</Button>}
      {message && <p role="status">{message}</p>}
    </fieldset>}
  </section>
}
