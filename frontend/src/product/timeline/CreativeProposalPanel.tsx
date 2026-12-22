import { useTranslation } from '../../localization'
import { properties, type PictureChannels, type Property } from './picture-channels'
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useRouter } from '@tanstack/react-router'
import { ProposalSelection } from '../storyboard/ProposalSelection'
import { Button, Input } from '../../components/design-system'
import { draftFingerprint, proposalLibrary, type ProposalDraft, type ProposalReview, type ProposalOutcome, type ProposalVersion, type ProposalSummary } from '../../api/creative-proposals'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { matchesSource, reconcileProposal, splitTimeError, type ConflictChoices } from './proposal-reconciliation'
import { formatRational, parseRational } from './trim'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { firstSave, retryable, matchesCreation, confirmation, matchesConfirmation, matchesPlan, proposalActions } from './proposal-actions'


const names: Record<Property, [string, string]> = {
  POSITION_X: ['水平位置', 'horizontal position'], POSITION_Y: ['垂直位置', 'vertical position'],
  ZOOM: ['缩放', 'zoom'], SCALE_X: ['水平缩放', 'horizontal scale'], SCALE_Y: ['垂直缩放', 'vertical scale'],
  ROTATION: ['旋转', 'rotation'], OPACITY: ['不透明度', 'opacity'],
  MASK_CENTER_X: ['蒙版水平位置', 'mask horizontal position'], MASK_CENTER_Y: ['蒙版垂直位置', 'mask vertical position'],
  MASK_WIDTH: ['蒙版宽度', 'mask width'], MASK_HEIGHT: ['蒙版高度', 'mask height'],
  MASK_ANGLE: ['蒙版角度', 'mask angle'], MASK_FEATHER: ['蒙版羽化', 'mask feather'],
}

function keyframeHint(clip: string, channels: PictureChannels | undefined, zh: boolean) {
  const keys = properties.filter(key => channels?.[key]?.length)
  if (!keys.length) return
  const labels = keys.map(key => names[key][zh ? 0 : 1]).join(zh ? '、' : ', ')
  return zh ? `片段「${clip}」有${labels}关键帧。切分可能影响这些关键帧，请先检查关键帧或选择其他片段。`
    : `Clip “${clip}” has ${labels} keyframes. Splitting may affect them. Review the keyframes or select another clip.`
}

// The server identifies the failed operation, not the cause. Never parse its detail as a reason.
function splitRefusal(error: unknown, target: string, zh: boolean, retry: boolean) {
  const body = (error as { response?: { data?: {
    errorCode?: string; stepIndex?: number; operation?: { definitionId?: string; target?: string; version?: string }
  } } })?.response?.data
  if (retry) return zh ? '重试被拒绝。上次保存结果仍待核对，请刷新提案历史。'
    : 'Retry declined. The original save is still unresolved. Refresh proposal history.'
  const op = body?.operation
  if (body?.errorCode === 'STEP_PLAN_FAILED' && body.stepIndex === 0 &&
      op?.definitionId === 'timeline.clip.split' && op.version === '1.0' && op.target === target) {
    return zh ? `无法切分片段「${target}」。草稿已保留，请调整切分时间或选择其他片段后重新检查。`
      : `Cannot split clip “${target}”. Draft retained. Adjust the cut time or select another clip and review again.`
  }
  return zh ? '提案未通过检查。请核对片段和参数后重试。' : 'Proposal declined. Check the clip and settings before trying again.'
}

