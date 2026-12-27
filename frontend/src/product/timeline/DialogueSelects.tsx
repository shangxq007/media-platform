import { useEffect, useLayoutEffect, useRef, useState, type MutableRefObject } from 'react'
import { readEditingBranch } from '../../api/app/timeline-query.gateway'
import { currentOidcTransportRevision, getOidcSessionKey, subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { mediaActor } from '../../api/source-representations'
import { useTranslation } from '../../localization'
import { selectsCopy } from '../../localization/selectsCopy'
import { saveProjectDraft } from '../storyboard/projectDraft'
import { arrange, interview, pick, sameBoundary, sameSelection, selects, type Entry } from './dialogue-selects'
import { span, type RangeCue } from './edit-suggestion-batch'
import { useSelectsPlayer, type Listening } from './SelectsPlayer'
import { sourceTimeAt, timelineDuration } from './timeline-preview'
import type { TimelineProjection } from './timeline-projection'
import { add, formatRational as fmt, rational, subtract } from './trim'
import { projectId } from './types'

type Notice = 'changed'|'invalid'|'saved'|'failed'|'conflict'|'unknown'|'damaged'|'stale'|'blocked'
type Visit = { key: string; base: string; pin?: string; prior: string | null; saved?: Entry[]; rows: Entry[]; notice?: Notice }
export type SelectionScope = {
  scope: string
  tenant: string
  project: string
  revision: string
  hash: string
  fps: number
  locks: string[]
  pending: MutableRefObject<Visit | null>
  onChange: (dirty: boolean) => void
  session?: number
  onBusy?: (busy: boolean) => void
  deny: () => void
}

export function DialogueSelects({ owner, timeline, lines, match, audio }: {
  owner: SelectionScope; timeline: TimelineProjection; lines: RangeCue[]; match?: RangeCue; audio: Listening | null
}) {
  const { locale } = useTranslation()
  const t = locale === 'zh-CN' ? selectsCopy.zh : selectsCopy.en
  const { scope, revision, hash, fps, tenant, project, pending } = owner
  const pair = interview(timeline,owner.locks)
  const base = JSON.stringify([revision,hash,fps])
  const [draft,setDraft] = useState<Visit>()
  const [busy,setWorking] = useState(false)
  function setBusy(value: boolean) {
    current.current.onBusy?.(value)
    setWorking(value)
  }
  const [denied,setDenied] = useState(false)
  const [removed,setRemoved] = useState<{ row: Entry; index: number }>()
  const subject = useRef<string | null>(null)
  const session = useRef<AbortController | null>(null)
  const root = useRef<HTMLElement>(null)
  const focus = useRef<number | null>(null)
  const current = useRef(owner)
  current.current = owner
  const dirty = pending.current?.key === draft?.key && !!draft
  const rows = draft?.rows ?? []
  const plan = pair && arrange(rows,lines,pair.picture)
  const blocked = !plan || !audio || audio.clipId !== pair?.voice.clipId
  const notice = draft?.notice
  const stale = notice === 'stale' || notice === 'damaged'
  const uncertain = notice === 'unknown' || notice === 'conflict'
  const binding = pair?.pin

  function active(controller: AbortController, stamp: number) {
    return controller === session.current && !controller.signal.aborted && stamp === currentOidcTransportRevision()
  }
  async function access(controller: AbortController) {
    try {
      return await sessionBoundRequest(async ({ signal, expectedOidcBinding }) => {
        // Keep the SDK session (not the token) pinned across Web Lock waits.
        // A silent renewal may change the credential without changing this key.
        if (expectedOidcBinding) {
          const key = await getOidcSessionKey()
          signal.throwIfAborted()
          if (!key || (subject.current !== null && key !== subject.current)) throw Error()
          subject.current = key
        }
        const actor = await mediaActor(tenant, signal, expectedOidcBinding)
        signal.throwIfAborted()
        const check = await readEditingBranch(projectId(project),'main',signal,expectedOidcBinding)
        signal.throwIfAborted()
        if (!check.ok) {
          if (/AUTH|TENANT/.test(check.code)) current.current.deny()
          throw Error()
        }
        if (check.value.head.revisionId !== revision || check.value.head.contentHash !== hash) throw Error()
        return { data: { key: JSON.stringify(['dialogue-selects-v1',actor,scope]), stamp: currentOidcTransportRevision() } }
      }, controller.signal)
    } catch (e) {
      if (!controller.signal.aborted && [401,403].includes((e as {response?:{status:number}})?.response?.status ?? 0)) current.current.deny()
      return null
    }
  }
  function retire(controller: AbortController) {
    if (controller.signal.aborted) return
    controller.abort()
    setDenied(true)
    setDraft(undefined)
    setRemoved(undefined)
    setBusy(false)
    player.stop()
  }
  async function verify() {
    const controller = session.current
    if (!controller || controller.signal.aborted || !draft) return false
    const proof = await access(controller)
    if (proof?.key === draft.key && active(controller,proof.stamp)) return true
    retire(controller)
    return false
  }
  const player = useSelectsPlayer(audio,verify)

  function remember(value: Visit, edited: boolean) {
    pending.current = edited ? value : null
    current.current.onChange(edited)
    setDraft(value)
  }
  function open(key: string, discard = false) {
    const held = !discard && pending.current?.key === key ? pending.current : null
    const empty = { key,base,pin:binding,rows:[],prior:null }
    // Memory is subject to the same source and clock checks as persisted rows.
    if (held && (!binding || held.base !== base || held.pin !== binding)) {
      setDraft({ ...empty,prior:held.prior,notice:binding ? 'stale' : 'blocked' })
      return
    }
    let prior
    try { prior = localStorage.getItem(key) }
    catch {
      if (discard) setDraft(current => current && { ...current,notice:'unknown' })
      else setDraft({ ...(held || empty),notice:'failed' })
      return
    }
    if (held) {
      const expected = JSON.stringify({ version:1,base,pair:binding,rows:held.rows })
      if (prior === expected) { remember({ ...held,prior,saved:held.rows,notice:'saved' },false); return }
      remember({ ...held,notice: prior === held.prior ? 'changed' : 'conflict' },true)
      return
    }
    if (prior === null) { remember(empty,false); return }
    if (!pair) { setDraft({ ...empty,prior,notice:'blocked' }); return }
    try {
      const saved = selects.parse(JSON.parse(prior))
      if (saved.base !== base || saved.pair !== binding || !arrange(saved.rows,lines,pair.picture)) {
        setDraft({ ...empty,prior,notice:'stale' })
      } else remember({ ...empty,prior,rows:saved.rows,saved:saved.rows,notice:'saved' },false)
    } catch { setDraft({ ...empty,prior,notice:'damaged' }) }
  }
  const lifecycle = useRef({access,open,retire,stop:player.stop})
  lifecycle.current = {access,open,retire,stop:player.stop}
  const [retry,setRetry] = useState(0)
  useLayoutEffect(() => {
    const controller = new AbortController()
    subject.current = null
    session.current = controller
    setDenied(false)
    setDraft(undefined)
    setRemoved(undefined)
    setBusy(false)
    const {access,open,retire,stop} = lifecycle.current
    const unsubscribe = subscribeOidcSessionRetirement(() => retire(controller))
    void access(controller).then(proof => {
      if (controller.signal.aborted) return
      if (!proof || !active(controller,proof.stamp)) retire(controller)
      else open(proof.key)
    })
    return () => {
      unsubscribe()
      controller.abort()
      current.current.onBusy?.(false)
      stop()
    }
    // Fresh server authority on each projection visit. Draft objects are not authorization.
  },[scope,tenant,project,revision,hash,fps,binding,retry,owner.session])
  useLayoutEffect(() => {
    if (focus.current === null) return
    const target = root.current?.querySelectorAll<HTMLElement>('li')[focus.current]
    ;(target || root.current)?.focus()
    focus.current = null
  },[rows])
  useEffect(() => {
    if (!draft) return
    const changed = (e: StorageEvent) => {
      if (e.key === draft.key || e.key === null) {
        player.stop()
        setDraft(old => old && { ...old,notice:'conflict' })
      }
    }
    const check = () => { void verify() }
    window.addEventListener('storage',changed)
    window.addEventListener('focus',check)
    return () => {
      window.removeEventListener('storage',changed)
      window.removeEventListener('focus',check)
    }
  })
  if (!draft) return denied ? <p role="alert">{t.denied} <button type="button" onClick={() => setRetry(x => x+1)}>{t.retry}</button></p> : null
  if (!lines.length && !draft.prior && !dirty) return null
  const visit = draft
  function change(next: Entry[],index: number) {
    if (busy || !pair || session.current?.signal.aborted || stale || uncertain) return false
    player.stop()
    if (!arrange(next,lines,pair.picture)) {
      setDraft({ ...visit,notice:'invalid' })
      return false
    }
    const edited = !sameSelection(next,visit.saved ?? [])
    focus.current = Math.min(index,next.length-1)
    remember({ ...visit,rows:next,notice:uncertain ? notice : edited ? 'changed' : next.length ? 'saved' : undefined },edited)
    return true
  }
  function insert(row: Entry,index: number) {
    const next = [...rows]
    next.splice(index,0,row)
    if (change(next,index)) setRemoved(undefined)
  }
  async function persist(clear: boolean) {
    const controller = session.current
    if (!controller || busy || (clear && !window.confirm(t.confirm))) return
    player.stop()
    setBusy(true)
    if (!await verify()) return
    const value = clear ? null : JSON.stringify({ version:1,base,pair:binding,rows })
    let stamp = currentOidcTransportRevision()
    const result = await saveProjectDraft(visit.key,visit.prior,value,() => active(controller,stamp),async () => {
      stamp = currentOidcTransportRevision()
      return await verify() && active(controller,stamp)
    })
    if (!active(controller,stamp) || result === 'retired') { retire(controller); return }
    setBusy(false)
    if (result === 'saved') {
      setRemoved(undefined)
      remember({ ...visit,rows:clear ? [] : rows,saved:clear ? [] : rows,prior:value,notice:clear ? undefined : 'saved' },false)
    } else remember({ ...visit,notice:result },dirty || result === 'unknown')
  }
  return <section className="dialogue-selects" aria-label={t.title} ref={root} tabIndex={-1} style={{minWidth:0,overflowWrap:'anywhere'}}
    onKeyDown={e => e.stopPropagation()}>
    <header><strong>{t.title}</strong> · <small>{t.scope}</small>
    {match && <div><button type="button" disabled={busy || stale || blocked || uncertain}
      onClick={() => insert(pick(match),rows.length)}>{t.add} · {span(match.from,match.until)}</button>
      <span>{match.text}</span></div>}
    <div role="status">{busy ? t.working : notice ? t[notice] : t.empty}
      {dirty && notice !== 'changed' && <> · {t.changed}</>}
    </div>
    </header>
    {blocked && <p>{t.blocked} {match && span(match.from,match.until)}</p>}
    {notice === 'unknown' && <button type="button" disabled={busy} onClick={() => setRetry(x => x+1)}>{t.check}</button>}
    {!stale && !blocked && (dirty || uncertain) && <button type="button" disabled={busy} onClick={async () => {
      const controller = session.current
      if (!controller || busy || !window.confirm(t.confirm)) return
      player.stop()
      setBusy(true)
      const stamp = currentOidcTransportRevision()
      if (!await verify() || !active(controller,stamp)) { retire(controller); return }
      setRemoved(undefined)
      open(visit.key,true)
      setBusy(false)
    }}>{uncertain ? t.reload : t.discard}</button>}
    {stale && <button type="button" disabled={busy} onClick={() => void persist(true)}>{t.clear}</button>}
    {removed && !stale && <button type="button" disabled={busy || blocked || uncertain}
      onClick={() => insert(removed.row,removed.index)}>{t.undo}</button>}
    {plan && pair && !stale && <>
      <ol style={{paddingInlineStart:'1.5rem'}}>{plan.segments.map((s,i) => {
        const row = rows[i]
        const original = pick(s.cue)
        const without = rows.filter((_,n) => i !== n)
        const move = (offset: number) => {
          const next = [...without]
          next.splice(i+offset,0,row)
          change(next,i+offset)
        }
        const replace = (edge: 'start'|'end',value: string) => change(rows.map(r => r === row ? { ...row,[edge]:value } : r),i)
        return <li key={row.id} tabIndex={-1} aria-label={String(i+1)+' '+s.cue.text} style={{marginBlock:'0.6rem'}}>
          <b>{s.cue.text}</b> · {t.original} {row.original}
          <div>{t.time} {span(s.start,s.end)} · {t.length} {fmt(subtract(s.end,s.start))}</div>
          <div>{t.source} · {pair.picture.clipId} / {pair.voice.clipId} · {span(sourceTimeAt(pair.picture,s.cue.from),sourceTimeAt(pair.picture,s.cue.until))} → {span(s.source,s.until)}</div>
          <div>{t.output} {span(s.at,s.next)}</div>
          <fieldset disabled={busy || uncertain || blocked} style={{minWidth:0,padding:4}}>
            {(['start','end'] as const).map(edge => {
              const label = edge === 'start' ? t.in : t.out
              return <div key={edge}>{label} {row[edge]} {[-1,1].map(step =>
                <button type="button" key={step} aria-label={label+' '+step+' '+t.frame}
                  onClick={() => replace(edge,fmt(add(s[edge],rational(BigInt(step),BigInt(fps)))))}>{step < 0 ? '−1' : '+1'} {t.frame}</button>)}
                <button type="button" disabled={sameBoundary(row[edge],original[edge])} onClick={() => replace(edge,original[edge])}>{t.reset} {label}</button>
              </div>
            })}
            <button type="button" disabled={!i} onClick={() => move(-1)}>{t.up}</button>
            <button type="button" disabled={i+1===rows.length} onClick={() => move(1)}>{t.down}</button>
            <button type="button" onClick={() => { if (change(without,i)) setRemoved({ row,index:i }) }}>{t.remove}</button>
            <button type="button" onClick={() => void player.listen([s])}>{t.listen}</button>
          </fieldset>
        </li>
      })}</ol>
      {!!rows.length && <>
        <strong>{t.total} {fmt(plan.total)} s</strong> · {t.voice}
        <div><button type="button" disabled={busy || uncertain || blocked} onClick={() => void player.listen(plan.segments)}>{t.play}</button>
          {player.controls}</div>
        <p>{t.impact} {fmt(timelineDuration(timeline))} → {fmt(timelineDuration(timeline))} s</p>
        <p>{t.refusal}</p>
      </>}
      {(!!rows.length || dirty) && <button type="button" disabled={!dirty || busy || uncertain || blocked}
        onClick={() => void persist(false)}>{t.save}</button>}
    </>}
  </section>
}
