import './timeline-navigation.css'
import { getOidcSessionKey } from '../../auth/oidcClient'
import { isOidcEnabled } from '../../auth/oidcConfig'
import type { PreviewTransport } from './TimelineMediaPreview'
import { useTranslation, type TranslationAPI } from '../../localization'
import { properties, type PictureChannels } from './picture-channels'
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { useRouter } from '@tanstack/react-router'
import { ProposalSelection } from '../storyboard/ProposalSelection'
import { Button, Input } from '../../components/design-system'
import { draftFingerprint, proposalLibrary, type ProposalDraft, type ProposalReview, type ProposalOutcome, type ProposalVersion, type ProposalSummary } from '../../api/creative-proposals'
import type { CanonicalHeadReference, EditorCommandAccess } from './gateways'
import type { TimelineProjection } from './timeline-projection'
import { sameDraft, sameCutTime, cutSeconds, cutText, simplePicture, matchesSource, reconcileProposal, splitTimeError, type ConflictChoices } from './proposal-reconciliation'
import { compare as compareTimes, formatRational, parseRational } from './trim'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { firstSave, retryable, matchesCreation, confirmation, matchesConfirmation, matchesPlan, proposalActions } from './proposal-actions'


function keyframeHint(clip: string, channels: PictureChannels | undefined, t: TranslationAPI['t']) {
  const keys = properties.filter(key => channels?.[key]?.length)
  if (!keys.length) return
  const labels = keys.map(key => t('timeline.split.channel.' + key)).join(t('timeline.split.separator'))
  return t('timeline.split.warning', { clip, channels: labels })
}

type Refusal = { kind: 'target'; clip: string } | { kind: 'retry' | 'generic' }

// The server identifies the failed operation, not the cause. Never parse its detail as a reason.
function splitRefusal(error: unknown, target: string, retry: boolean): Refusal {
  const body = (error as { response?: { data?: {
    errorCode?: string; stepIndex?: number; operation?: { definitionId?: string; target?: string; version?: string }
  } } })?.response?.data
  if (retry) return { kind: 'retry' }
  const op = body?.operation
  if (body?.errorCode === 'STEP_PLAN_FAILED' && body.stepIndex === 0 &&
      op?.definitionId === 'timeline.clip.split' && op.version === '1.0' && op.target === target) {
    return { kind: 'target', clip: target }
  }
  return { kind: 'generic' }
}

type Journal = ReturnType<typeof proposalActions>
function statusOf(error: unknown) { return (error as { response?: { status?: number } })?.response?.status }
function refused(error: unknown) {
  return [400,401,403,409,412,422].includes(statusOf(error) ?? 0)
}
const sessionKey = () => isOidcEnabled() ? getOidcSessionKey() : Promise.resolve('local')