type Journal = ReturnType<typeof proposalActions>
function statusOf(error: unknown) { return (error as { response?: { status?: number } })?.response?.status }
function refused(error: unknown) {
  return [400,401,403,409,412,422].includes(statusOf(error) ?? 0)
}
interface Props {
  head: CanonicalHeadReference; tenant: string; timeline: TimelineProjection | null; disabled: boolean; access: EditorCommandAccess
  drawCandidate: (v: { revisionId: string; canonicalTimelineJson: string; kind: 'recipe' } | null) => void
  accepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }) => void
  readback: () => Promise<unknown>
}
function failure(err: unknown) {
  const e = err as { response?: { data?: { detail?: string } }; message?: string }
  if (e.response && statusOf(err) === 422) return 'Proposal declined. Check the clip and settings.'
  return e.message || 'Proposal request failed'
}
export function CreativeProposalPanel(props: Props) {
  return <ProposalEditor key={JSON.stringify([props.tenant,props.head.projectId])} {...props} />
}
function ProposalEditor({ head,tenant,timeline,disabled,access,drawCandidate,accepted,readback }: Props) {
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
  // The editor permits re-entry by the command owner. Reserve before React renders disabled buttons.
  const writing = useRef(false)
  const inFlight = useRef(false)
  const [asking,setAsking] = useState(false)
  const [denied,setDenied] = useState(false)
  const [journal,setJournal] = useState<Journal>()
  const [actions,setActions] = useState<ReturnType<Journal['read']>>([])
  const mounted = useRef(false)
  useLayoutEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  },[])
  function bind(actor: string) {
    if (journal && journal.actor !== actor) {
      setDenied(true)
      throw Error('Session changed. Reopen the editor.')
    }
    const scope = journal ?? proposalActions(tenant,head.projectId,actor)
    setActions(scope.read())
    setJournal(scope)
    return scope
  }
  const [target,setTarget] = useState('')
  const [time,setTime] = useState('')
  const [localHint,hint]=useState(false)
  const [position,setPosition] = useState('')
  const [prompt,setPrompt] = useState('')
  const [message,setMessage] = useState('')
  const zh = useTranslation().locale.startsWith('zh') || navigator.language.startsWith('zh')
  const [refusal,setRefusal] = useState('')
  const feedback = useRef<HTMLParagraphElement>(null)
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
  const uncertain = actions.find(a => a.kind === 'confirm' && a.proposalId === selectedId)
  const creation = actions.find(a => a.kind === 'create')
  const creating = !selectedId && !!creation
  const active = !!journal && !uncertain && !current?.closed && !current?.acceptedVersion && !outcome?.closed && !outcome?.acceptedVersion
  const editable = active && (!selectedId || !!saved) && (!competing || pending)
  const splitError = draft?.recipe || draft?.storyboard ? '' : splitTimeError(selectedClip,time)
  const splitMatches = !split || (!splitError && split.placement.clipId === target && split.timelineTime === time)
  // A completed cut leaves the original time on the boundary of the left clip.
  // Test the saved binding independently of the form and legal cut interval.
  const pins = draft?.recipe?.bindings ?? (split ? [split.placement] : [])
  const bindingsCurrent = !!timeline && pins.every(pin => matchesSource(pin,clips.find(c => c.clipId === pin.clipId)))
  const recovery = creation?.recovery
  const originalClip = clips.find(c => c.clipId === recovery?.clipId)
  const stale = draft && (draft.baseRevisionId !== head.revisionId || draft.baseContentHash !== head.contentHash)
  const canReview = bindingsCurrent && !!saved && editable && !pending && !refreshRequired && !historyBehind && !competing && splitMatches
    && saved.draft.baseRevisionId === head.revisionId && saved.draft.baseContentHash === head.contentHash
  const local = suggestion?.draft ?? draft
  const reconciliation = competing && local && pending ? reconcileProposal(saved.draft,local,latest.draft,head,clips,choices) : undefined
  useLayoutEffect(() => {
    if (refusal && !busy) feedback.current?.focus()
  }, [refusal,busy])
  function invalidate() { setRefusal(''); compare(false); epoch.current++; setReview(undefined); setUndo(undefined); setMessage('') }
  useLayoutEffect(() => { invalidate(); return () => { epoch.current++; listRequest.current++ } },[tenant,head.projectId,head.revisionId,head.contentHash,disabled,access.blocked])
  function report(error: unknown) {
    const status = (error as {response?:{status?:number}}).response?.status
    if (status === 401 || status === 403) {
      invalidate(); listRequest.current++; setDenied(true)
    } else setMessage(failure(error))
  }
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
    void Promise.all([api.actor(),api.list()]).then(([actor,values]) => {
      if (request !== listRequest.current) return
      const scope = bind(actor); setRows(values)
      if (!selectedId && !link.has('proposal')) return recoverCreation(scope,request)
    })
      .catch(e => { if (request === listRequest.current) report(e) })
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
  function inspect(scope: Journal, id: string, all: ProposalVersion[], result: ProposalOutcome) {
    if (result.proposalId !== id || all.some(v => v.proposalId !== id)) throw Error('Wrong proposal returned.')
    const pin = scope.read().find(a => a.kind === 'confirm' && a.proposalId === id)
    if (pin?.kind === 'confirm' && matchesConfirmation(pin,scope.actor,all,result)) {
      scope.finish(pin)
      setActions(scope.read())
      void Promise.resolve(readback()).catch(() => undefined)
    }
    setVersions(all); setOutcome(result)
  }
  async function openId(id: string,pin?:number) {
    if (!journal || !canLeave() || writing.current) return
    listRequest.current++; adoptVersion(); setSelectedId(id); setVersions([]); setOutcome(undefined)
    if (!id) return
    const visit = epoch.current
    try {
      const [all,result] = await Promise.all([api.history(id),api.outcome(id)])
      if (visit !== epoch.current) return
      inspect(journal,id,all,result)
      const choice=pin===undefined?all[0]:all.find(v=>v.version===pin)
      adoptVersion(choice)
      if(!choice)setMessage('Requested version unavailable. Check proposal history.')
      if(pin)document.querySelector('.ff-creative-proposals')?.scrollIntoView?.({block:'nearest'})
    } catch (e) { if (visit === epoch.current) report(e) }
  }
  useEffect(() => {
    const id = new URLSearchParams(window.location.hash.slice(1)).get('proposal')
    if (id && /^[a-f0-9-]{36}$/.test(id)) { setOpen(true); if (journal) void openId(id,link.has('version')?Number(link.get('version')):undefined) }
  },[api,journal])
  async function recoverCreation(scope: Journal, request: number, retry = false) {
    const pin = scope.read().find(item => item.kind === 'create')
    // F1 used a browser-only marker which has no corresponding server key.
    if (!pin?.fingerprint || (writing.current && !retry)) return
    const visit = epoch.current
    const all = await api.history(pin.intent)
    const original = all.find(v => v.version === 1)
    if (!original || all.some(v => v.proposalId !== pin.intent) ||
        !await matchesCreation(pin,scope.actor,original)) return
    const keepEdits = fieldsChanged || (pending && (!local || await draftFingerprint(local) !== pin.fingerprint))
    if (request !== listRequest.current || visit !== epoch.current || !scope.finish(pin)) return
    setActions(scope.read())
    if (keepEdits) {
      setMessage('Verified the first save. Your newer draft is still open.')
      return
    }
    setDenied(false); setSelectedId(pin.intent); setVersions(all); adoptVersion(original)
    const latest = all[0]
    setRows(rows => rows.some(r => r.proposalId === pin.intent) ? rows :
      [{proposalId:pin.intent,currentVersion:latest.version,title:latest.draft.title,closed:false},...rows])
    setMessage('Verified original version 1. Latest saved version ' + latest.version)
  }
  async function refresh() {
    invalidate(); const visit = epoch.current; const request = ++listRequest.current
    try {
      const [actor,list,all,result] = await Promise.all([api.actor(),api.list(),selectedId ? api.history(selectedId) : [],
        selectedId ? api.outcome(selectedId) : undefined])
      if (visit !== epoch.current || request !== listRequest.current) return
      const scope = bind(actor)
      if (result) inspect(scope,selectedId,all,result)
      else await recoverCreation(scope,request)
      if (visit !== epoch.current || request !== listRequest.current) return
      setRows(list); setRefreshRequired(false); setDenied(false)
      if (latest?.version !== all[0]?.version) setChoices({})
      if (selectedId && !pending && (!saved || saved.version === latest?.version)) adoptVersion(all[0])
    } catch (e) { if (visit === epoch.current && request === listRequest.current) report(e) }
  }
  async function retryCreation() {
    if (!journal || !creation || !recovery || !originalClip || !creating || !active || busy || writing.current
      || !retryable(creation,tenant,head.projectId,journal.actor)) return
    const clip = originalClip
    const draft: ProposalDraft = {
      title:'Split '+clip.clipId, refId:'main', baseRevisionId:head.revisionId, baseContentHash:head.contentHash,
      split:{ placement:{slot:'',clipId:clip.clipId,artifactId:clip.artifactId,
        contentDigest:clip.contentDigest,streamId:clip.mediaStreamId}, timelineTime:recovery.time,suggestion:recovery.suggestion },
      adjustments:[],
    }
    writing.current = true
    invalidate()
    const visit = epoch.current
    const request = ++listRequest.current
    setBusy(true)
    try {
      const actor = await api.actor()
      if (visit !== epoch.current) return
      bind(actor)
      try {
        await recoverCreation(journal,request,true)
        if (visit === epoch.current) setMessage('History did not verify this request. Inspect the original version before retrying.')
        return
      } catch (err) {
        if (statusOf(err) !== 404) throw err
      }
      // A missing version is inconclusive. Only an explicit same-key retry is safe.
      const list = await api.list()
      if (visit !== epoch.current || list.some(v => v.proposalId === creation.intent)) {
        if (visit === epoch.current) setMessage('Proposal listed. Refresh to verify version 1.')
        return
      }
      if (splitTimeError(clip,recovery.time) || await draftFingerprint(draft) !== creation.fingerprint ||
          (pending && (fieldsChanged || !local || await draftFingerprint(local) !== creation.fingerprint))) {
        if (visit === epoch.current) setMessage('The pending save differs from this draft or timeline. Keep your edits and inspect history.')
        return
      }
      if (visit !== epoch.current || request !== listRequest.current ||
          !journal.read().some(action => JSON.stringify(action) === JSON.stringify(creation))) return
      await persist(draft,creation.origin,undefined,creation)
    } catch (e) {
      if (visit === epoch.current) report(e)
    } finally { writing.current = false; setBusy(false) }
  }
  async function save(value: ProposalDraft, origin: 'MANUAL' | 'PAGE_AI', parent = saved) {
    if (!journal || creating || (!parent && !!selectedId) || writing.current || busy || fieldsChanged || !active || refreshRequired || historyBehind) return
    await persist(value,origin,parent)
  }
  async function persist(value:ProposalDraft, origin:'MANUAL'|'PAGE_AI', parent?:ProposalVersion, retry?:typeof creation) {
    if (!journal) return
    writing.current = true
    invalidate(); const visit = epoch.current; ++listRequest.current; setBusy(true)
    try {
      const claim = parent || retry ? undefined : await firstSave(tenant,head.projectId,journal.actor,origin,value)
      if (visit !== epoch.current) return
      const intent = retry ?? (claim && journal.reserve(claim))
      let v: ProposalVersion
      try {
        v = await api.save(value,origin,parent,intent?.intent,retry ? journal.actor : undefined)
        if (intent?.kind === 'create' && !await matchesCreation(intent,journal.actor,v))
          throw Error('Creation response did not match this request.')
      } catch (error) {
        if (!retry && intent && refused(error)) journal.finish(intent)
        throw error
      }
      if (intent && !journal.finish(intent)) return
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
      } catch (error) {
        if (acknowledged === epoch.current) report(error)
        if (acknowledged === epoch.current) { setRefreshRequired(true); setMessage('Saved proposal version ' + v.version + '. Refresh proposals to reload history.') }
      }
    } catch (e) {
      if (visit === epoch.current) {
        if (statusOf(e) === 422 && value.split) {
          setRefusal(splitRefusal(e,value.split.placement.clipId,zh,!!retry))
        } else if (refused(e)) await rejected(e)
        else report(e)
      }
    } finally { writing.current = false; setBusy(false); setActions(journal.read()) }
  }
  async function rejected(error: unknown) {
    invalidate()
    setRefreshRequired(true)
    if (statusOf(error) === 401 || statusOf(error) === 403) {
      setDenied(true)
      await refresh()
      setMessage('Write refused. Check permissions, then review again.')
    } else setMessage(failure(error))
  }
  function plainDraft(): ProposalDraft | undefined {
    const clip = clips.find(c => c.clipId === target)
    const point = parseRational(time)
    if (!clip || !point || splitError) return
    return { title: draft?.title ?? 'Split ' + clip.clipId, refId:'main', baseRevisionId:draft?.baseRevisionId ?? head.revisionId,
      baseContentHash:draft?.baseContentHash ?? head.contentHash,split:{ placement:{ slot:'',clipId:clip.clipId,artifactId:clip.artifactId,
        contentDigest:clip.contentDigest,streamId:clip.mediaStreamId },
        suggestion:split?.placement.clipId === clip.clipId && !stale ? split.suggestion : undefined,timelineTime:formatRational(point) },adjustments:[] }
  }
  async function preview() {
    if (!saved || !canReview) return
    invalidate(); const visit = epoch.current
    try {
      const result = await api.preview(saved)
      if (result.approvingActor !== journal?.actor || result.version.contentDigest !== saved.contentDigest || result.version.proposalId !== saved.proposalId || result.version.version !== saved.version
          || result.preview.baseRevisionId !== head.revisionId || result.preview.baseContentHash !== head.contentHash
          || !await verifySavedSnapshotContent(result.baseTimelineJson,head.contentHash)
          || !await verifySavedSnapshotContent(result.preview.canonicalTimelineJson,result.preview.finalCandidateHash)) throw Error('Proposal preview pin mismatch')
      if (split) {
        const [op] = result.effective.operations
        if (result.effective.operations.length !== 1 || op.definitionId !== 'timeline.clip.split' || op.target?.clipId !== target
            || op.parameters.splitTimelineTime !== time) throw Error('Review differs from the selected split.')
      }
      if (visit === epoch.current) setReview(result)
    } catch (e) {
      if (visit !== epoch.current) return
      if (statusOf(e) === 422 && split) setRefusal(splitRefusal(e,split.placement.clipId,zh,false))
      else report(e)
    }
  }
  async function confirm(direction: 'adopt' | 'undo') {
    const adopt = direction === 'adopt'
    if (writing.current || !saved || !journal || uncertain || denied || busy || before
        || (adopt ? !review || !canReview : !undo) || !access.claim()) return
    writing.current = true
    setBusy(true)
    const plan = adopt ? review!.preview : undo!
    try {
      if (journal.read().some(a => a.kind === 'confirm' && a.proposalId === saved.proposalId)) return
      const pin = adopt ? journal.reserve(confirmation(review!)) : undefined
      invalidate()
      try {
        const result = adopt ? await api.confirm(saved,review!.reviewDigest) : await api.undo(saved.proposalId,plan.batchDigest)
        if (!matchesPlan(plan,result)) throw Error('Receipt differs from the reviewed plan')
        if (pin && result.newRevisionId && !journal.bindRevision(pin,result.newRevisionId)) return
        if (mounted.current && adopt && result.newRevisionId && !result.replayed)
          accepted(plan.baseRevisionId,plan.baseContentHash,{revisionId:result.newRevisionId,contentHash:result.newContentHash})
      } catch (error) {
        if (refused(error)) {
          if (pin) journal.finish(pin)
          if (mounted.current) await rejected(error)
          return
        }
        if (!adopt && mounted.current) setMessage('Check timeline history before retrying Undo.')
      }
      if (!mounted.current) return
      if (adopt) await refresh()
      else await readback()
    } catch (error) { if (mounted.current) report(error) }
    finally {
      writing.current = false; access.release(); setBusy(false)
      setActions(journal.read())
    }
  }
  async function closeProposal() {
    if (!saved || !journal || writing.current || uncertain || pending || competing || historyBehind || refreshRequired) return
    if (journal.read().some(a => a.kind === 'confirm' && a.proposalId === saved.proposalId)) return
    writing.current = true
    invalidate(); const visit = epoch.current; setBusy(true)
    try {
      const result = await api.close(saved)
      if (visit !== epoch.current) return
      setOutcome(result)
      const list = await api.list()
      if (visit === epoch.current) setRows(list)
    } catch (e) { if (visit === epoch.current) report(e) }
    finally { writing.current = false; setBusy(false) }
  }
  async function prepareUndo() {
    if (writing.current || uncertain || !saved) return
    invalidate(); const visit = epoch.current
    try {
      const plan = await api.undoReview(saved.proposalId)
      if (plan.baseRevisionId !== head.revisionId || plan.baseContentHash !== head.contentHash
          || !await verifySavedSnapshotContent(plan.canonicalTimelineJson,plan.finalCandidateHash)) throw Error('Timeline advanced; inspect revision history')
      if (visit === epoch.current) setUndo(plan)
    } catch (e) { if (visit === epoch.current) report(e) }
  }
  async function ask() {
    if (!active || creating || writing.current || inFlight.current || !selectedClip || stale || pending || competing || refreshRequired || historyBehind) return
    inFlight.current = true
    setAsking(true)
    setSuggestion(undefined); invalidate(); const visit = epoch.current
    try {
      const result = await api.ask(prompt,head.revisionId,target || null,saved)
      if (visit !== epoch.current) return
      const next = result.draft
      const pin = next?.split?.placement
      if (result.expectedVersion !== (saved?.version ?? 0) || (result.proposalId ?? null) !== (saved?.proposalId ?? null)
          || next && (next.baseRevisionId !== head.revisionId || next.baseContentHash !== head.contentHash)
          || pin && (pin.clipId !== target || pin.streamId !== selectedClip.mediaStreamId
            || pin.artifactId !== selectedClip.artifactId || pin.contentDigest !== selectedClip.contentDigest
            || next?.split?.suggestion?.fromVersion !== result.expectedVersion)) {
        setMessage('The suggestion does not match the selected version and picture.')
        return
      }
      setSuggestion(result)
    } catch (e) { if (visit === epoch.current) report(e) }
    finally { inFlight.current = false; setAsking(false) }
  }
  const usage = suggestion?.inference
  const proposed = suggestion?.draft?.split
  const source = (proposed ?? split)?.suggestion
  if (denied) return <section className="ff-creative-proposals">
    <p role="alert">Proposal access lost. Refresh after access is restored.</p>
    <Button type="button" onClick={() => void refresh()}>Refresh proposals</Button>
  </section>
  const warning = !stale && bindingsCurrent && selectedClip &&
    keyframeHint(selectedClip.clipId, selectedClip.pictureChannels, zh)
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
      {timeline && editable && split && !fieldsChanged && bindingsCurrent && splitError && <p role="alert">{splitError}</p>}
      {timeline && !bindingsCurrent && <p role="alert">The placement source changed. Choose new bindings before review.</p>}
      {draft?.recipe && <div aria-label="Bound recipe">
        {draft.recipe.template && <p>Template {draft.recipe.template.pin.assetId} · v{draft.recipe.template.pin.version}
          <br />Workflow {draft.recipe.template.workflowId} · v{draft.recipe.template.workflowVersion} · {draft.recipe.template.workflowDigest}
          <br />Manual draft · no workflow execution</p>}
        <p>Recipe {draft.recipe.recipeId} · v{draft.recipe.version} · <code>{draft.recipe.contentDigest}</code></p>
        {draft.recipe.bindings.map(pin => <p key={pin.slot}>{pin.slot} → {pin.clipId} · {pin.artifactId} · {pin.streamId} · {pin.contentDigest}</p>)}
      </div>}
      {saved && <p>Saved basis <code>{saved.draft.baseRevisionId}</code> · <code>{saved.contentDigest}</code></p>}
      {creating && <p role="alert">First save unresolved. {creation?.fingerprint
        ? 'Refresh proposals to verify the original version. No automatic retry.'
        : 'This older attempt has no server key. Inspect project history manually before creating another proposal.'}</p>}
      {creating && creation && journal && (recovery && retryable(creation,tenant,head.projectId,journal.actor)
        ? <section aria-label="Pending first save">
          <p>{creation.origin} · {recovery.clipId} · {recovery.time} s · <code>{creation.intent}</code></p>
          <p>Check history first. Retry sends only the original cut under the same key. Discarding edits keeps this request pending.</p>
          {!originalClip && <p>Original placement unavailable. Inspect project history and restore the original timeline before retrying.</p>}
          <Button type="button" disabled={!originalClip || !active || fieldsChanged} onClick={() => void retryCreation()}>Retry original first save</Button>
        </section>
        : <p>Inspect project history and compare the original version with the project owner. Keep the pending record until verified.</p>)}
      {uncertain && <p role="alert">Confirmation unresolved. Refresh proposals to check the original receipt.</p>}
      {source && local?.split && <aside aria-label="Split source" style={{overflowWrap:'anywhere'}}>
        <p>{local.split.placement.clipId} · {local.split.placement.artifactId} · {local.split.placement.streamId} · {local.split.placement.contentDigest}</p>
        <p>Base {local.baseRevisionId} · {local.baseContentHash} · v{source.fromVersion}</p>
        <p>Split time · {versions.find(v=>v.version===source.fromVersion)?.draft.split?.timelineTime ?? 'uncut'} → proposed {source.proposedTime} s</p>
        {!proposed && <p>{staged ? 'Draft' : saved?.origin === 'MANUAL' ? 'Human edit' : 'Saved'} · {local.split.timelineTime} s</p>}
        <details><summary>Prompt version and settings</summary>{source.promptDigest} · temperature {source.temperature} · limit {source.tokenLimit} tokens</details>
      </aside>}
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
          {warning && <p role="status" style={{overflowWrap:'anywhere'}}>{warning}</p>}
          <label>Split at timeline seconds (ticks/scale) <Input disabled={!!suggestion?.draft} value={time} onChange={e => { invalidate(); setTime(e.target.value) }} /></label>
          <Button type="button" disabled={!!suggestion?.draft || !!splitError} onClick={() => { const next = plainDraft(); if (next?.split) { edit(next); setTime(next.split.timelineTime) } }}>Stage split</Button>
        </>}
        {fieldsChanged && <><p>{splitError || 'Stage these fields or restore the staged values before saving or reviewing.'}</p>
          <Button type="button" onClick={() => {
            invalidate(); setPosition(''); if (!draft?.recipe) { setTarget(split?.placement.clipId ?? ''); setTime(split?.timelineTime ?? '') }
          }}>Restore staged fields</Button></>}
        {draft && !competing && !suggestion?.draft && !fieldsChanged && stale && !outcome?.workflowPlanDigest && <Button type="button" disabled={!bindingsCurrent || !splitMatches} onClick={() => edit({ ...draft,split:split ? {...split,suggestion:undefined} : draft.split,baseRevisionId:head.revisionId,baseContentHash:head.contentHash })}>Rebind draft to current timeline</Button>}
        {refusal && <p role="alert" tabIndex={-1} ref={feedback} style={{overflowWrap:'anywhere'}}>{refusal}</p>}
        <Button type="button" disabled={creating || !draft || !!stale || !bindingsCurrent || !splitMatches || !staged || fieldsChanged || !!suggestion?.draft || !!competing || refreshRequired || historyBehind} onClick={() => { if (draft) void save(draft,'MANUAL') }}>Save proposal version</Button>
        <label>Ask page AI <textarea aria-label="Proposal conversation" disabled={!!suggestion?.draft} value={prompt} onChange={e => { invalidate(); setPrompt(e.target.value) }} /></label>
        <Button type="button" disabled={creating || asking || !target || !!stale || !!draft?.storyboard || !prompt.trim() || pending || !!competing || refreshRequired || historyBehind} onClick={() => void ask()}>Suggest adjustment</Button>
        {asking && <p role="status">Waiting for suggestion…</p>}
        {suggestion && <div role="status">{suggestion.message}
          {usage && <p>{usage.elapsedMillis} ms{usage.inputTokens != null && ' · input '+usage.inputTokens+' tokens'}
            {usage.outputTokens != null && ' · output '+usage.outputTokens+' tokens'} · cost unavailable</p>}
          {proposed && !competing && <Button type="button" onClick={()=>{
            if (!suggestion.draft) return
            edit(suggestion.draft); setTime(proposed.timelineTime); setSuggestion(undefined)
          }}>Edit suggested split</Button>}
          {suggestion.draft && <Button type="button" disabled={creating || !!competing || fieldsChanged || refreshRequired || historyBehind || suggestion.draft.baseRevisionId !== head.revisionId || suggestion.draft.baseContentHash !== head.contentHash} onClick={() => { if (suggestion.draft) void save(suggestion.draft,'PAGE_AI') }}>Save AI suggestion as version</Button>}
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
      {uncertain && outcome?.receipt && <p>Recorded result by {outcome.acceptedBy} for v{outcome.acceptedVersion} does not match this confirmation.</p>}
      {!uncertain && outcome?.receipt && <><p>Adopted v{outcome.acceptedVersion} by {outcome.acceptedBy} · {outcome.receipt.status} · <code>{outcome.receipt.newRevisionId}</code></p>
        {outcome.receipt.newRevisionId === head.revisionId && <Button type="button" onClick={() => void prepareUndo()}>Review proposal Undo</Button>}</>}
      {!uncertain && undo && <Button type="button" onClick={() => void confirm('undo')}>Confirm proposal Undo</Button>}
      {saved && !current?.closed && <Button type="button" disabled={!!uncertain || pending || !!competing || historyBehind || refreshRequired} onClick={() => void closeProposal()}>Close proposal</Button>}
      {message && <p role="status">{message}</p>}
    </fieldset>}
  </section>
}
