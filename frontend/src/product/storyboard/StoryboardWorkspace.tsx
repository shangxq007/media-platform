import { RevisionPanel } from '../RevisionPanel'
import { useEffect, useMemo, useRef, useState } from 'react'
import { z } from 'zod'
import { useRouter } from '@tanstack/react-router'
import { useProjectContext } from '../../foundation/projectContext'
import { ProjectFrame } from '../../surfaces/FoundationPages'
import { FormalRenderAPI } from '../../api/formal-render'
import { assetGateway } from '../../api/app/asset.gateway'
import { storyboardLibrary, type BoardDraft, type BoardVersion, type BoardSummary, type ResolvedShot, type PlacementOrigin } from '../../api/storyboards'
import { projectId } from '../timeline/types'
import type { AssetSourcePin } from '../timeline/gateways'
import { SourceInterestPanel } from './SourceInterestPanel'
import { BoardPreview } from './BoardPreview'
import { BoardAuthoring } from './BoardAuthoring'
import { reconcileBoard } from './reconcile'
import { AssemblyPanel, message } from './AssemblyPanel'
import { UseInspector } from './UseInspector'
import './storyboard.css'

const empty:BoardDraft={title:'',script:'',scenes:[],environments:[],shots:[],candidates:[],cards:[]}
const storedDraft=z.object({boardId:z.string().nullable(),baseVersion:z.number().int().nonnegative(),baseDigest:z.string().nullable(),draft:z.any()})
const draftKey=(tenant:string,project:string,boardId:string|null)=>'media-platform:storyboard:v2:'+tenant+':'+project+':'+(boardId??'new')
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
  const [base,setBase]=useState<BoardVersion>();const [draft,setDraftValue]=useState<BoardDraft>(empty)
  const baseRef=useRef<BoardVersion|undefined>(undefined)
  const [rows,setRows]=useState<BoardSummary[]>([]),[assets,setAssets]=useState<readonly AssetSourcePin[]>([])
  const [shots,setShots]=useState<ResolvedShot[]>([]),[winner,setWinner]=useState<BoardVersion>()
  const [choices,setChoices]=useState<Record<string,'local'|'latest'>>({})
  const [busy,working]=useState(true),[notice,say]=useState(''),[mediaNotice,sayMedia]=useState('')
  const [target,setTarget]=useState<import('../../api/storyboards').BoardUse>()
  const [origin,showOrigin]=useState<{old:ResolvedShot;current?:ResolvedShot;placement?:PlacementOrigin}>()
  const selecting=useRef(false);const comparison=useRef(0);const epoch=useRef(0);const router=useRouter()
  const [cameraProtected,protectCamera]=useState(false)
  const dirty=JSON.stringify(draft)!==JSON.stringify(base?.draft??empty)
  const current=rows.find(r=>r.boardId===base?.boardId)
  const historical=!!base&&!!current&&current.currentVersion!==base.version
  const merging=winner&&base?reconcileBoard(base.draft,draft,winner.draft,choices):undefined
  function clearComparison(){comparison.current++;showOrigin(undefined)}
  function cancelSelection(){
    clearComparison()
    if(selecting.current){selecting.current=false;epoch.current++;working(false)}
  }
  function adopt(v?:BoardVersion){clearComparison();baseRef.current=v;setBase(v);setDraftValue(v?.draft??empty);setWinner(undefined);setChoices({});setShots([]);setTarget(undefined)}
  function setDraft(value:BoardDraft){
    setDraftValue(value)
    const savedBase=baseRef.current,key=draftKey(tenant,project,savedBase?.boardId??null)
    try{
      if(JSON.stringify(value)!==JSON.stringify(savedBase?.draft??empty))localStorage.setItem(key,JSON.stringify({
        boardId:savedBase?.boardId??null,baseVersion:savedBase?.version??0,baseDigest:savedBase?.contentDigest??null,draft:value}))
      else localStorage.removeItem(key)
    }catch{/* Keep the in-memory draft when browser storage is unavailable. */}
  }
  async function read(id:string,version:number,visit:number,headVersion=version,recoverDraft=true){
    const b=await boards.read(id,version)
    try{
      const raw=recoverDraft && localStorage.getItem(draftKey(tenant,project,id))
      if(raw){
        const saved=storedDraft.parse(JSON.parse(raw))
        const recovered=saved.baseVersion===version?b:await boards.read(id,saved.baseVersion)
        if(saved.boardId===id&&saved.baseDigest===recovered.contentDigest&&saved.baseVersion>0&&saved.baseVersion<=headVersion&&
           recovered.draft&&Array.isArray(recovered.draft.cards)){
          const current=saved.baseVersion<headVersion?await boards.read(id,headVersion):undefined
          const resolved=await Promise.all(recovered.draft.shots.map(v=>boards.shot(id,recovered.version,v.shotId)))
          if(visit===epoch.current){clearComparison();baseRef.current=recovered;setBase(recovered);setDraftValue(saved.draft as BoardDraft)
            setShots(resolved);setWinner(current);setChoices({});setTarget(undefined)
            say(current?'Recovered your local draft from board v'+recovered.version+'. The board advanced to v'+current.version+'; review and reapply it.':
              'Recovered your local draft from board v'+recovered.version+'.')}
          return recovered
        }
      }
    }catch{say('A saved local draft could not be matched to its base version. It remains in this browser for recovery.')}
    const s=await Promise.all(b.draft.shots.map(v=>boards.shot(id,version,v.shotId)))
    if(visit===epoch.current){
      adopt(b)
      setShots(s)
      if(!recoverDraft){
        try { localStorage.removeItem(draftKey(tenant,project,id)) }
        catch { say('The board was reloaded but the local draft could not be cleared.') }
      }
    }
    return b
  }
  useEffect(()=>{
    const visit=++epoch.current;const controller=new AbortController()
    void boards.list().then(async list=>{
      if(visit!==epoch.current)return
      setRows(list)
      const link=new URLSearchParams(location.hash.slice(1)),selected=list.find(r=>r.boardId===link.get('board'))??list.find(r=>!r.archived)??list[0]
      if(selected){
        const version=link.get('board')===selected.boardId&&link.has('version')?Number(link.get('version')):selected.currentVersion
        await read(selected.boardId,version,visit,selected.currentVersion)
        const shotId=link.get('shot')
        if(visit===epoch.current && shotId && link.get('board')===selected.boardId){
          const revision=link.get('revision'),clip=link.get('clip')
          if(revision&&clip){
            const trace=await boards.trace(revision)
            const row=trace.pictures.find(p=>p.clipId===clip),u=row?.adoption
            if(!u||!row?.impact||u.board.boardId!==selected.boardId||u.board.version!==version||u.shotId!==shotId)
              throw Error('This placement does not match the originating shot link.')
            if(visit===epoch.current)await comparePlacement({adoption:u,impact:row.impact})
          }else{
            const old=await boards.shot(selected.boardId,version,shotId)
            const head=await boards.read(selected.boardId,selected.currentVersion)
            const current=head.draft.shots.some(s=>s.shotId===shotId)?await boards.shot(head.boardId,head.version,shotId):undefined
            if(visit===epoch.current)showOrigin({old,current})
          }
        }
      }else{
        try{const raw=localStorage.getItem(draftKey(tenant,project,null));if(raw){const saved=storedDraft.parse(JSON.parse(raw))
          if(saved.boardId===null&&saved.baseVersion===0){baseRef.current=undefined;setBase(undefined);setDraftValue(saved.draft as BoardDraft);say('Recovered an unsaved storyboard draft.')}}}catch{/* Invalid recovery data stays untouched. */}
      }
    }).catch(e=>{if(visit===epoch.current)say(message(e))}).finally(()=>{if(visit===epoch.current)working(false)})
    void assetGateway.listSourcePins(tenant,projectId(project),controller.signal).then(r=>{
      if(!controller.signal.aborted){if(r.ok)setAssets(r.value);else sayMedia(r.message)}
    })
    return ()=>{epoch.current++;controller.abort()}
  },[boards,project,tenant])
  useEffect(()=>{
    if(!dirty&&!cameraProtected)return
    return router.history.block({enableBeforeUnload:true,blockerFn:()=>{say('Save or discard local changes before leaving.');return true}})
  },[dirty,cameraProtected,router])
  async function perform(action:(visit:number)=>Promise<unknown>){
    if(busy)return
    clearComparison();const visit=++epoch.current;working(true);say('')
    try{await action(visit)}catch(e){if(visit===epoch.current)say(message(e))}finally{if(visit===epoch.current)working(false)}
  }
  async function comparePlacement(placement:PlacementOrigin){
    cancelSelection()
    const request=comparison.current,visit=epoch.current
    const {adoption:u,impact:i}=placement
    try{
      const [old,current]=await Promise.all([
        boards.shot(u.board.boardId,u.board.version,u.shotId),
        i.currentShotId?boards.shot(u.board.boardId,i.currentBoardVersion,i.currentShotId):undefined
      ])
      if(old.boardDigest!==u.board.contentDigest||old.intentVersion!==u.intentVersion||
         (current&&(current.boardDigest!==i.currentBoardDigest||current.intentVersion!==i.currentIntentVersion)))
        throw Error('The shot versions do not match the inspected placement. Inspect the revision again.')
      if(request===comparison.current&&visit===epoch.current)showOrigin({placement,old,current})
    }catch(e){if(request===comparison.current&&visit===epoch.current)say(message(e))}
  }
  async function save(visit:number){
    try {
      const v=await boards.save(draft,base)
      if(visit!==epoch.current)return
      try{localStorage.removeItem(draftKey(tenant,project,base?.boardId??null))}catch{/* The server save remains authoritative. */}
      adopt(v);setRows(await boards.list());await read(v.boardId,v.version,visit,v.version);say('Saved board version '+v.version)
    } catch(e) {
      if((e as {response?:{status:number}}).response?.status===409&&base) {
        const list=await boards.list(),head=list.find(r=>r.boardId===base.boardId)
        if(head&&visit===epoch.current){setRows(list);setWinner(await boards.read(base.boardId,head.currentVersion));setChoices({})}
      }
      throw e
    }
  }
  return <main className="storyboard-workspace"><header><h1>Script &amp; storyboard</h1>
    <label>Project boards <select disabled={busy||dirty||cameraProtected} value={base?.boardId??''} onChange={e=>{const r=rows.find(v=>v.boardId===e.target.value);if(r)void perform(v=>read(r.boardId,r.currentVersion,v,r.currentVersion))}}>
      <option value="">New board</option>{rows.map(r=><option key={r.boardId} value={r.boardId}>{r.title||'Untitled'} · v{r.currentVersion}{r.archived?' · archived':''}</option>)}</select></label>
    <button disabled={dirty||busy||cameraProtected} onClick={()=>{adopt();say('')}}>New board</button>
    {base&&current&&<label>Saved version <select value={base.version} disabled={busy||dirty||cameraProtected} onChange={e=>void perform(v=>read(base.boardId,Number(e.target.value),v,current.currentVersion))}>
      {Array.from({length:current.currentVersion},(_,i)=>current.currentVersion-i).map(n=><option value={n} key={n}>v{n}</option>)}</select></label>}
    <button disabled={busy||cameraProtected||historical||current?.archived||!!winner||!!base&&!dirty} onClick={()=>void perform(save)}>Save board</button>
    {dirty&&<button disabled={busy||cameraProtected} onClick={()=>{setDraft(base?.draft??empty);setWinner(undefined);say('Local changes discarded')}}>Discard local changes</button>}
    {base&&!current?.archived&&!historical&&<details><summary>Archive board</summary><button disabled={busy||dirty||cameraProtected} onClick={()=>void perform(async()=>{
      await boards.archive(base);setRows(await boards.list());say('Archived. Earlier versions remain readable.')})}>Confirm archive</button></details>}
    </header>
    {base && <RevisionPanel tenant={tenant} project={project} disabled={dirty||busy||cameraProtected} target={{domain:"BOARD",id:base.boardId}}/>}
    <SourceInterestPanel tenant={tenant} project={project} assets={assets}
      targets={shots.map(s=>({shotId:s.shotId,label:s.intent.subject||s.shotId,occurrences:s.occurrences.map((c,i)=>({id:c.id,label:'Occurrence '+(i+1)+' '+(c.notes||'')}))}))}
      promote={!historical && !current?.archived && !busy && !cameraProtected && !dirty
        ? (m,shotId,occurrenceId)=>{
          const targetShot=shots.find(s=>s.shotId===shotId)
          if(!targetShot || !targetShot.occurrences.some(c=>c.id===occurrenceId))return
          setDraft({...draft,candidates:[...draft.candidates,{id:crypto.randomUUID(),shotId,
            intentVersion:targetShot.intentVersion,source:m.mark.source,usable:{start:m.mark.start,end:m.mark.end},label:m.mark.label,
            sourceMark:m.pin,occurrenceId}]})
        } : undefined}/>
    {notice&&<p role="status">{notice}</p>}
    {winner&&merging&&<section><h2>Competing save</h2><p>Your local draft is retained. The current version is {winner.version}.</p>
      {merging.conflicts.map(k=><label key={k}>{k}<select value={choices[k]??''} onChange={e=>setChoices({...choices,[k]:e.target.value as 'local'|'latest'})}>
        <option value="">Choose value</option><option value="local">Keep mine</option><option value="latest">Keep current</option></select></label>)}
      <button disabled={busy} onClick={()=>void perform(v=>{return read(winner.boardId,winner.version,v,winner.version,false)})}>Discard and reload current</button>
      <button disabled={busy||current?.archived||merging.conflicts.some(k=>!choices[k])} onClick={()=>void perform(async v=>{const d=merging.draft;await read(winner.boardId,winner.version,v,winner.version,false);if(v===epoch.current)setDraft(d)})}>Reapply to current draft</button></section>}
    <fieldset disabled={busy||historical||current?.archived||!!winner}>
      <label>Upload project reference or footage <input type="file" accept="image/jpeg,video/*" onChange={e=>{const file=e.target.files?.[0];if(!file)return
        void perform(async()=>{const r=await assetGateway.uploadSource(tenant,projectId(project),file,crypto.randomUUID());if(!r.ok)throw Error(r.message)
          setAssets(a=>[...a.filter(v=>v.artifactId!==r.value.artifactId),r.value]);sayMedia('Uploaded '+r.value.name)})}}/></label>
      {mediaNotice&&<p role="status">{mediaNotice}</p>}
      <BoardAuthoring key={base?.boardId} cameraProtected={cameraProtected} protectCamera={protectCamera} draft={draft} set={setDraft} assets={assets} resolved={shots} tenant={tenant} project={project}/>
    </fieldset>
    <BoardPreview draft={draft} tenant={tenant} project={project}/>
    {base&&!dirty&&!busy&&!current?.archived&&<AssemblyPanel key={base.boardId+'/'+base.version} board={base} fromImpact={target} historical={historical} shots={shots} assets={assets} tenant={tenant} project={project} editURL={editURL}
      onOrigin={p=>void comparePlacement(p)}/>}
    <UseInspector tenant={tenant} project={project} onChange={cancelSelection} onSelect={({adoption:u,impact:i})=>{
      if(cameraProtected){say('Save or discard camera edits before switching boards.');return}
      if(dirty){say('Save or discard local changes before reviewing another placement.');return}
      if(busy&&!selecting.current)return
      cancelSelection()
      selecting.current=true
      const visit=++epoch.current
      working(true);say('')
      void (async()=>{
        setTarget(undefined)
        const [h,list]=await Promise.all([FormalRenderAPI.head(project),boards.list()])
        if(h.revisionId!==u.revisionId)throw Error('This placement is historical. Inspect current HEAD before selecting it for replacement.')
        const summary=list.find(b=>b.boardId===u.board.boardId)
        if(!summary||summary.archived)throw Error('The planning source is unavailable for new adoption')
        if(summary.currentVersion!==i.currentBoardVersion)throw Error('The board advanced. Inspect current HEAD again to review its candidates.')
        const version=await read(summary.boardId,i.currentBoardVersion,visit)
        if(visit!==epoch.current)return
        if(version.contentDigest!==i.currentBoardDigest)throw Error('The inspected board digest differs. Inspect current HEAD again.')
        setTarget(u)
      })().catch(e=>{if(visit===epoch.current)say(message(e))}).finally(()=>{
        if(visit===epoch.current){selecting.current=false;working(false)}
      })
    }} boardURL={editURL.replace(/edit$/,"storyboard")} onOrigin={p=>void comparePlacement(p)}/>
    {origin&&<section><h2>{origin.placement?'Placement origin and current intent':'Historical shot intent'}</h2>
      {!origin.placement&&<p>Same shot in the current board · {origin.current?.intentVersion??'removed'}</p>}
      <p>Saved board v{origin.old.boardVersion} · {origin.old.shotId} · {origin.old.intentVersion}</p>
      {origin.placement&&<><p>Occurrence {origin.placement.adoption.occurrenceId} at board v{origin.placement.impact.currentBoardVersion} · {origin.placement.impact.currentBinding}
        {origin.current&&' · '+origin.current.shotId+' · '+origin.current.intentVersion}</p>
        <p>Historically adopted shot {origin.old.shotId} at that board version · {origin.placement.impact.latestAdoptedShotVersion??'removed'}</p></>}
      <details open><summary>Compare intent and panels</summary><pre>{JSON.stringify(origin,null,2)}</pre></details></section>}
  </main>
}
