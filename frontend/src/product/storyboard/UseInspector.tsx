import { useEffect, useMemo, useRef, useState } from 'react'
import { storyboardLibrary, type PlacementOrigin, type Trace } from '../../api/storyboards'
import { FormalRenderAPI } from '../../api/formal-render'
import { proposalLibrary } from '../../api/creative-proposals'
import { message } from './AssemblyPanel'

export function UseInspector({tenant,project,revision,clipId,boardURL,onOrigin,onSelect,onChange}:{tenant:string;project:string;revision?:string;clipId?:string;boardURL:string;onOrigin?:(u:PlacementOrigin)=>void;onSelect?:(u:PlacementOrigin)=>void;onChange?:()=>void}) {
  const api=useMemo(()=>storyboardLibrary(tenant,project),[tenant,project])
  const [request,setRequest]=useState(revision??''),[revisionInput,setRevisionInput]=useState(revision??'')
  const [filter,setFilter]=useState(''),[generation,refresh]=useState(0)
  const [result,setResult]=useState<Trace>(),[notice,say]=useState(''),[receipt,setReceipt]=useState<unknown>()
  const serial=useRef(0),receiptSerial=useRef(0)
  useEffect(()=>{setRequest(revision??'');setRevisionInput(revision??'')},[revision])
  useEffect(()=>{
    const visit=++serial.current;setResult(undefined);setReceipt(undefined);say('')
    void (async()=>{const r=request||(await FormalRenderAPI.head(project)).revisionId
      const trace=await api.trace(r)
      if(visit===serial.current&&trace.revisionId===r&&trace.projectId===project){setResult(trace);setRevisionInput(r)}
    })().catch(e=>{if(visit===serial.current)say(message(e))})
    return ()=>{serial.current++}
  },[api,request,project,generation,clipId])
  const rows=result?.pictures.filter(p=>(!clipId||p.clipId===clipId)&&(!filter||[p.clipId,p.artifactId,p.streamId,p.sourceDigest,p.impact?.currentShotId,p.impact?.currentIntentVersion,p.adoption?.shotId,p.adoption?.intentVersion,p.adoption?.occurrenceId,p.adoption?.candidateVersion].includes(filter)))??[]
  return <section aria-label="Placement provenance"><h3>Placement provenance</h3>
    {!revision&&<><label>Timeline revision <input value={revisionInput} onChange={e=>{onChange?.();serial.current++;receiptSerial.current++;setResult(undefined);setReceipt(undefined);setRevisionInput(e.target.value)}}/></label>
      <button onClick={()=>{onChange?.();setRequest(revisionInput);refresh(generation+1)}}>Inspect revision</button><button onClick={()=>{onChange?.();setRequest('');refresh(generation+1)}}>Inspect current HEAD</button></>}
    {!clipId&&<label>Filter by exact shot, intent version, occurrence, candidate version, asset, digest, stream or placement <input value={filter} onChange={e=>{onChange?.();receiptSerial.current++;setReceipt(undefined);setFilter(e.target.value)}}/></label>}
    {result&&<p>Revision {result.revisionId} · {rows.length} matching picture placements</p>}
    {rows.map(p=>{const u=p.adoption;const i=p.impact;return <article key={p.clipId}>
      {!clipId&&result&&<a href={boardURL.replace(/storyboard$/,'edit')+'#'+new URLSearchParams({revision:result.revisionId,clip:p.clipId})}>Locate placement in editor</a>}
      <strong>{p.trackId} / {p.clipId}</strong> · {p.lineage}<p>{p.artifactId} · {p.streamId} · source [{p.sourceRange.start}, {p.sourceRange.end}) → placement [{p.placement.start}, {p.placement.end})</p>
      {p.laterAssociations.map(a=><p key={a.boardId+a.candidateId}>Manually associated later · <a href={boardURL+'#'+new URLSearchParams({board:a.boardId,version:String(a.boardVersion),shot:a.shotId})}>Open planning association</a></p>)}
      {u&&<><p>{u.status} · adopted board v{u.board.version} · intent {u.intentVersion} · current v{i?.currentBoardVersion}</p>
        <a href={boardURL+'#'+new URLSearchParams({board:u.board.boardId,version:String(u.board.version),shot:u.shotId,revision:u.revisionId,clip:u.clipId})}>Open exact originating shot</a>
        {i&&<p>Occurrence {u.occurrenceId} · {i.currentBinding} {i.currentShotId} {i.currentIntentVersion}</p>}
        {onOrigin&&i&&<button onClick={()=>onOrigin({adoption:u,impact:i})}>Compare adopted and current</button>}
        {onSelect&&i&&<button disabled={i.currentBinding!=='BOUND'} onClick={()=>onSelect({adoption:u,impact:i})}>Review replacement for this placement</button>}
        <p>{i?.changes.join(' · ')||'No relevant planning change'} · {i?.additionalCandidates.length??0} newly arrived candidates · {i?.availableCandidates.filter(c=>c.change==='NEWLY_RELEVANT').length??0} previously recorded candidates now relevant · {i?.review} · media {i?.mediaFeasibility}</p>
        <button onClick={()=>{const visit=serial.current,lookup=++receiptSerial.current;void proposalLibrary(tenant,project).outcome(u.proposalId).then(v=>{if(visit===serial.current&&lookup===receiptSerial.current)setReceipt(v)}).catch(e=>say(message(e)))}}>Original adoption receipt</button></>}
      <details><summary>Exact source, time mapping and dependencies</summary><pre>{JSON.stringify(p,null,2)}</pre></details>
    </article>})}
    {receipt!==undefined&&<pre>{JSON.stringify(receipt,null,2)}</pre>}{notice&&<p role="status">{notice}</p>}
  </section>
}
