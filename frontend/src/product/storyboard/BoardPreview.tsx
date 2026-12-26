import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { assetGateway } from '../../api/app/asset.gateway'
import type { BoardDraft, Source } from '../../api/storyboards'
import { parseRational, formatRational, add, rational } from '../timeline/trim'

export function BoardImage({tenant, project, source, still, start=0, playing=false, onDenied}:{onDenied?:()=>void;tenant:string;project:string;source:Source;still:boolean;start?:number;playing?:boolean}) {
  const [url,setURL]=useState('')
  const player=useRef<HTMLVideoElement>(null)
  useLayoutEffect(()=>{
    const controller=new AbortController(); let created=''
    setURL('')
    void assetGateway.readSourceContent(tenant,project,source.artifactId,controller.signal).then(async result=>{
      if(controller.signal.aborted) return
      if(!result.ok) {
        if(['UNAUTHENTICATED','AUTHORIZATION_DENIED','AUTHORIZATION_CONTEXT_MISMATCH'].includes(result.code)) onDenied?.()
        return
      }
      const bytes=await result.value.arrayBuffer()
      const hash=Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),v=>v.toString(16).padStart(2,'0')).join('')
      if(controller.signal.aborted || hash!==source.contentDigest) return
      created=URL.createObjectURL(result.value);setURL(created)
    })
    return ()=>{controller.abort(); if(created) URL.revokeObjectURL(created)}
  },[tenant,project,source.artifactId,source.contentDigest,onDenied])
  useEffect(()=>{
    const video=player.current
    if(!video||!url)return
    function sync(){
      if(!video)return
      if(!playing||Math.abs(video.currentTime-start)>.18)video.currentTime=start
      if(playing)void video.play().catch(()=>{});else video.pause()
    }
    if(video.readyState>=1)sync()
    video.addEventListener('loadedmetadata',sync);return ()=>video.removeEventListener('loadedmetadata',sync)
  },[url,start,playing])
  return url ? still ? <img src={url} alt="Board reference" width="280"/> :
    <video ref={player} src={url} width="280" muted playsInline/> : <span>Picture unavailable</span>
}
export function plannedTimes(cards:BoardDraft['cards']) {
  let clock:ReturnType<typeof rational>|null=rational(0n,1n)
  return cards.map(c=>{const start=clock?formatRational(clock):undefined;const duration=parseRational(c.plannedDuration)
    clock=clock && duration && duration.numerator>0n?add(clock,duration):null
    return {start,end:clock?formatRational(clock):undefined}
  })
}
export function BoardPreview({tenant,project,draft}:{tenant:string;project:string;draft:BoardDraft}) {
  const [index,step]=useState(0);const [playing,play]=useState(false)
  const card=draft.cards[index]
  const seconds=(s?:string|null)=>{const t=parseRational(s);return t?Number(t.numerator)/Number(t.denominator):0}
  const duration=seconds(card?.plannedDuration)
  const [offset,seek]=useState(0),[manual,setManual]=useState<number|null>(null)
  const elapsed=useRef(0)
  const [chosen,choose]=useState<Record<string,string>>({})
  const options=draft.candidates.filter(c=>c.shotId===card?.shotId&&(!c.occurrenceId||c.occurrenceId===card?.id))
  const candidate=card?options.find(c=>c.id===chosen[card.id]):undefined
  function go(next:number){elapsed.current=0;seek(0);setManual(null);step(next)}
  useEffect(()=>{
    if(!playing||!duration||!card){play(false);return}
    setManual(null)
    const start=performance.now()-elapsed.current*1000
    const timer=window.setInterval(()=>{
      const t=Math.min(duration,(performance.now()-start)/1000)
      elapsed.current=t;seek(t)
      if(t>=duration){if(index+1<draft.cards.length)go(index+1);else play(false)}
    },40)
    return ()=>clearInterval(timer)
  },[playing,duration,index,draft.cards.length,card])
  if(!card) return <p>No occurrence at this position. <button onClick={()=>go(0)}>First occurrence</button></p>
  const timed=card.panels.reduce((last,p,i)=>p.localTime!=null&&seconds(p.localTime)<=offset&&seconds(p.localTime)<duration?i:last,-1)
  const panel=card.panels[manual??timed],ref=panel?.reference??card.reference
  const sourceTime=candidate?seconds(candidate.usable.start)+offset:0
  return <section aria-label="Timed board preview"><h3>Board preview</h3>
    <p>Occurrence {index+1} / {draft.cards.length} · planned {card.plannedDuration??'unknown'} s · preview {offset.toFixed(2)} s</p>
    <label>Preview picture <select value={chosen[card.id]??''} onChange={e=>choose({...chosen,[card.id]:e.target.value})}>
      <option value="">Planning references</option>{options.map(c=><option key={c.id} value={c.id}>{c.label||c.source.artifactId} · {c.intentVersion.slice(0,8)}</option>)}</select></label>
    {candidate&&manual===null?(sourceTime<seconds(candidate.usable.end)&&offset<duration?<BoardImage key={card.id+candidate.id} tenant={tenant} project={project} source={candidate.source} still={false} start={sourceTime} playing={playing}/>:
      <p>Outside the playable interval</p>):ref?<BoardImage tenant={tenant} project={project} source={ref} still/>:<p>No reference or selected picture</p>}
    <p>{panel?.notes||card.notes}</p>
    {!!card.panels.length&&<label>Inspect panel <select value={manual??''} onChange={e=>{play(false);setManual(e.target.value===''?null:Number(e.target.value))}}>
      <option value="">Follow local timing</option>{card.panels.map((p,i)=><option value={i} key={p.id}>{i+1}. {p.notes} · {p.localTime??'unscheduled'}{p.localTime&&seconds(p.localTime)===duration?' · conceptual end':''}</option>)}</select></label>}
    <button disabled={index===0} onClick={()=>{play(false);go(index-1)}}>Previous card</button>
    <button disabled={!duration} onClick={()=>{if(!playing&&offset>=duration)go(0);play(!playing)}}>{playing?'Pause board':'Play board'}</button>
    <button disabled={index+1>=draft.cards.length} onClick={()=>{play(false);go(index+1)}}>Next card</button>
  </section>
}