export type ProposalExit = { mode: 'dirty' | 'locked' }
interface Props {
  onReadAccess?: (allowed: boolean) => void
  exit?: { current: ProposalExit | null }
  transport?: { readonly current: PreviewTransport | null }
  head: CanonicalHeadReference; tenant: string; timeline: TimelineProjection | null; disabled: boolean; access: EditorCommandAccess
  drawCandidate: (v: { revisionId: string; canonicalTimelineJson: string; kind: 'proposal' } | null) => void
  accepted: (base: string, hash: string, receipt: { revisionId: string; contentHash: string }) => void
  readback: () => Promise<unknown>
}
type Notice = { key: string; version?: number; diagnostic?: string }
function failure(err: unknown): Notice {
  if (statusOf(err) === 422) return { key: 'check' }
  if (statusOf(err) === 409) return { key: 'superseded' }
  if (err instanceof Error) {
    switch (err.message) {
      case 'Version superseded': return { key: 'superseded' }
      case 'Session storage unavailable': return { key: 'storage' }
      case 'offline': return { key: 'offline' }
    }
  }
  return { key: 'failed', diagnostic: err instanceof Error ? err.message : undefined }
}
export function CreativeProposalPanel(props: Props) {
  return <ProposalEditor key={JSON.stringify([props.tenant,props.head.projectId])} {...props} />
}
function ProposalEditor({ onReadAccess,exit,transport,head,tenant,timeline,disabled,access,drawCandidate,accepted,readback }: Props) {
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
      setChoice(undefined)
      setDenied(true)
      onReadAccess?.(false)
      throw Error('Session changed. Reopen the editor.')
    }
    const scope = journal ?? proposalActions(tenant,head.projectId,actor)
    setActions(scope.read())
    setJournal(scope)
    return scope
  }
  const session = useRef<string | null>(null)
  const [cutIssue,setCutIssue] = useState('')
  const [choice,setChoice] = useState<{ id: string; pin: string }>()
  const [time,setTime] = useState('')
  const [localHint,hint]=useState(false)
  const [position,setPosition] = useState('')
  const [prompt,setPrompt] = useState('')
  const instruction = useRef<HTMLTextAreaElement>(null)
  const [message,setMessage] = useState<Notice>()
  const cutLabel = useRef<HTMLLabelElement>(null)
  const { locale, setLocale, t } = useTranslation()
  const [refusal,setRefusal] = useState<Refusal>()
  const feedback = useRef<HTMLParagraphElement>(null)
  const [busy,setBusy] = useState(false)
  const [selectedId,setSelectedId] = useState('')
  const [choices,setChoices] = useState<ConflictChoices>({})
  const [refreshRequired,setRefreshRequired] = useState(false)
  const epoch = useRef(0)
  const listRequest = useRef(0)
  const pictures = useMemo(() => {
    const byId = new Map<string, TimelineProjection['tracks'][number]['clips'][number] | undefined>()
    for (const track of timeline?.tracks ?? []) {
      for (const clip of track.clips) {
        byId.set(clip.clipId, track.type === 'VIDEO' && !byId.has(clip.clipId) ? clip : undefined)
      }
    }
    return byId
  },[timeline])
  const clips = Array.from(pictures.values()).filter(clip => clip !== undefined)
  const uniquePicture = (id?: string) => id ? pictures.get(id) : undefined
  // An unstaged choice has no ProposalDraft yet. Pin it at selection, not at capture.
  function placementKey(id: string) {
    const clip = uniquePicture(id)
    if (!clip) return ''
    const track = timeline?.tracks.find(track => track.clips.includes(clip))
    return JSON.stringify([tenant,head.projectId,head.timelineId,head.revisionId,head.contentHash,
      journal?.actor,session.current,track?.trackId,clip.trackId,id,clip.artifactId,clip.contentDigest,clip.mediaStreamId])
  }
  function choose(id: string) {
    setChoice(id ? { id, pin:placementKey(id) } : undefined)
  }
  const currentPin = choice ? placementKey(choice.id) : ''
  const reselect = !!choice && (!currentPin || currentPin !== choice.pin)
  const target = reselect ? '' : choice?.id ?? ''
  const selectedClip = uniquePicture(target)
  useLayoutEffect(() => {
    // A → B → A cannot revive the first choice or a delayed capture.
    if (reselect && choice.pin) {
      invalidate()
      listRequest.current++
      setChoice({ id:choice.id,pin:'' })
    }
  },[choice,reselect])
  const split = draft?.split
  // Losing a pin disables actions. Only a user's choice counts as a field edit.
  const staged = !sameDraft(draft,saved?.draft)
  const fieldsChanged = draft?.placements ? position !== '' : split
    ? choice?.id !== split.placement.clipId || !sameCutTime(time,split.timelineTime) : time !== ''
  const pending = staged || fieldsChanged || !!suggestion?.draft
  const latest = versions[0]
  const competing = saved && latest && latest.version > saved.version
  const current = rows.find(p => p.proposalId === selectedId)
  const historyBehind = !!saved && (current?.currentVersion ?? 0) > (latest?.version ?? 0)
  const uncertain = actions.find(a => a.kind === 'confirm' && a.proposalId === selectedId)
  const creation = actions.find(a => a.kind === 'create')
  const creating = !selectedId && !!creation
  const unsent = prompt.trim() !== ''
  const needsDecision = pending || unsent
  const locked = busy || asking || !!uncertain || creating
  const protect = needsDecision || locked
  // The parent only receives an opaque, revocable decision, never draft content.
  useLayoutEffect(() => {
    if (!exit) return
    exit.current = protect ? { mode: locked ? 'locked' : 'dirty' } : null
    return () => { exit.current = null }
  },[exit,protect,locked,prompt,draft,time,position,choice,suggestion,choices,saved,latest,denied,head.revisionId])
  const active = !!journal && !uncertain && !current?.closed && !current?.acceptedVersion && !outcome?.closed && !outcome?.acceptedVersion
  const editable = active && (!selectedId || !!saved) && (!competing || pending)
  const splitError = draft?.placements || draft?.storyboard ? '' : splitTimeError(selectedClip,time,t)
  const splitMatches = !split || (!splitError && split.placement.clipId === target && sameCutTime(split.timelineTime,time))
  // A completed cut leaves the original time on the boundary of the left clip.
  // Test the saved binding independently of the form and legal cut interval.
  const pins = draft?.placements ?? (split ? [split.placement] : [])
  const bindingsCurrent = !!timeline && pins.every(pin => matchesSource(pin,uniquePicture(pin.clipId)))
  const recovery = creation?.recovery
  const originalClip = uniquePicture(recovery?.clipId)
  const stale = draft && (draft.baseRevisionId !== head.revisionId || draft.baseContentHash !== head.contentHash)
  const canReview = bindingsCurrent && !!saved && editable && !needsDecision && !refreshRequired && !historyBehind && !competing && splitMatches
    && saved.draft.baseRevisionId === head.revisionId && saved.draft.baseContentHash === head.contentHash
  const local = suggestion?.draft ?? draft
  const reconciliation = competing && local && pending ? reconcileProposal(saved.draft,local,latest.draft,head,clips,choices,t) : undefined
  useLayoutEffect(() => {
    if (refusal && !busy) feedback.current?.focus()
  }, [refusal,busy])
  function invalidate() { setCutIssue(''); setRefusal(undefined); compare(false); epoch.current++; setReview(undefined); setUndo(undefined); setMessage(undefined) }
  useLayoutEffect(() => { invalidate(); return () => { epoch.current++; listRequest.current++ } },[tenant,head.projectId,head.timelineId,head.revisionId,head.contentHash,disabled,access.blocked])
  function report(error: unknown) {
    const status = (error as {response?:{status?:number}}).response?.status
    if (status === 401 || status === 403) {
      invalidate(); listRequest.current++; setChoice(previous => previous && { ...previous,pin:'' }); setDenied(true)
      onReadAccess?.(false)
    } else setMessage(failure(error))
  }
  useLayoutEffect(() => {
    if (!protect) return
    if (router?.history) return router.history.block({enableBeforeUnload:true,blockerFn:() => {
      setOpen(true); setMessage({key:'leave'}); instruction.current?.focus()
      return true
    }})
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = '' }
    window.addEventListener('beforeunload',warn)
    return () => window.removeEventListener('beforeunload',warn)
  },[protect,router])
  useLayoutEffect(() => {
    const pic = review?.preview ?? undo
    if (before || !open || !pic || disabled || access.blocked) return
    drawCandidate({ revisionId: pic.baseRevisionId,canonicalTimelineJson:pic.canonicalTimelineJson,kind:'proposal' })
    return () => drawCandidate(null)
  },[before,open,review,undo,drawCandidate,disabled,access.blocked])
  useEffect(() => {
    if (!open) return
    const request = ++listRequest.current
    session.current = null
    void Promise.all([api.actor(),api.list(),sessionKey()]).then(([actor,values,key]) => {
      if (request !== listRequest.current) return
      const scope = bind(actor); session.current = key; setRows(values)
      if (!selectedId && !link.has('proposal')) return recoverCreation(scope,request)
    })
      .catch(e => { if (request === listRequest.current) report(e) })
    return () => { listRequest.current++ }
  },[open,api])
  function edit(next: ProposalDraft) { invalidate(); setChoices({}); setDraft(next) }
  function adoptVersion(v?: ProposalVersion) {
    invalidate(); setSaved(v); setDraft(v?.draft); setSuggestion(undefined); setChoices({}); setRefreshRequired(false)
    choose(v?.draft.split?.placement.clipId ?? v?.draft.placements?.[0]?.clipId ?? '')
    hint(false); setTime(v?.draft.split?.timelineTime ?? ''); setPosition('')
  }
  function canLeave() {
    if (!needsDecision) return true
    setMessage({key:'switch'})
    if (unsent) instruction.current?.focus()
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
      if(!choice)setMessage({key:'unknown'})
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
    const keepEdits = unsent || fieldsChanged || (pending && (!local || await draftFingerprint(local) !== pin.fingerprint))
    if (request !== listRequest.current || visit !== epoch.current || !scope.finish(pin)) return
    setActions(scope.read())
    if (keepEdits) {
      setMessage({key:'preserved'})
      return
    }
    setDenied(false); setSelectedId(pin.intent); setVersions(all); adoptVersion(original)
    const latest = all[0]
    setRows(rows => rows.some(r => r.proposalId === pin.intent) ? rows :
      [{proposalId:pin.intent,currentVersion:latest.version,title:latest.draft.title,closed:false},...rows])
    setMessage({key:'verified', version:latest.version})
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
      onReadAccess?.(true)
      if (latest?.version !== all[0]?.version) setChoices({})
      if (selectedId && !needsDecision && (!saved || saved.version === latest?.version)) adoptVersion(all[0])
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
        if (visit === epoch.current) setMessage({key:'unverified'})
        return
      } catch (err) {
        if (statusOf(err) !== 404) throw err
      }
      // A missing version is inconclusive. Only an explicit same-key retry is safe.
      const list = await api.list()
      if (visit !== epoch.current || list.some(v => v.proposalId === creation.intent)) {
        if (visit === epoch.current) setMessage({key:'listed'})
        return
      }
      if (splitTimeError(clip,recovery.time) || await draftFingerprint(draft) !== creation.fingerprint ||
          (pending && (fieldsChanged || !local || await draftFingerprint(local) !== creation.fingerprint))) {
        if (visit === epoch.current) setMessage({key:'different'})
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
    if (value.split && (!selectedClip || !matchesSource(value.split.placement,selectedClip)
        || value.baseRevisionId !== head.revisionId || value.baseContentHash !== head.contentHash)) return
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
      setMessage({key:'savedVersion', version:v.version})
      try {
        const [all,list,result] = await Promise.all([api.history(v.proposalId),api.list(),api.outcome(v.proposalId)])
        if (acknowledged !== epoch.current) return
        setVersions(all); setRows(list); setOutcome(result)
      } catch (error) {
        if (acknowledged === epoch.current) report(error)
        if (acknowledged === epoch.current) { setRefreshRequired(true); setMessage({key:'refreshVersion', version:v.version}) }
      }
    } catch (e) {
      if (visit === epoch.current) {
        if (statusOf(e) === 422 && value.split) {
          setRefusal(splitRefusal(e,value.split.placement.clipId,!!retry))
        } else if (refused(e)) await rejected(e)
        else report(e)
      }
    } finally { writing.current = false; setBusy(false); setActions(journal.read()) }
  }
  async function rejected(error: unknown) {
    invalidate()
    setRefreshRequired(true)
    if (statusOf(error) === 401 || statusOf(error) === 403) {
      // Mask content during the readback. Only a denied read retires the selection.
      setDenied(true)
      await refresh()
      setMessage({key:'denied'})
    } else setMessage(failure(error))
  }
  function plainDraft(value: string): ProposalDraft | undefined {
    const clip = selectedClip
    const point = parseRational(value)
    if (!clip || !point || stale || !bindingsCurrent || splitTimeError(clip,value)) return
    return { title: draft?.title ?? 'Split ' + clip.clipId, refId:'main', baseRevisionId:draft?.baseRevisionId ?? head.revisionId,
      baseContentHash:draft?.baseContentHash ?? head.contentHash,split:{ placement:{ slot:'',clipId:clip.clipId,artifactId:clip.artifactId,
        contentDigest:clip.contentDigest,streamId:clip.mediaStreamId },
        suggestion:split?.placement.clipId === clip.clipId && bindingsCurrent && !stale ? split.suggestion : undefined,timelineTime:formatRational(point) },adjustments:[] }
  }
  function stageCut(value: string) {
    if (split && target === split.placement.clipId && sameCutTime(split.timelineTime,value)) return
    const next = plainDraft(value)
    if (!next?.split) return
    const restored = saved?.draft
    if (restored?.split && sameDraft(next,restored)) {
      edit(restored)
      setTime(restored.split.timelineTime)
    } else {
      edit(next)
      setTime(next.split.timelineTime)
    }
  }

  const cutBlock = reselect ? 'reselect' : !selectedClip ? 'missing'
    : pending || prompt || suggestion ? 'keep'
    : !editable || !bindingsCurrent || stale || competing || historyBehind || refreshRequired || review || undo
      || actions.length || busy || asking || disabled || access.blocked || denied ? 'locked'
    : !transport ? 'unavailable' : ''
  async function capture() {
    if (cutBlock || !timeline || !selectedClip || !journal || !transport) return
    const visit = epoch.current, request = listRequest.current
    const preview = transport.current
    const key = await sessionKey().catch(() => null)
    if (!mounted.current || visit !== epoch.current || request !== listRequest.current) return
    if (!key || key !== session.current) { setChoice(undefined); setCutIssue('expired'); return }
    if (writing.current || inFlight.current || !access.canStart() || journal.read().length) { setCutIssue('locked'); return }
    const point = preview === transport.current && preview?.captureCut?.(target,head.revisionId,head.contentHash)
    const value = point && cutText(point)
    if (!point || !value) { setCutIssue('unavailable'); return }
    if (splitTimeError(selectedClip,value)) { setCutIssue('outside'); return }
    if (!simplePicture(timeline,selectedClip,point)) { setCutIssue('mapping'); return }
    if (!sameCutTime(value,time)) stageCut(value)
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
            || typeof op.parameters.splitTimelineTime !== 'string' || !sameCutTime(op.parameters.splitTimelineTime,split.timelineTime)) throw Error('Review differs from the selected split.')
      }
      if (visit === epoch.current) setReview(result)
    } catch (e) {
      if (visit !== epoch.current) return
      if (statusOf(e) === 422 && split) setRefusal(splitRefusal(e,split.placement.clipId,false))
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
        if (!adopt && mounted.current) setMessage({key:'undoCheck'})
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
    if (!saved || !journal || writing.current || uncertain || needsDecision || competing || historyBehind || refreshRequired) return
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
    if (!active || creating || writing.current || inFlight.current || !selectedClip || !bindingsCurrent || stale || pending || competing || refreshRequired || historyBehind) return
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
        setMessage({key:'mismatch'})
        return
      }
      setPrompt('')
      setSuggestion(result)
    } catch (e) { if (visit === epoch.current) report(e) }
    finally { inFlight.current = false; setAsking(false) }
  }
  const usage = suggestion?.inference
  const proposed = suggestion?.draft?.split
  const source = (proposed ?? split)?.suggestion
  const recoverPrompt = unsent && (!editable || !!competing || historyBehind)
  useLayoutEffect(() => {
    if (!denied && recoverPrompt && open) instruction.current?.focus()
  },[denied,recoverPrompt,open])
  if (denied) return <section className="ff-creative-proposals">
    <p role="alert">{t('timeline.proposal.access')}</p>
    {protect && <p role="status">{t('timeline.proposal.leave')}</p>}
    {needsDecision && !locked && <Button type="button" onClick={() => { setPrompt(''); adoptVersion(latest) }}>{t('timeline.proposal.discard')}</Button>}
    <Button type="button" onClick={() => void refresh()}>{t('timeline.proposal.refresh')}</Button>
  </section>
  const warning = !stale && bindingsCurrent && selectedClip &&
    keyframeHint(selectedClip.clipId, selectedClip.pictureChannels, t)
  const original = source && versions.find(v=>v.version===source.fromVersion)?.draft.split?.timelineTime
  const seconds = (text: string) => cutSeconds(text) + ' ' + t('timeline.cut.unit')
  const bound = draft?.placements?.map(b => b.clipId)
  return <section className="ff-creative-proposals" aria-label={t('timeline.proposal.section')}>
    <Button type="button" aria-expanded={open} disabled={busy} onClick={() => { if (open && unsent && !canLeave()) return; invalidate(); setOpen(!open) }}>{t('timeline.proposal.toggle')}</Button>
    {open && <label>{t('common.localeSelector')} <select value={locale}
      onChange={event => setLocale(event.target.value === 'zh-CN' ? 'zh-CN' : 'en')}>
      <option value="en">{t('common.localeEnglish')}</option>
      <option value="zh-CN">{t('common.localeChinese')}</option>
    </select></label>}
    {open && recoverPrompt && <label className="proposal-prompt">
      <span>{t('timeline.proposal.recoverInstruction')}</span>
      <textarea readOnly ref={instruction} value={prompt} onFocus={event => event.currentTarget.select()} />
    </label>}
    {open && <fieldset disabled={busy || disabled || !timeline || access.blocked}>
      <legend>{t('timeline.proposal.project')}</legend>
      <label>{t('timeline.proposal.proposal')} <select aria-label={t('timeline.proposal.pick')} value={selectedId} onChange={e => void openId(e.target.value)}>
        <option value="">{t('timeline.proposal.new')}</option>{rows.map(p => <option key={p.proposalId} value={p.proposalId}>{p.title} · v{p.currentVersion}{p.acceptedVersion ? ' · ' + t('timeline.proposal.done') : p.closed ? ' · ' + t('timeline.proposal.closed') : ''}</option>)}
      </select></label>
      <Button type="button" onClick={() => void refresh()}>{t('timeline.proposal.refresh')}</Button>
      {saved && <label>{t('timeline.proposal.version')} <select aria-label={t('timeline.proposal.versionPick')} value={saved.version} onChange={e => { if (canLeave()) adoptVersion(versions.find(v => v.version === Number(e.target.value))) }}>
        {versions.map(v => <option key={v.version} value={v.version}>v{v.version} · {v.origin} · {v.authorId}</option>)}</select></label>}
      {!timeline && <p role="status">{t('timeline.proposal.load')}</p>}
      {outcome?.workflowPlanDigest && <p>Workflow proposal · {bound?.join(', ')} · {selectedId===link.get('proposal')&&run&&/^[a-zA-Z0-9_-]{1,128}$/.test(run)&&<a target="_blank" rel="noopener" href={location.pathname.replace(/\/edit$/,'/workflow')+'?run='+run}>Return to run {run}</a>} · plan <code>{outcome.workflowPlanDigest}</code>.
        Approval releases the workflow. Review and confirm separately to edit the timeline.</p>}
      {timeline && editable && stale && <p role="status">{t('timeline.proposal.advance')} <code>{head.revisionId}</code>.
        {outcome?.workflowPlanDigest ? t('timeline.proposal.keep')
          : bindingsCurrent ? t('timeline.proposal.rebase') : t('timeline.proposal.blocked')}</p>}
      {timeline && editable && split && !reselect && !fieldsChanged && bindingsCurrent && splitError && <p role="alert">{splitError}</p>}
      {timeline && !bindingsCurrent && <p role="alert">{t('timeline.proposal.sourceChanged')}</p>}
      {draft?.placements && <div aria-label="Bound pictures">
        {draft.placements.map(pin => <p key={pin.clipId}>{pin.clipId} · {pin.artifactId} · {pin.streamId} · {pin.contentDigest}</p>)}
      </div>}
      {saved && <p>{t('timeline.proposal.basis')} <code>{saved.draft.baseRevisionId}</code> · <code>{saved.contentDigest}</code></p>}
      {creating && refusal?.kind !== 'retry' && <p role="alert">{creation?.fingerprint
        ? t('timeline.split.pending') : t('timeline.split.legacy')}</p>}
      {creating && creation && journal && (recovery && retryable(creation,tenant,head.projectId,journal.actor)
        ? <section aria-label={t('timeline.proposal.pending')}>
          <p>{creation.origin} · {recovery.clipId} · {recovery.time} s · <code>{creation.intent}</code></p>
          <p>{t('timeline.split.check')}</p>
          {!originalClip && <p>{t('timeline.split.missing')}</p>}
          <Button type="button" disabled={!originalClip || !active || fieldsChanged} onClick={() => void retryCreation()}>{t('timeline.split.again')}</Button>
        </section>
        : <p>{t('timeline.split.inspect')}</p>)}
      {uncertain && <p role="alert">{t('timeline.proposal.uncertain')}</p>}
      {local?.split && <p className="proposal-times">
        {source && original && <span>{t('timeline.cut.original')} {seconds(original)}</span>}
        {source && <span>{t('timeline.cut.suggested')} {seconds(source.proposedTime)}</span>}
        {!proposed && <span>{t('timeline.cut.current')} {seconds(local.split.timelineTime)} · {local.split.timelineTime}</span>}
        {staged && !proposed && <strong>{t('timeline.cut.unsaved')}</strong>}
      </p>}
      {source && local?.split && <aside aria-label={t('timeline.proposal.source')} style={{overflowWrap:'anywhere'}}>
        <p>{local.split.placement.clipId} · {local.split.placement.artifactId} · {local.split.placement.streamId} · {local.split.placement.contentDigest}</p>
        <p>{t('timeline.proposal.base')} {local.baseRevisionId} · {local.baseContentHash} · v{source.fromVersion}</p>
        <p>{t('timeline.proposal.time')} · {original ?? t('timeline.proposal.uncut')} → {t('timeline.proposal.propose')} {source.proposedTime} s</p>
        {!proposed && <p>{staged ? t('timeline.proposal.draft') : saved?.origin === 'MANUAL' ? t('timeline.proposal.human') : t('timeline.proposal.saved')} · {local.split.timelineTime} s</p>}
        <details><summary>{t('timeline.proposal.settings')}</summary>{source.promptDigest} · {t('timeline.proposal.temperature')} {source.temperature} · {t('timeline.proposal.limit')} {source.tokenLimit} tokens</details>
      </aside>}
      {editable && <>
        {!draft?.storyboard && <label>{t('timeline.proposal.picture')} <select aria-label={t('timeline.proposal.picturePick')} value={target} disabled={!!suggestion?.draft} onChange={e => {
          if (position !== '') { setMessage({key:'horizontal'}); return }
          invalidate(); choose(e.target.value)
        }}>
          <option value="">{t('timeline.proposal.placement')}</option>{clips.filter(c => !bound || bound.includes(c.clipId)).map(c => <option key={c.clipId} value={c.clipId}>{c.clipId}</option>)}
        </select></label>}
        {!draft && selectedClip && !suggestion?.draft && !fieldsChanged && <Button type="button" onClick={() => {
          edit({ title:'Adjust '+selectedClip.clipId, refId:'main', baseRevisionId:head.revisionId,baseContentHash:head.contentHash,
            placements:[{ slot:'',clipId:selectedClip.clipId,artifactId:selectedClip.artifactId,
              contentDigest:selectedClip.contentDigest,streamId:selectedClip.mediaStreamId }],adjustments:[] })
        }}>{t('timeline.proposal.adjustPicture')}</Button>}
        {draft?.placements ? <>
          {!localHint && <Button type="button" disabled={!!suggestion?.draft || !target || !!position} onClick={()=>{invalidate();hint(true);setPosition('500000')}}>Suggest centered framing</Button>}
          {localHint && <aside>Local composition rule · {target} · POSITION_X_MICROS → 500000. Edit before staging. Saved as manual.
            <Button type="button" onClick={()=>{invalidate();hint(false);setPosition('')}}>Reject framing suggestion</Button></aside>}
          <label>Horizontal position (composition micros) <Input disabled={!!suggestion?.draft} type="text" inputMode="numeric" value={position} onChange={e => { invalidate(); setPosition(e.target.value) }} /></label>
          <Button type="button" disabled={!!suggestion?.draft || !target || !/^[+-]?\d+$/.test(position) || Math.abs(Number(position)) > 16000000} onClick={() => {
            edit({ ...draft,adjustments:[...draft.adjustments.filter(a => a.clipId !== target || a.field !== 'POSITION_X_MICROS'),
              { clipId:target,field:'POSITION_X_MICROS',value:Number(position) }] }); hint(false); setPosition('')
          }}>Stage position</Button>
          {!stale && bindingsCurrent && selectedClip?.pictureChannels?.MASK_FEATHER?.map(key => {
            const keyTime = formatRational(key.time)
            const matches = (a: ProposalDraft['adjustments'][number]) => {
              const time = a.keyTime && parseRational(a.keyTime)
              return a.clipId === target && a.field === 'MASK_FEATHER_KEY_MICROS' && !!time && compareTimes(time,key.time) === 0
            }
            const value = draft.adjustments.find(matches)?.value ?? key.value
            return <label key={keyTime}>{t('timeline.proposal.feather')} · {keyTime}
              <input type="range" min={0} max={500000} step={1} value={value}
                disabled={!!suggestion?.draft || fieldsChanged} onChange={e => {
                  const next = e.currentTarget.valueAsNumber
                  if (!Number.isInteger(next) || next < 0 || next > 500000) return
                  edit({ ...draft, adjustments:[...draft.adjustments.filter(a => !matches(a)),
                    {clipId:target,field:'MASK_FEATHER_KEY_MICROS',keyTime,value:next}] })
                }} />
              <output>{value}</output>
            </label>
          })}
          {draft.adjustments.map((a,i) => <p key={a.clipId + a.field + a.keyTime}>{a.clipId} · {a.field} {a.keyTime} → {a.value}
            <Button type="button" disabled={!!suggestion?.draft || fieldsChanged} onClick={() => edit({ ...draft,adjustments:draft.adjustments.filter((_,n) => n !== i) })}>Remove adjustment</Button></p>)}
        </> : draft?.storyboard ? <ProposalSelection tenant={tenant} project={head.projectId} value={draft.storyboard} change={storyboard=>edit({...draft,storyboard})}/> : <>
          {warning && <p role="status" style={{overflowWrap:'anywhere'}}>{warning}</p>}
          <div className="proposal-cut">
          {selectedClip && <p>{selectedClip.clipId} · {seconds(formatRational(selectedClip.start))} – {seconds(formatRational(selectedClip.end))}
            <br/>{t('timeline.cut.source')} {selectedClip.mediaAssetId || selectedClip.artifactId} · {selectedClip.mediaStreamId}</p>}
          <label ref={cutLabel}>{t('timeline.proposal.cut')} <Input disabled={!!suggestion?.draft} value={time} onChange={e => { invalidate(); setTime(e.target.value) }} /></label>
          <Button type="button" disabled={!!suggestion?.draft || stale || !bindingsCurrent || !!splitError} onClick={() => stageCut(time)}>{t('timeline.proposal.stage')}</Button>
          <Button type="button" disabled={!!cutBlock} onClick={() => void capture()}>{t('timeline.cut.use')}</Button>
          <p role="status">{t('timeline.cut.' + (cutBlock || cutIssue || 'hint'))}</p>
          </div>
        </>}
        {fieldsChanged && <><p>{splitError || t('timeline.proposal.unstaged')}</p>
          <Button type="button" onClick={() => {
            invalidate(); setPosition(''); if (!draft?.placements) { choose(split?.placement.clipId ?? ''); setTime(split?.timelineTime ?? '') }
          }}>{t('timeline.proposal.restore')}</Button></>}
        {draft && !competing && !suggestion?.draft && !fieldsChanged && stale && !outcome?.workflowPlanDigest && <Button type="button" disabled={!bindingsCurrent || !splitMatches} onClick={() => edit({ ...draft,split:split ? {...split,suggestion:undefined} : draft.split,baseRevisionId:head.revisionId,baseContentHash:head.contentHash })}>{t('timeline.proposal.rebind')}</Button>}
        {refusal && <p role="alert" tabIndex={-1} ref={feedback} style={{overflowWrap:'anywhere'}}>
          {refusal.kind === 'target' ? t('timeline.split.target', { clip: refusal.clip })
            : refusal.kind === 'retry' ? t('timeline.split.retry') : t('timeline.split.generic')}
        </p>}
        {refusal && !draft?.placements && !draft?.storyboard && !suggestion?.draft &&
          <Button type="button" onClick={() => cutLabel.current?.control?.focus()}>{t('timeline.proposal.return')}</Button>}
        <Button type="button" disabled={creating || !draft || !!draft.placements?.some(p => !draft.adjustments.some(a => a.clipId === p.clipId)) || !!stale || !bindingsCurrent || !splitMatches || !staged || fieldsChanged || !!suggestion?.draft || !!competing || refreshRequired || historyBehind} onClick={() => { if (draft) void save(draft,'MANUAL') }}>{t('timeline.proposal.save')}</Button>
        {!recoverPrompt && <label className="proposal-prompt"><span>{t('timeline.proposal.prompt')}</span> <textarea ref={instruction} aria-label={t('timeline.proposal.conversation')} disabled={!!suggestion?.draft} value={prompt} onChange={e => { invalidate(); setPrompt(e.target.value) }} /></label>}
        <Button type="button" disabled={creating || asking || !selectedClip || !bindingsCurrent || !!stale || !!draft?.storyboard || !prompt.trim() || pending || !!competing || refreshRequired || historyBehind} onClick={() => void ask()}>{t('timeline.proposal.suggest')}</Button>
        {asking && <p role="status">{t('timeline.proposal.waiting')}</p>}
        {suggestion && <div role="status">{suggestion.message}
          {usage && <p>{usage.elapsedMillis} ms{usage.inputTokens != null && ' · '+t('timeline.proposal.inputs')+' '+usage.inputTokens+' tokens'}
            {usage.outputTokens != null && ' · '+t('timeline.proposal.outputs')+' '+usage.outputTokens+' tokens'} · {t('timeline.proposal.cost')}</p>}
          {proposed && !competing && <Button type="button" disabled={reselect || !!stale} onClick={()=>{
            if (!suggestion.draft || reselect || stale) return
            edit(suggestion.draft); setTime(proposed.timelineTime); setSuggestion(undefined)
          }}>{t('timeline.proposal.edit')}</Button>}
          {suggestion.draft && <Button type="button" disabled={reselect || creating || !!competing || fieldsChanged || refreshRequired || historyBehind || suggestion.draft.baseRevisionId !== head.revisionId || suggestion.draft.baseContentHash !== head.contentHash} onClick={() => { if (suggestion.draft) void save(suggestion.draft,'PAGE_AI') }}>{t('timeline.proposal.saveAi')}</Button>}
          <Button type="button" onClick={() => { invalidate(); setSuggestion(undefined); setChoices({}) }}>{t('timeline.proposal.decline')}</Button></div>}
        {saved && <Button type="button" disabled={!canReview} onClick={() => void preview()}>{t('timeline.proposal.review')}</Button>}
      </>}
      {(refreshRequired || historyBehind) && <p>{t('timeline.proposal.inspect')}</p>}
      {needsDecision && !busy && !asking && <Button type="button" onClick={() => { setPrompt(''); adoptVersion(latest) }}>{t('timeline.proposal.discard')}</Button>}
      {reconciliation && latest && local && saved && <section aria-label={t('timeline.proposal.competing')}>
        <p>{t('timeline.proposal.latestVersion',{version:latest.version})}</p>
        <details open><summary>{t('timeline.proposal.pendingChange',{origin:t(suggestion?.draft ? 'timeline.proposal.ai' : 'timeline.proposal.manual'),version:saved.version})}</summary><pre>{JSON.stringify(local,null,2)}</pre></details>
        <details open><summary>{t('timeline.proposal.by',{version:latest.version,actor:latest.authorId})}</summary><pre>{JSON.stringify(latest.draft,null,2)}</pre></details>
        {reconciliation.reason && <p role="status">{reconciliation.reason}</p>}
        {reconciliation.conflicts.map(c => <fieldset key={c.key}><legend>{c.label}</legend>
          <p>{t('timeline.proposal.diff',{mine:c.local, theirs:c.latest})}</p>
          <Button type="button" aria-pressed={choices[c.key] === 'local'} onClick={() => setChoices({...choices,[c.key]:'local'})}>{t('timeline.proposal.local')}</Button>
          <Button type="button" aria-pressed={choices[c.key] === 'latest'} onClick={() => setChoices({...choices,[c.key]:'latest'})}>{t('timeline.proposal.latest')}</Button>
        </fieldset>)}
        <Button type="button" disabled={!active || !reconciliation.draft || fieldsChanged || refreshRequired}
          onClick={() => { if (reconciliation.draft) void save(reconciliation.draft,suggestion?.draft ? 'PAGE_AI' : 'MANUAL',latest) }}>{t('timeline.proposal.reconcile')}</Button>
      </section>}
      {saved && <details><summary>{t('timeline.proposal.changes')}</summary><pre>{JSON.stringify({ previous: versions.find(v => v.version === saved.predecessor)?.draft, current: draft },null,2)}</pre></details>}
      {review && canReview && <>
        <Button type="button" aria-pressed={before} onClick={()=>compare(!before)}>{before?t('timeline.proposal.after'):t('timeline.proposal.before')}</Button>
        <p>{before?t('timeline.proposal.current'):t('timeline.proposal.proposed')} · {bound?.join(', ')} · v{saved?.version}</p>{split && <p>{t('timeline.proposal.reviewed',{clip:split.placement.clipId,time:split.timelineTime})}</p>}<ol aria-label={t('timeline.proposal.ops')}>{review.effective.operations.map((op,i) => <li key={i}>{op.target?.clipId} · {op.definitionId}
        <details><summary>{t('timeline.proposal.values')}</summary><pre>{JSON.stringify({ saved:JSON.parse(review.baseTimelineJson).tracks.flatMap((t: { clips: { clipId: string }[] }) => t.clips).find((c: { clipId: string }) => c.clipId === op.target?.clipId),
          from:review.defaults[i].parameters,to:op.parameters },null,2)}</pre></details></li>)}</ol>
        <p>{review.approvingActor} · <code>{review.preview.finalCandidateHash}</code></p>
        <Button type="button" onClick={invalidate}>{t('timeline.proposal.cancel')}</Button>
        <Button type="button" disabled={before} onClick={() => void confirm('adopt')}>{t('timeline.proposal.confirm')}</Button></>}
      {uncertain && outcome?.receipt && <p>{t('timeline.proposal.mismatched',{actor:outcome.acceptedBy ?? '',version:outcome.acceptedVersion ?? ''})}</p>}
      {!uncertain && outcome?.receipt && <><p>{t('timeline.proposal.adopted',{actor:outcome.acceptedBy ?? '',version:outcome.acceptedVersion ?? ''})} · {outcome.receipt.status} · <code>{outcome.receipt.newRevisionId}</code></p>
        {outcome.receipt.newRevisionId === head.revisionId && <Button type="button" onClick={() => void prepareUndo()}>{t('timeline.proposal.undo')}</Button>}</>}
      {!uncertain && undo && <Button type="button" onClick={() => void confirm('undo')}>{t('timeline.proposal.confirmUndo')}</Button>}
      {saved && !current?.closed && <Button type="button" disabled={!!uncertain || needsDecision || !!competing || historyBehind || refreshRequired} onClick={() => void closeProposal()}>{t('timeline.proposal.close')}</Button>}
      {message && <p role="status">{t('timeline.proposal.' + message.key, message.version == null ? {} : {version:message.version})}{message.diagnostic && <span> · <code>{message.diagnostic}</code></span>}</p>}
    </fieldset>}
  </section>
}
