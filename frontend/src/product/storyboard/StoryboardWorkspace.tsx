import { useEffect, useMemo, useRef, useState } from 'react'
import { useRouter } from '@tanstack/react-router'
import { useProjectContext } from '../../foundation/projectContext'
import { ProjectFrame } from '../../surfaces/FoundationPages'
import { FormalRenderAPI } from '../../api/formal-render'
import { assetGateway } from '../../api/app/asset.gateway'
import { storyboardLibrary, type BoardDraft, type BoardVersion, type BoardSummary, type ResolvedShot } from '../../api/storyboards'
import { projectId } from '../timeline/types'
import type { AssetSourcePin } from '../timeline/gateways'
import { BoardPreview } from './BoardPreview'
import { BoardAuthoring } from './BoardAuthoring'
import { reconcileBoard } from './reconcile'
import { AssemblyPanel, message } from './AssemblyPanel'
import { UseInspector } from './UseInspector'
import './storyboard.css'

const empty:BoardDraft={title:'',script:'',scenes:[],environments:[],shots:[],candidates:[],cards:[]}
export function StoryboardPage() {
  return <ProjectFrame surfaceId={location.pathname.endsWith('/script')?'screenplay':'storyboard'}><ScopedBoard/></ProjectFrame>
}
function ScopedBoard() {
  const context=useProjectContext()
  if(context.status!=='RESOLVED'||!context.tenantId)return <p>Waiting for authenticated project access.</p>
  return <Workspace key={context.tenantId+'/'+context.projectId} tenant={context.tenantId} project={context.projectId}
    editURL={'/w/'+encodeURIComponent(context.workspaceId)+'/projects/'+encodeURIComponent(context.projectId)+'/edit'}/>
}
function Workspace({tenant,project,editURL}:{tenant:string;project:string;editURL:string}) {
  const boards=useMemo(()=>storyboardLibrary(tenant,project),[tenant,project])
  const [base,setBase]=useState<BoardVersion>();const [draft,setDraft]=useState<BoardDraft>(empty)
  const [rows,setRows]=useState<BoardSummary[]>([]),[assets,setAssets]=useState<readonly AssetSourcePin[]>([])
  const [shots,setShots]=useState<ResolvedShot[]>([]),[winner,setWinner]=useState<BoardVersion>()
  const [choices,setChoices]=useState<Record<string,'local'|'latest'>>({})
  const [busy,working]=useState(true),[notice,say]=useState(''),[mediaNotice,sayMedia]=useState('')
  const [target,setTarget]=useState<import('../../api/storyboards').BoardUse>()
  const [origin,showOrigin]=useState<{old:ResolvedShot;current?:ResolvedShot}>()
  const epoch=useRef(0);const router=useRouter()
  const dirty=JSON.stringify(draft)!==JSON.stringify(base?.draft??empty)
  const current=rows.find(r=>r.boardId===base?.boardId)
  const historical=!!base&&!!current&&current.currentVersion!==base.version
  const merging=winner&&base?reconcileBoard(base.draft,draft,winner.draft,choices):undefined
  function adopt(v?:BoardVersion){setBase(v);setDraft(v?.draft??empty);setWinner(undefined);setChoices({});setShots([]);showOrigin(undefined);setTarget(undefined)}
  async function read(id:string,version:number,visit:number){
    const b=await boards.read(id,version)
    const s=await Promise.all(b.draft.shots.map(v=>boards.shot(id,version,v.shotId)))
    if(visit===epoch.current){adopt(b);setShots(s)}
  }
  useEffect(()=>{
    const visit=++epoch.current;const controller=new AbortController()
    void boards.list().then(async list=>{
      if(visit!==epoch.current)return
      setRows(list)
      const link=new URLSearchParams(location.hash.slice(1)),selected=list.find(r=>r.boardId===link.get('board'))??list.find(r=>!r.archived)??list[0]
      if(selected){
        const version=link.get('board')===selected.boardId&&link.has('version')?Number(link.get('version')):selected.currentVersion
        await read(selected.boardId,version,visit)
        if(visit===epoch.current && link.get('shot') && link.get('board')===selected.boardId)
          await compare(selected.boardId,version,link.get('shot')!,selected.currentVersion,visit)
      }
    }).catch(e=>{if(visit===epoch.current)say(message(e))}).finally(()=>{if(visit===epoch.current)working(false)})
    void assetGateway.listSourcePins(tenant,projectId(project),controller.signal).then(r=>{
      if(!controller.signal.aborted){if(r.ok)setAssets(r.value);else sayMedia(r.message)}
    })
    return ()=>{epoch.current++;controller.abort()}
  },[boards,project,tenant])
  useEffect(()=>{
    if(!dirty)return
    return router.history.block({enableBeforeUnload:true,blockerFn:()=>{say('Save or discard local changes before leaving.');return true}})
  },[dirty,router])
  async function perform(action:(visit:number)=>Promise<void>){
    if(busy)return
    const visit=++epoch.current;working(true);say('')
    try{await action(visit)}catch(e){if(visit===epoch.current)say(message(e))}finally{if(visit===epoch.current)working(false)}
  }
  async function compare(id:string,version:number,shot:string,latest:number,visit:number){
    const old=await boards.shot(id,version,shot)
    const now=await boards.read(id,latest)
    const current=now.draft.shots.some(s=>s.shotId===shot)?await boards.shot(id,latest,shot):undefined
    if(visit===epoch.current)showOrigin({old,current})
  }
  async function save(visit:number){
    try {
      const v=await boards.save(draft,base)
      if(visit!==epoch.current)return
      adopt(v);setRows(await boards.list());await read(v.boardId,v.version,visit);say('Saved board version '+v.version)
    } catch(e) {
      if((e as {response?:{status:number}}).response?.status===409&&base) {
        const list=await boards.list(),head=list.find(r=>r.boardId===base.boardId)
        if(head&&visit===epoch.current){setRows(list);setWinner(await boards.read(base.boardId,head.currentVersion));setChoices({})}
      }
      throw e
    }
  }
  return <main className="storyboard-workspace"><header><h1>Script &amp; storyboard</h1>
    <label>Project boards <select disabled={busy||dirty} value={base?.boardId??''} onChange={e=>{const r=rows.find(v=>v.boardId===e.target.value);if(r)void perform(v=>read(r.boardId,r.currentVersion,v))}}>
      <option value="">New board</option>{rows.map(r=><option key={r.boardId} value={r.boardId}>{r.title||'Untitled'} · v{r.currentVersion}{r.archived?' · archived':''}</option>)}</select></label>
    <button disabled={dirty||busy} onClick={()=>{adopt();say('')}}>New board</button>
    {base&&current&&<label>Saved version <select value={base.version} disabled={busy||dirty} onChange={e=>void perform(v=>read(base.boardId,Number(e.target.value),v))}>
      {Array.from({length:current.currentVersion},(_,i)=>current.currentVersion-i).map(n=><option value={n} key={n}>v{n}</option>)}</select></label>}
    <button disabled={busy||historical||current?.archived||!!winner||!!base&&!dirty} onClick={()=>void perform(save)}>Save board</button>
    {dirty&&<button disabled={busy} onClick={()=>{setDraft(base?.draft??empty);setWinner(undefined);say('Local changes discarded')}}>Discard local changes</button>}
    {base&&!current?.archived&&!historical&&<details><summary>Archive board</summary><button disabled={busy||dirty} onClick={()=>void perform(async()=>{
      await boards.archive(base);setRows(await boards.list());say('Archived. Earlier versions remain readable.')})}>Confirm archive</button></details>}
    </header>
    {notice&&<p role="status">{notice}</p>}
    {winner&&merging&&<section><h2>Competing save</h2><p>Your local draft is retained. The current version is {winner.version}.</p>
      {merging.conflicts.map(k=><label key={k}>{k}<select value={choices[k]??''} onChange={e=>setChoices({...choices,[k]:e.target.value as 'local'|'latest'})}>
        <option value="">Choose value</option><option value="local">Keep mine</option><option value="latest">Keep current</option></select></label>)}
      <button disabled={busy} onClick={()=>void perform(v=>read(winner.boardId,winner.version,v))}>Discard and reload current</button>
      <button disabled={busy||current?.archived||merging.conflicts.some(k=>!choices[k])} onClick={()=>void perform(async v=>{const d=merging.draft;await read(winner.boardId,winner.version,v);if(v===epoch.current)setDraft(d)})}>Reapply to current draft</button></section>}
    <fieldset disabled={busy||historical||current?.archived||!!winner}>
      <label>Upload project reference or footage <input type="file" accept="image/jpeg,video/*" onChange={e=>{const file=e.target.files?.[0];if(!file)return
        void perform(async()=>{const r=await assetGateway.uploadSource(tenant,projectId(project),file,crypto.randomUUID());if(!r.ok)throw Error(r.message)
          setAssets(a=>[...a.filter(v=>v.artifactId!==r.value.artifactId),r.value]);sayMedia('Uploaded '+r.value.name)})}}/></label>
      {mediaNotice&&<p role="status">{mediaNotice}</p>}
      <BoardAuthoring draft={draft} set={setDraft} assets={assets} resolved={shots} tenant={tenant} project={project}/>
    </fieldset>
    <BoardPreview draft={draft} tenant={tenant} project={project}/>
    {base&&!dirty&&!current?.archived&&<AssemblyPanel key={base.boardId+'/'+base.version} board={base} fromImpact={target} historical={historical} shots={shots} assets={assets} tenant={tenant} project={project} editURL={editURL}
      onOrigin={u=>void perform(async visit=>{const list=await boards.list(),row=list.find(b=>b.boardId===u.board.boardId);if(row)await compare(row.boardId,u.board.version,u.shotId,row.currentVersion,visit)})}/>}
    <UseInspector tenant={tenant} project={project} onSelect={u=>{
      if(dirty){say('Save or discard local changes before reviewing another placement.');return}
      void perform(async visit=>{
        const h=await FormalRenderAPI.head(project)
        if(h.revisionId!==u.revisionId)throw Error('This placement is historical. Inspect current HEAD before selecting it for replacement.')
        const summary=(await boards.list()).find(b=>b.boardId===u.board.boardId)
        if(!summary||summary.archived)throw Error('The planning source is unavailable for new adoption')
        await read(summary.boardId,summary.currentVersion,visit)
        if(visit===epoch.current){setTarget(u);document.getElementById('board-adoption')?.scrollIntoView()}
      })
    }} boardURL={editURL.replace(/edit$/,"storyboard")} onOrigin={u=>void perform(async v=>{const row=(await boards.list()).find(b=>b.boardId===u.board.boardId);if(row)await compare(row.boardId,u.board.version,u.shotId,row.currentVersion,v)})}/>
    {origin&&<section><h2>Placement origin and current intent</h2><p>Adopted v{origin.old.boardVersion} · {origin.old.intentVersion}</p>
      <p>{origin.current?'Current v'+origin.current.boardVersion+' · '+origin.current.intentVersion:'Shot removed from current draft'}</p>
      <details open><summary>Compare intent and panels</summary><pre>{JSON.stringify(origin,null,2)}</pre></details></section>}
  </main>
}
