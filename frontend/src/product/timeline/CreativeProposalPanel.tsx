import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useRouter } from '@tanstack/react-router'
import { ProposalSelection } from '../storyboard/ProposalSelection'
import { Button, Input } from '../../components/design-system'
import { proposalLibrary, type ProposalDraft, type ProposalReview, type ProposalOutcome, type ProposalVersion, type ProposalSummary } from '../../api/creative-proposals'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { reconcileProposal, splitTimeError, type ConflictChoices } from './proposal-reconciliation'
import { formatRational, parseRational } from './trim'
import { verifySavedSnapshotContent } from './snapshot-integrity'

interface Props {
  head: CanonicalHeadReference; tenant: string; timeline: TimelineProjection | null; disabled: boolean; access: EditorCommandAccess
  drawCandidate: (v: { revisionId: string; canonicalTimelineJson: string; kind: 'recipe' } | null) => void
  accepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }) => void
  readback: () => Promise<unknown>
}
function failure(err: unknown) {
  const e = err as { response?: { data?: { detail?: string } }; message?: string }
  return e.response?.data?.detail || e.message || 'Proposal request failed'
}
export function CreativeProposalPanel({ head,tenant,timeline,disabled,access,drawCandidate,accepted,readback }: Props) {
  const router = useRouter({warn:false})
  const api = useMemo(() => proposalLibrary(tenant,head.projectId),[tenant,head.projectId])
  const [open,setOpen] = useState(false)
  const [rows,setRows] = useState<ProposalSummary[]>([])
  const [versions,setVersions] = useState<ProposalVersion[]>([])
  const [saved,setSaved] = useState<ProposalVersion>()
  const [draft,setDraft] = useState<ProposalDraft>()
  const [before,compare]=useState(false)
  const link=new URLSearchParams(window.location.hash.slice(1))
  const run=link.get('run')
  const [review,setReview] = useState<ProposalReview>()
  const [outcome,setOutcome] = useState<ProposalOutcome>()
  const [undo,setUndo] = useState<Awaited<ReturnType<typeof api.undoReview>>>()
  const [suggestion,setSuggestion] = useState<Awaited<ReturnType<typeof api.ask>>>()
  const [target,setTarget] = useState('')
  const [time,setTime] = useState('')
  const [localHint,hint]=useState(false)
  const [position,setPosition] = useState('')
  const [prompt,setPrompt] = useState('')
  const [message,setMessage] = useState('')
  const [busy,setBusy] = useState(false)
  const [selectedId,setSelectedId] = useState('')
  const [choices,setChoices] = useState<ConflictChoices>({})
  const [refreshRequired,setRefreshRequired] = useState(false)
  const epoch = useRef(0)
  const listRequest = useRef(0)
  const clips = timeline?.tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips) ?? []
  const selectedClip = clips.find(c => c.clipId === target)
  const split = draft?.split
  const staged = JSON.stringify(draft) !== JSON.stringify(saved?.draft)
  const fieldsChanged = draft?.recipe ? position !== '' : split
    ? target !== split.placement.clipId || time !== split.timelineTime : time !== ''
  const pending = staged || fieldsChanged || !!suggestion?.draft
  const latest = versions[0]
  const competing = saved && latest && latest.version > saved.version
  const current = rows.find(p => p.proposalId === selectedId)
  const historyBehind = !!saved && (current?.currentVersion ?? 0) > (latest?.version ?? 0)
  const active = !current?.closed && !current?.acceptedVersion && !outcome?.closed && !outcome?.acceptedVersion
  const editable = active && (!selectedId || !!saved) && (!competing || pending)
  const splitError = draft?.recipe || draft?.storyboard ? '' : splitTimeError(selectedClip,time)
  const splitMatches = !split || (!splitError && split.placement.clipId === target && split.timelineTime === time
    && split.placement.artifactId === selectedClip?.artifactId && split.placement.streamId === selectedClip?.mediaStreamId
    && split.placement.contentDigest === selectedClip?.contentDigest)
  const bindingsCurrent = !!timeline && (draft?.recipe?.bindings.every(pin => clips.some(c => c.clipId === pin.clipId
    && c.artifactId === pin.artifactId && c.mediaStreamId === pin.streamId && c.contentDigest === pin.contentDigest)) ?? splitMatches)
  const stale = draft && (draft.baseRevisionId !== head.revisionId || draft.baseContentHash !== head.contentHash)
  const canReview = bindingsCurrent && !!saved && editable && !pending && !refreshRequired && !historyBehind && !competing && splitMatches
    && saved.draft.baseRevisionId === head.revisionId && saved.draft.baseContentHash === head.contentHash
  const local = suggestion?.draft ?? draft
  const reconciliation = competing && local && pending ? reconcileProposal(saved.draft,local,latest.draft,head,clips,choices) : undefined
  function invalidate() { compare(false); epoch.current++; setReview(undefined); setUndo(undefined); setMessage('') }
  useLayoutEffect(() => { invalidate(); return () => { epoch.current++; listRequest.current++ } },[head.revisionId,head.contentHash,disabled,access.blocked])
  useEffect(() => {
    if (!pending) return
    if (router?.history) return router.history.block({enableBeforeUnload:true,blockerFn:() => {
      setOpen(true); setMessage('Save or discard pending changes before leaving the editor.')
      return true
    }})
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = '' }
    window.addEventListener('beforeunload',warn)
    return () => window.removeEventListener('beforeunload',warn)
  },[pending,router])
  useLayoutEffect(() => {
    const pic = review?.preview ?? undo
    if (before || !open || !pic || disabled || access.blocked) return
    drawCandidate({ revisionId: pic.baseRevisionId,canonicalTimelineJson:pic.canonicalTimelineJson,kind:'recipe' })
    return () => drawCandidate(null)
  },[before,open,review,undo,drawCandidate,disabled,access.blocked])
  useEffect(() => {
    if (!open) return
    const request = ++listRequest.current
    void api.list().then(values => { if (request === listRequest.current) setRows(values) })
      .catch(e => { if (request === listRequest.current) setMessage(failure(e)) })
    return () => { listRequest.current++ }
  },[open,api])
  function edit(next: ProposalDraft) { invalidate(); setChoices({}); setDraft(next) }
  function adoptVersion(v?: ProposalVersion) {
    invalidate(); setSaved(v); setDraft(v?.draft); setSuggestion(undefined); setChoices({}); setRefreshRequired(false)
    setTarget(v?.draft.split?.placement.clipId ?? v?.draft.recipe?.bindings[0]?.clipId ?? '')
    hint(false); setTime(v?.draft.split?.timelineTime ?? ''); setPosition(''); setPrompt('')
  }
  function canLeave() {
    if (!pending) return true
    setMessage('Save or discard pending changes before switching proposals or versions.')
    return false
  }
  async function openId(id: string,pin?:number) {
    if (!canLeave()) return
    listRequest.current++; adoptVersion(); setSelectedId(id); setVersions([]); setOutcome(undefined)
    if (!id) return
    const visit = epoch.current
    try {
      const [all,result] = await Promise.all([api.history(id),api.outcome(id)])
      if (visit !== epoch.current) return
      setVersions(all); setOutcome(result)
      const choice=pin===undefined?all[0]:all.find(v=>v.version===pin)
      adoptVersion(choice)
      if(!choice)setMessage('Requested version unavailable. Check proposal history.')
      if(pin)document.querySelector('.ff-creative-proposals')?.scrollIntoView?.({block:'nearest'})
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  useEffect(() => {
    const id = new URLSearchParams(window.location.hash.slice(1)).get('proposal')
    if (id && /^[a-f0-9-]{36}$/.test(id)) { setOpen(true); void openId(id,link.has('version')?Number(link.get('version')):undefined) }
  },[api])
  async function refresh() {
    invalidate(); const visit = epoch.current; const request = ++listRequest.current
    try {
      const [list,all,result] = await Promise.all([api.list(),selectedId ? api.history(selectedId) : [],
        selectedId ? api.outcome(selectedId) : undefined])
      if (visit !== epoch.current || request !== listRequest.current) return
      setRows(list); setVersions(all); setOutcome(result); setRefreshRequired(false)
      if (latest?.version !== all[0]?.version) setChoices({})
      if (selectedId && !pending && (!saved || saved.version === latest?.version)) adoptVersion(all[0])
    } catch (e) { if (visit === epoch.current && request === listRequest.current) setMessage(failure(e)) }
  }
  async function save(value: ProposalDraft, origin: 'MANUAL' | 'PAGE_AI', parent = saved) {
    if (busy || fieldsChanged || !active || refreshRequired || historyBehind) return
    invalidate(); const visit = epoch.current; ++listRequest.current; setBusy(true)
    try {
      const v = await api.save(value,origin,parent)
      if (visit !== epoch.current) return
      setSelectedId(v.proposalId); adoptVersion(v)
      setVersions(old => [v,...old.filter(item => item.version !== v.version && item.proposalId === v.proposalId)])
      setRows(old => [{ proposalId:v.proposalId,title:v.draft.title,currentVersion:v.version,closed:false },...old.filter(row => row.proposalId !== v.proposalId)])
      const acknowledged = epoch.current
      setMessage('Saved proposal version ' + v.version)
      try {
        const [all,list,result] = await Promise.all([api.history(v.proposalId),api.list(),api.outcome(v.proposalId)])
        if (acknowledged !== epoch.current) return
        setVersions(all); setRows(list); setOutcome(result)
      } catch {
        if (acknowledged === epoch.current) { setRefreshRequired(true); setMessage('Saved proposal version ' + v.version + '. Refresh proposals to reload history.') }
      }
    } catch (e) {
      if (visit === epoch.current) {
        if ((e as { response?: { status?: number } }).response?.status === 409) setRefreshRequired(true)
        setMessage(failure(e))
      }
    } finally { setBusy(false) }
  }
  function plainDraft(): ProposalDraft | undefined {
    const clip = clips.find(c => c.clipId === target)
    const point = parseRational(time)
    if (!clip || !point || splitError) return
    return { title: draft?.title ?? 'Split ' + clip.clipId, refId:'main', baseRevisionId:draft?.baseRevisionId ?? head.revisionId,
      baseContentHash:draft?.baseContentHash ?? head.contentHash,split:{ placement:{ slot:'',clipId:clip.clipId,artifactId:clip.artifactId,
        contentDigest:clip.contentDigest,streamId:clip.mediaStreamId },timelineTime:formatRational(point) },adjustments:[] }
  }
  async function preview() {
    if (!saved || !canReview) return
    invalidate(); const visit = epoch.current
    try {
      const result = await api.preview(saved)
      if (result.version.contentDigest !== saved.contentDigest || result.version.proposalId !== saved.proposalId || result.version.version !== saved.version
          || result.preview.baseRevisionId !== head.revisionId || result.preview.baseContentHash !== head.contentHash
          || !await verifySavedSnapshotContent(result.baseTimelineJson,head.contentHash)
          || !await verifySavedSnapshotContent(result.preview.canonicalTimelineJson,result.preview.finalCandidateHash)) throw Error('Proposal preview pin mismatch')
      if (split) {
        const [op] = result.effective.operations
        if (result.effective.operations.length !== 1 || op.definitionId !== 'timeline.clip.split' || op.target?.clipId !== target
            || op.parameters.splitTimelineTime !== time) throw Error('Review differs from the selected split.')
      }
      if (visit === epoch.current) setReview(result)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  async function confirm(direction: 'adopt' | 'undo') {
    if (!saved || (direction === 'adopt' ? !review || !canReview : !undo) || !access.claim()) return
    setBusy(true)
    try {
      const plan = direction === 'adopt' ? review!.preview : undo!
      const result = direction === 'adopt' ? await api.confirm(saved,review!.reviewDigest) : await api.undo(saved.proposalId,plan.batchDigest)
      if (result.batchId !== plan.batchId || result.batchDigest !== plan.batchDigest || result.baseRevisionId !== plan.baseRevisionId
          || result.newContentHash !== plan.finalCandidateHash) throw Error('Receipt differs from the reviewed plan')
      if (direction === 'adopt' && result.newRevisionId && !result.replayed) accepted(plan.baseRevisionId,plan.baseContentHash,{ revisionId:result.newRevisionId,contentHash:result.newContentHash })
      invalidate(); setOutcome(await api.outcome(saved.proposalId)); setRows(await api.list()); setMessage('Recorded ' + result.status); await readback()
    } catch (e) {
      invalidate()
      const recorded = await api.outcome(saved.proposalId).catch(() => undefined)
      const plan = review?.preview
      const receipt = recorded?.receipt
      if (recorded) setOutcome(recorded)
      await readback().catch(() => undefined)
      if (direction === 'adopt' && plan && receipt && recorded?.acceptedVersion === saved.version
          && receipt.batchId === plan.batchId && receipt.batchDigest === plan.batchDigest
          && receipt.baseRevisionId === plan.baseRevisionId && receipt.newContentHash === plan.finalCandidateHash
          && receipt.newRevisionId) {
        setMessage('Confirmed proposal v' + saved.version + ' at ' + receipt.newRevisionId)
      } else {
        const status = (e as { response?: { status?: number } }).response?.status
        setMessage(status === 409 || status === 412 ? 'Proposal changed. Refresh proposals and review again.'
          : 'Outcome unknown. Check proposal history before confirming again. ' + failure(e))
      }
    } finally { setBusy(false); access.release() }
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
    if (pending || competing || refreshRequired) return
    setSuggestion(undefined); invalidate(); const visit = epoch.current
    try {
      const result = await api.ask(prompt,head.revisionId,target || null,saved)
      if (visit === epoch.current && result.expectedVersion === (saved?.version ?? 0) && (result.proposalId ?? null) === (saved?.proposalId ?? null)) setSuggestion(result)
    } catch (e) { if (visit === epoch.current) setMessage(failure(e)) }
  }
  const bound = draft?.recipe?.bindings.map(b => b.clipId)
  return <section className="ff-creative-proposals" aria-label="Shared creative proposals">
    <Button type="button" aria-expanded={open} disabled={busy} onClick={() => { invalidate(); setOpen(!open) }}>Shared proposals</Button>
    {open && <fieldset disabled={busy || disabled || !timeline || access.blocked}>
      <legend>Project proposals</legend>
      <label>Proposal <select aria-label="Project proposal" value={selectedId} onChange={e => void openId(e.target.value)}>
        <option value="">New proposal</option>{rows.map(p => <option key={p.proposalId} value={p.proposalId}>{p.title} · v{p.currentVersion}{p.acceptedVersion ? ' · adopted' : p.closed ? ' · closed' : ''}</option>)}
      </select></label>
      <Button type="button" onClick={() => void refresh()}>Refresh proposals</Button>
      {saved && <label>Version <select aria-label="Proposal version" value={saved.version} onChange={e => { if (canLeave()) adoptVersion(versions.find(v => v.version === Number(e.target.value))) }}>
        {versions.map(v => <option key={v.version} value={v.version}>v{v.version} · {v.origin} · {v.authorId}</option>)}</select></label>}
      {!timeline && <p role="status">Waiting for a verified timeline. Your proposal is still open.</p>}
      {outcome?.workflowPlanDigest && <p>Workflow proposal · {bound?.join(', ')} · {selectedId===link.get('proposal')&&run&&/^[a-zA-Z0-9_-]{1,128}$/.test(run)&&<a target="_blank" rel="noopener" href={location.pathname.replace(/\/edit$/,'/workflow')+'?run='+run}>Return to run {run}</a>} · plan <code>{outcome.workflowPlanDigest}</code>.
        Approval releases the workflow. Review and confirm separately to edit the timeline.</p>}
      {timeline && editable && stale && <p role="status">Timeline advanced to <code>{head.revisionId}</code>.
        {outcome?.workflowPlanDigest ? ' Your draft is preserved. Run the workflow on the new revision and review its new proposal.'
          : bindingsCurrent ? ' Rebind this draft, save a new version and review it, or choose another proposal.' : ' This draft cannot be rebound.'}</p>}
      {timeline && !bindingsCurrent && <p role="alert">The placement source changed. Choose new bindings before review.</p>}
      {draft?.recipe && <div aria-label="Bound recipe">
        {draft.recipe.template && <p>Template {draft.recipe.template.pin.assetId} · v{draft.recipe.template.pin.version}
          <br />Workflow {draft.recipe.template.workflowId} · v{draft.recipe.template.workflowVersion} · {draft.recipe.template.workflowDigest}
          <br />Manual draft · no workflow execution</p>}
        <p>Recipe {draft.recipe.recipeId} · v{draft.recipe.version} · <code>{draft.recipe.contentDigest}</code></p>
        {draft.recipe.bindings.map(pin => <p key={pin.slot}>{pin.slot} → {pin.clipId} · {pin.artifactId} · {pin.streamId} · {pin.contentDigest}</p>)}
      </div>}
      {saved && <p>Saved basis <code>{saved.draft.baseRevisionId}</code> · <code>{saved.contentDigest}</code></p>}
      {editable && <>
        {!draft?.storyboard && <label>Picture <select aria-label="Proposal picture" value={target} disabled={!!suggestion?.draft} onChange={e => {
          if (position !== '') { setMessage('Stage or restore the horizontal position before switching pictures.'); return }
          invalidate(); setTarget(e.target.value)
        }}>
          <option value="">Choose a placement</option>{clips.filter(c => !bound || bound.includes(c.clipId)).map(c => <option key={c.clipId} value={c.clipId}>{c.clipId}</option>)}
        </select></label>}
        {draft?.recipe ? <>
          {!localHint && <Button type="button" disabled={!!suggestion?.draft || !target || !!position} onClick={()=>{invalidate();hint(true);setPosition('500000')}}>Suggest centered framing</Button>}
          {localHint && <aside>Local composition rule · {target} · POSITION_X_MICROS → 500000. Edit before staging. Saved as manual.
            <Button type="button" onClick={()=>{invalidate();hint(false);setPosition('')}}>Reject framing suggestion</Button></aside>}
          <label>Horizontal position (composition micros) <Input disabled={!!suggestion?.draft} type="text" inputMode="numeric" value={position} onChange={e => { invalidate(); setPosition(e.target.value) }} /></label>
          <Button type="button" disabled={!!suggestion?.draft || !target || !/^[+-]?\d+$/.test(position) || Math.abs(Number(position)) > 16000000} onClick={() => {
            edit({ ...draft,adjustments:[...draft.adjustments.filter(a => a.clipId !== target || a.field !== 'POSITION_X_MICROS'),
              { clipId:target,field:'POSITION_X_MICROS',value:Number(position) }] }); hint(false); setPosition('')
          }}>Stage position</Button>
          {draft.adjustments.map((a,i) => <p key={a.clipId + a.field + a.keyTime}>{a.clipId} · {a.field} {a.keyTime} → {a.value}
            <Button type="button" disabled={!!suggestion?.draft || fieldsChanged} onClick={() => edit({ ...draft,adjustments:draft.adjustments.filter((_,n) => n !== i) })}>Remove adjustment</Button></p>)}
        </> : draft?.storyboard ? <ProposalSelection tenant={tenant} project={head.projectId} value={draft.storyboard} change={storyboard=>edit({...draft,storyboard})}/> : <>
          <label>Split at timeline seconds (ticks/scale) <Input disabled={!!suggestion?.draft} value={time} onChange={e => { invalidate(); setTime(e.target.value) }} /></label>
          <Button type="button" disabled={!!suggestion?.draft || !!splitError} onClick={() => { const next = plainDraft(); if (next?.split) { edit(next); setTime(next.split.timelineTime) } }}>Stage split</Button>
        </>}
        {fieldsChanged && <><p>{splitError || 'Stage these fields or restore the staged values before saving or reviewing.'}</p>
          <Button type="button" onClick={() => {
            invalidate(); setPosition(''); if (!draft?.recipe) { setTarget(split?.placement.clipId ?? ''); setTime(split?.timelineTime ?? '') }
          }}>Restore staged fields</Button></>}
        {draft && !competing && !suggestion?.draft && !fieldsChanged && stale && !outcome?.workflowPlanDigest && <Button type="button" disabled={!bindingsCurrent} onClick={() => edit({ ...draft,baseRevisionId:head.revisionId,baseContentHash:head.contentHash })}>Rebind draft to current timeline</Button>}
        <Button type="button" disabled={!draft || !!stale || !bindingsCurrent || !staged || fieldsChanged || !!suggestion?.draft || !!competing || refreshRequired || historyBehind} onClick={() => { if (draft) void save(draft,'MANUAL') }}>Save proposal version</Button>
        <label>Ask page AI <textarea aria-label="Proposal conversation" disabled={!!suggestion?.draft} value={prompt} onChange={e => { invalidate(); setPrompt(e.target.value) }} /></label>
        <Button type="button" disabled={!!draft?.storyboard || !prompt.trim() || pending || !!competing || refreshRequired || historyBehind} onClick={() => void ask()}>Suggest adjustment</Button>
        {suggestion && <div role="status">{suggestion.message}
          {suggestion.draft && <Button type="button" disabled={!!competing || fieldsChanged || refreshRequired || historyBehind} onClick={() => { if (suggestion.draft) void save(suggestion.draft,'PAGE_AI') }}>Save AI suggestion as version</Button>}
          <Button type="button" onClick={() => { invalidate(); setSuggestion(undefined); setChoices({}) }}>Decline suggestion</Button></div>}
        {saved && <Button type="button" disabled={!canReview} onClick={() => void preview()}>Review shared proposal</Button>}
      </>}
      {(refreshRequired || historyBehind) && <p>Refresh proposals to inspect the current saved version.</p>}
      {pending && <Button type="button" onClick={() => adoptVersion(latest)}>Discard pending changes</Button>}
      {reconciliation && latest && local && saved && <section aria-label="Competing proposal drafts">
        <p>Latest saved version {latest.version}</p>
        <details open><summary>Your pending {suggestion?.draft ? 'page-AI' : 'manual'} edit from v{saved.version}</summary><pre>{JSON.stringify(local,null,2)}</pre></details>
        <details open><summary>Saved v{latest.version} by {latest.authorId}</summary><pre>{JSON.stringify(latest.draft,null,2)}</pre></details>
        {reconciliation.reason && <p role="status">{reconciliation.reason}</p>}
        {reconciliation.conflicts.map(c => <fieldset key={c.key}><legend>{c.label}</legend>
          <p>Local {c.local} · Latest {c.latest}</p>
          <Button type="button" aria-pressed={choices[c.key] === 'local'} onClick={() => setChoices({...choices,[c.key]:'local'})}>Use local value</Button>
          <Button type="button" aria-pressed={choices[c.key] === 'latest'} onClick={() => setChoices({...choices,[c.key]:'latest'})}>Use latest value</Button>
        </fieldset>)}
        <Button type="button" disabled={!active || !reconciliation.draft || fieldsChanged || refreshRequired}
          onClick={() => { if (reconciliation.draft) void save(reconciliation.draft,suggestion?.draft ? 'PAGE_AI' : 'MANUAL',latest) }}>Save reconciled version</Button>
      </section>}
      {saved && <details><summary>Version changes and source pins</summary><pre>{JSON.stringify({ previous: versions.find(v => v.version === saved.predecessor)?.draft, current: draft },null,2)}</pre></details>}
      {review && canReview && <>
        <Button type="button" aria-pressed={before} onClick={()=>compare(!before)}>{before?'Show after':'Show before'}</Button>
        <p>{before?'Current timeline':'Proposed edit'} · {bound?.join(', ')} · v{saved?.version}</p>{split && <p>Reviewed split · {split.placement.clipId} at {split.timelineTime} s</p>}<ol aria-label="Reviewed proposal operations">{review.effective.operations.map((op,i) => <li key={i}>{op.target?.clipId} · {op.definitionId}
        <details><summary>Saved placement, recipe defaults and proposed values</summary><pre>{JSON.stringify({ saved:JSON.parse(review.baseTimelineJson).tracks.flatMap((t: { clips: { clipId: string }[] }) => t.clips).find((c: { clipId: string }) => c.clipId === op.target?.clipId),
          from:review.defaults[i].parameters,to:op.parameters },null,2)}</pre></details></li>)}</ol>
        <p>{review.approvingActor} · <code>{review.preview.finalCandidateHash}</code></p>
        <Button type="button" onClick={invalidate}>Cancel proposal review</Button>
        <Button type="button" disabled={before} onClick={() => void confirm('adopt')}>Confirm shared proposal</Button></>}
      {outcome?.receipt && <><p>Adopted v{outcome.acceptedVersion} by {outcome.acceptedBy} · {outcome.receipt.status} · <code>{outcome.receipt.newRevisionId}</code></p>
        {outcome.receipt.newRevisionId === head.revisionId && <Button type="button" onClick={() => void prepareUndo()}>Review proposal Undo</Button>}</>}
      {undo && <Button type="button" onClick={() => void confirm('undo')}>Confirm proposal Undo</Button>}
      {saved && !current?.closed && <Button type="button" disabled={pending || !!competing || historyBehind || refreshRequired} onClick={() => { invalidate(); const visit = epoch.current; setBusy(true); void api.close(saved).then(async result => {
        if (visit !== epoch.current) return
        setOutcome(result); const list = await api.list(); if (visit === epoch.current) setRows(list)
      }).catch(e => { if (visit === epoch.current) setMessage(failure(e)) }).finally(() => setBusy(false)) }}>Close proposal</Button>}
      {message && <p role="status">{message}</p>}
    </fieldset>}
  </section>
}
