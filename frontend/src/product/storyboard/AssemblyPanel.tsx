import { useEffect, useMemo, useRef, useState } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { proposalLibrary, type ProposalVersion } from '../../api/creative-proposals'
import { storyboardLibrary, type BoardVersion, type BoardAdoption, type PlacementOrigin, type BoardUse, type ResolvedShot } from '../../api/storyboards'
import { projectSnapshotJson, type TimelineProjection } from '../timeline/timeline-projection'
import { formatRational, parseRational, add } from '../timeline/trim'
import type { AssetSourcePin } from '../timeline/gateways'
export function message(e:unknown) { const v=e as {response?:{data?:{detail?:string;message?:string}};message?:string};return v.response?.data?.detail||v.response?.data?.message||v.message||'Request failed' }
type Selection={candidate:string;start:string;audio:string}
export function AssemblyPanel({tenant,project,board,historical,shots,assets,editURL,onOrigin,fromImpact}:{tenant:string;project:string;board:BoardVersion;historical:boolean;
  shots:ResolvedShot[];assets:readonly AssetSourcePin[];editURL:string;onOrigin:(use:PlacementOrigin)=>void;fromImpact?:BoardUse}) {
  const boards=useMemo(()=>storyboardLibrary(tenant,project),[tenant,project])
  const proposals=useMemo(()=>proposalLibrary(tenant,project),[tenant,project])
  const [head,setHead]=useState<Awaited<ReturnType<typeof FormalRenderAPI.head>>>()
  const [timeline,setTimeline]=useState<TimelineProjection>();const [uses,setUses]=useState<PlacementOrigin[]>([])
  const [many,setMany]=useState<Record<string,{card:string;candidate:string;start:string}>>({})
  const [track,setTrack]=useState('');const [audioTrack,setAudioTrack]=useState('');const [replace,setReplace]=useState('')
  const [start,setStart]=useState('0');const [history,setHistory]=useState(false);const [omissions,ack]=useState(false)
  const [selected,select]=useState<Record<string,Selection>>({});const [saved,setSaved]=useState<ProposalVersion>()
  const [notice,say]=useState('');const [busy,setBusy]=useState(false);const [tick,refresh]=useState(0)
  const epoch=useRef(0);const initKey=useRef(crypto.randomUUID())
  function invalidate(){epoch.current++;setSaved(undefined);ack(false);say('')}
  useEffect(()=>{let live=true;invalidate();setTimeline(undefined);setHead(undefined);setUses([])
    void (async()=>{const h=await FormalRenderAPI.head(project)
      const [s,u]=await Promise.all([FormalRenderAPI.snapshot(project,h.revisionId),boards.trace(h.revisionId)])
      if(live){setHead(h);setTimeline(projectSnapshotJson(s.canonicalTimelineJson));setUses(u.pictures.flatMap(p=>p.adoption&&p.impact?[{adoption:p.adoption,impact:p.impact}]:[]))}
    })().catch(e=>{if(live)say(message(e))})
    return ()=>{live=false;epoch.current++}
  },[boards,project,tick])
  useEffect(()=>{
    if(!fromImpact||!head)return
    invalidate()
    if(fromImpact.revisionId!==head.revisionId){say('The destination advanced. Inspect current HEAD again.');return}
    setReplace('placements');setMany({[fromImpact.clipId]:{card:fromImpact.occurrenceId,candidate:'',start:fromImpact.currentSource.start}})
  },[fromImpact,head])
  const picks=board.draft.cards.filter(c=>!!selected[c.id]?.candidate)
  const updating=replace==='placements'
  const replacements=(timeline?.tracks??[]).flatMap(t=>t.clips.filter(c=>!!many[c.clipId]?.candidate).map(c=>({track:t.trackId,clip:c,pick:many[c.clipId]})))
  const included=updating?replacements.map(r=>r.pick.card):picks.map(c=>c.id)
  const omitted=board.draft.cards.filter(c=>!included.includes(c.id)).map(c=>c.id)
  function changePlacement(clip:string,value:Partial<{card:string;candidate:string;start:string}>) {
    invalidate();setMany({...many,[clip]:{...(many[clip]??{card:'',candidate:'',start:'0'}),...value}})
  }
  const chosenTrack=timeline?.tracks.find(t=>t.trackId===track)
  const placement=chosenTrack?.clips.find(c=>c.clipId===replace)
  function pick(id:string,value:Partial<Selection>){invalidate();select({...selected,[id]:{...(selected[id]??{candidate:'',start:'0',audio:''}),...value}})}
  async function prepare(){
    if(!head||(!track&&!updating)||busy) return
    const visit=++epoch.current;setBusy(true);say('');setSaved(undefined)
    try {
      const entries=updating?replacements.map(r=>({card:board.draft.cards.find(c=>c.id===r.pick.card)!,sel:{candidate:r.pick.candidate,start:r.pick.start,audio:''},target:r.clip})):picks.map(card=>({card,sel:selected[card.id],target:placement}))
      const selections=entries.map(({card:c,sel,target})=>{
        const candidate=shots.find(s=>s.shotId===c.shotId)?.candidates.find(v=>v.id===sel.candidate&&(!v.occurrenceId||v.occurrenceId===c.id))
        const sourceStart=parseRational(sel.start),duration=parseRational(c.plannedDuration)
        if(!candidate||!sourceStart||!duration)throw Error('Set a duration and source window for card '+c.id)
        return {occurrenceId:c.id,candidateId:candidate.id,candidateVersion:candidate.version,trim:{start:formatRational(sourceStart),end:formatRational(add(sourceStart,duration))},
          ...(sel.audio?{audioStreamId:sel.audio}:{}),...(target?{replace:{slot:'picture',clipId:target.clipId,artifactId:target.artifactId,contentDigest:target.contentDigest,streamId:target.mediaStreamId}}:{})}
      })
      const adoption:BoardAdoption={board:{boardId:board.boardId,version:board.version,contentDigest:board.contentDigest,mode:history?'PINNED_HISTORY':'CURRENT'},
        timelineStart:updating?formatRational(replacements[0].clip.start):placement?formatRational(placement.start):start,trackId:updating?replacements[0].track:track,omitted,selections,...(audioTrack&&!updating?{audioTrackId:audioTrack}:{})}
      const v=await proposals.save({title:board.draft.title||'Storyboard assembly',refId:'main',baseRevisionId:head.revisionId,baseContentHash:head.contentHash,storyboard:adoption,adjustments:[]},'MANUAL')
      if(visit===epoch.current)setSaved(v)
    }catch(e){if(visit===epoch.current)say(message(e))}finally{setBusy(false)}
  }
  return <section id="board-adoption" aria-label="Timeline adoption"><h2>Adopt into timeline</h2>
    {!timeline?<><p>Open the destination timeline to inspect its current revision.</p><button onClick={()=>refresh(tick+1)}>Reload destination</button>
      <button onClick={()=>void FormalRenderAPI.initializeTimeline(tenant,project,initKey.current).then(()=>refresh(tick+1)).catch(e=>say(message(e)))}>Initialize empty timeline</button></>:
    <><p>{timeline.tracks.reduce((n,t)=>n+t.clips.length,0)} timeline placements · revision {head?.revisionId}</p>
    <label>Editing choice <select value={updating?'placements':'assembly'} onChange={e=>{invalidate();setReplace(e.target.value==='placements'?'placements':'')}}><option value="assembly">Assemble ordered cards</option><option value="placements">Review selective placement updates</option></select></label>
    {!updating&&<><label>Picture track <select value={track} onChange={e=>{invalidate();setTrack(e.target.value);setReplace('')}}><option value="">Choose track</option>
      {timeline.tracks.filter(t=>t.type==='VIDEO').map(t=><option key={t.trackId}>{t.trackId}</option>)}</select></label>
    <label>Destination placement <select value={replace} onChange={e=>{invalidate();setReplace(e.target.value)}}><option value="">Assemble on empty track</option>
      {chosenTrack?.clips.map(c=><option key={c.clipId}>{c.clipId}</option>)}</select></label>
    <label>Timeline start (s) <input value={placement?formatRational(placement.start):start} disabled={!!placement} onChange={e=>{invalidate();setStart(e.target.value)}}/></label>
    <label>Audio destination <select value={audioTrack} onChange={e=>{invalidate();setAudioTrack(e.target.value)}}><option value="">Picture only · preserve existing sound</option>
      {timeline.tracks.filter(t=>t.type==='AUDIO'&&!t.clips.length).map(t=><option key={t.trackId}>{t.trackId}</option>)}</select></label>
    <ol>{board.draft.cards.map((card,i)=>{const options=(shots.find(s=>s.shotId===card.shotId)?.candidates??[]).filter(v=>!v.occurrenceId||v.occurrenceId===card.id)
      const sel=selected[card.id];const candidate=options.find(c=>c.id===sel?.candidate)
      return <li key={card.id}>{i+1}. {card.notes||card.shotId||'Unfinished card'} · {card.plannedDuration??'?'} s
        <label>Candidate for card {i+1} <select value={sel?.candidate??''} onChange={e=>{const c=options.find(o=>o.id===e.target.value);pick(card.id,{candidate:e.target.value,start:c?.usable.start??'0',audio:''})}}>
          <option value="">Omit this card</option>{options.map(c=><option key={c.id} value={c.id}>{board.draft.candidates.find(v=>v.id===c.id)?.label} [{c.usable.start}, {c.usable.end})</option>)}</select></label>
        {candidate&&<><label>Source start for card {i+1} <input value={sel.start} onChange={e=>pick(card.id,{start:e.target.value})}/></label>
        {audioTrack&&<label>Audio stream <select value={sel.audio} onChange={e=>pick(card.id,{audio:e.target.value})}><option value="">Picture only</option>{assets.find(a=>a.artifactId===candidate.source.artifactId)?.streams.filter(s=>s.kind==='AUDIO').map(s=><option key={s.streamId}>{s.streamId}</option>)}</select></label>}</>}
      </li>})}</ol></>}
    {updating&&<ol aria-label="Select actual placements">{timeline.tracks.filter(t=>t.type==='VIDEO').flatMap(t=>t.clips.map(c=>{
      const choice=many[c.clipId],use=uses.find(u=>u.adoption.clipId===c.clipId)?.adoption,card=board.draft.cards.find(v=>v.id===choice?.card)
      const candidates=(shots.find(s=>s.shotId===card?.shotId)?.candidates??[]).filter(v=>!v.occurrenceId||v.occurrenceId===card?.id)
      return <li key={c.clipId}><strong>{t.trackId} / {c.clipId}</strong> · {c.artifactId} · {formatRational(c.start)} s
        <p>{use?'Adopted '+use.intentVersion+' · occurrence '+use.occurrenceId:'No proven planning origin'}</p>
        <label>Occurrence for placement <select value={choice?.card??''} onChange={e=>changePlacement(c.clipId,{card:e.target.value,candidate:'',start:'0'})}><option value="">Keep this placement</option>
          {board.draft.cards.map((v,i)=><option value={v.id} key={v.id}>{i+1}. {v.notes||v.shotId||'Unfinished'}{v.id===use?.occurrenceId?' · adopted occurrence':''}</option>)}</select></label>
        {card&&<><label>Replacement candidate <select value={choice.candidate} onChange={e=>changePlacement(c.clipId,{candidate:e.target.value,start:candidates.find(o=>o.id===e.target.value)?.usable.start??'0'})}><option value="">Keep existing source</option>
          {candidates.map(o=><option key={o.id} value={o.id}>{board.draft.candidates.find(v=>v.id===o.id)?.label} · {o.version.slice(0,12)}</option>)}</select></label>
        <label>Replacement source start <input value={choice.start} onChange={e=>changePlacement(c.clipId,{start:e.target.value})}/></label></>}
      </li>}))}</ol>}
    {omitted.length>0&&<label><input type="checkbox" checked={omissions} onChange={e=>{epoch.current++;setSaved(undefined);ack(e.target.checked)}}/>Omit {omitted.length} cards and their planned time from this assembly</label>}
    <label><input type="checkbox" checked={history} onChange={e=>{invalidate();setHistory(e.target.checked)}}/>Pin historical board v{board.version}</label>
    <button disabled={busy||(updating?!replacements.length:!track||!picks.length)||(historical&&!history)||!!omitted.length&&!omissions||!!placement&&picks.length!==1} onClick={()=>void prepare()}>Prepare shared proposal</button>
    {saved&&<a href={editURL+'#proposal='+saved.proposalId}>Review and confirm in editor</a>}
    <h3>Uses in this revision</h3>{!uses.length&&<p>No adopted board placement in this revision.</p>}
    {uses.map(({adoption:u,impact})=><div key={u.clipId}>{u.trackId} / {u.clipId} · {u.status} <button onClick={()=>onOrigin({adoption:u,impact})}>Originating shot v{u.board.version}</button></div>)}
    <a href={editURL}>Open editable timeline</a></>}
    {notice&&<p role="status">{notice}</p>}
  </section>
}
