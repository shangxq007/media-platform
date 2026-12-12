import { useEffect,useMemo,useState } from 'react'
import { storyboardLibrary,type BoardAdoption,type ResolvedShot } from '../../api/storyboards'
import { message } from './AssemblyPanel'

export function ProposalSelection({tenant,project,value,change}:{tenant:string;project:string;value:BoardAdoption;change:(next:BoardAdoption)=>void}) {
  const api=useMemo(()=>storyboardLibrary(tenant,project),[tenant,project])
  const [shots,setShots]=useState<ResolvedShot[]>([]),[notice,say]=useState('')
  const pin=value.board
  useEffect(()=>{let active=true;setShots([]);say('')
    void api.read(pin.boardId,pin.version).then(async board=>{
      if(board.contentDigest!==pin.contentDigest)throw Error('Board digest differs from the proposal')
      const all=await Promise.all(board.draft.shots.map(s=>api.shot(board.boardId,board.version,s.shotId)))
      if(active)setShots(all)
    }).catch(e=>{if(active)say(message(e))});return ()=>{active=false}
  },[api,pin.boardId,pin.version,pin.contentDigest])
  function patch(i:number,delta:Partial<BoardAdoption['selections'][number]>) {
    change({...value,selections:value.selections.map((v,j)=>j===i?{...v,...delta}:v)})
  }
  return <section aria-label="Storyboard selection"><h3>Storyboard selection</h3>
    <p>Board v{pin.version} · {pin.mode} · {value.selections.length} selections · {value.omitted.length} omissions</p>
    <ol>{value.selections.map((c,i)=>{
      const shot=shots.find(s=>s.occurrences.some(o=>o.id===c.occurrenceId))
      const candidates=shot?.candidates.filter(v=>!v.occurrenceId||v.occurrenceId===c.occurrenceId)??[]
      return <li key={c.occurrenceId+'/'+(c.replace?.clipId??'')}><p>{c.occurrenceId} · {c.replace?'Replace '+c.replace.clipId:'Add on '+value.trackId} · {c.audioStreamId??'picture only'}</p>
        <label>Reviewed candidate {i+1} <select disabled={!shot} value={c.candidateId} onChange={e=>{const alt=candidates.find(v=>v.id===e.target.value);if(alt)patch(i,{candidateId:alt.id,candidateVersion:alt.version})}}>
          {candidates.map(a=><option key={a.id} value={a.id}>{a.source.artifactId} · [{a.usable.start}, {a.usable.end}) · {a.version.slice(0,10)}</option>)}</select></label>
        <label>Trim in {i+1} <input value={c.trim.start} onChange={e=>patch(i,{trim:{...c.trim,start:e.target.value}})}/></label>
        <label>Exclusive trim end {i+1} <input value={c.trim.end} onChange={e=>patch(i,{trim:{...c.trim,end:e.target.value}})}/></label>
      </li>})}</ol>
    {value.omitted.length>0&&<details><summary>Omitted occurrences and their planned time</summary><ul>{value.omitted.map(id=><li key={id}>{id} · {shots.flatMap(s=>s.occurrences).find(v=>v.id===id)?.plannedDuration??'unknown duration'}</li>)}</ul></details>}
    {notice&&<p role="status">{notice}</p>}
  </section>
}
