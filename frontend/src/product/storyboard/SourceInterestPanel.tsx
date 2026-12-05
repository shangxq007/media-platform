import { useEffect, useMemo, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { AssetSourcePin } from '../timeline/gateways'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'

const pinSchema=z.object({artifactId:z.string(),contentDigest:z.string(),streamId:z.string()})
const mark=z.object({source:pinSchema,start:z.string(),end:z.string(),decision:z.enum(['INTEREST','EXCLUDE']),label:z.string(),notes:z.string()})
const match=z.object({pin:cameraPin,mark,mechanism:z.string(),matchedTerms:z.string().array()})
const observation=z.object({commonOrigin:z.string(),nativeTimeBase:z.string(),samples:z.array(z.object({pts:z.string(),units:z.string()}))})
const semanticHit=z.object({source:pinSchema,start:z.string(),end:z.string(),nativePts:z.string(),cosine:z.number(),ordinal:z.number()})
type Mark=z.infer<typeof mark>
type Match=z.infer<typeof match>
type Frame={pts:string;start:string;end:string}
function interval(pts:bigint, tick:string, origin:string) {
  const [a,b]=tick.split('/').map(BigInt),[c,d=1n]=origin.split('/').map(BigInt)
  const n=pts*a*d-c*b,den=b*d
  let x=n<0n?-n:n,y=den
  while(y){const r=x%y;x=y;y=r}
  return n===0n?'0':String(n/x)+'/'+String(den/x)
}
function seconds(value:string) {
  const [n,d=1]=value.split('/').map(Number)
  return n/d
}
type Props={tenant:string;project:string;assets:readonly AssetSourcePin[];promote?:(mark:Mark)=>void}

export function SourceInterestPanel({tenant,project,assets,promote}:Props) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const options=useMemo(()=>assets.flatMap(a=>a.streams.filter(s=>s.kind==='VIDEO'&&!s.stillImageAspect)
    .map(s=>({name:a.name,source:{artifactId:a.artifactId,streamId:s.streamId,contentDigest:a.contentDigest}}))),[assets])
  const [selected,select]=useState(''),[frames,setFrames]=useState<Frame[]>([]),[index,at]=useState(0)
  const [from,setFrom]=useState(''),[to,setTo]=useState(''),[label,setLabel]=useState(''),[notes,setNotes]=useState('')
  const [decision,decide]=useState<Mark['decision']>('INTEREST'),[base,setBase]=useState<Match>()
  const [query,setQuery]=useState(''),[matches,setMatches]=useState<Match[]>([]),[notice,say]=useState(''),[saving,busy]=useState(false)
  const [refresh,reload]=useState(0),id=useRef(crypto.randomUUID() as string)
  const [cuts,showCuts]=useState<{nativePts:string;sourceTime:string;differenceSum:number}[]>([])
  const scanKey=useRef({body:'',id:''})
  const [prompt,setPrompt]=useState(''),[hits,setHits]=useState<z.infer<typeof semanticHit>[]>([])
  const pendingFrame=useRef<{stream:string;start?:string;pts?:string}|undefined>(undefined)
  const requestSequence=useRef(0)
  useEffect(()=>()=>{requestSequence.current++},[root])
  function locate(stream:string,start?:string,pts?:string){
    const target={stream,start,pts}
    const i=frames.findIndex(f=>pts!==undefined?f.pts===pts:seconds(f.start)===seconds(start??'0'))
    if(selected===stream&&i>=0){at(i);pendingFrame.current=undefined}
    else pendingFrame.current=target
    select(stream)
  }
  async function semanticSearch(){
    const seq=++requestSequence.current
    try{
      const raw=await sessionBoundRequest(c=>versionlessApi.get(root+'/source-search',{...c,params:{query:prompt}}))
      if(seq!==requestSequence.current)return
      const r=z.object({availability:z.string(),matches:semanticHit.array()}).parse(raw)
      setHits(r.matches);say(r.availability==='SAMPLED_FRAMES'?'Ranked sampled frames. Scores are cosine similarity.':'No authorized analysis for this prompt.')
    }catch(e){if(seq===requestSequence.current)say(message(e))}
  }
  const option=options.find(o=>o.source.streamId===selected),frame=frames[index]
  useEffect(()=>{
    const abort=new AbortController()
    setFrames([]);at(0);showCuts([])
    if(option){
      const p=option.source
      void sessionBoundRequest(c=>versionlessApi.get(root+'/source-media/'+encodeURIComponent(p.artifactId)+'/inspection',
        {...c,params:{contentDigest:p.contentDigest,streamId:p.streamId}}),abort.signal).then(r=>{
          const result=pinSchema.extend({observation:observation.nullable()}).parse(r)
          if(result.artifactId!==p.artifactId||result.contentDigest!==p.contentDigest||result.streamId!==p.streamId)throw Error('Stale source inspection.')
          const o=result.observation
          if(!o)throw Error('Native frame timing is unavailable.')
          const listed=o.samples.map(s=>({pts:s.pts,start:interval(BigInt(s.pts),o.nativeTimeBase,o.commonOrigin),
            end:interval(BigInt(s.pts)+BigInt(s.units),o.nativeTimeBase,o.commonOrigin)}))
          if(abort.signal.aborted)return
          setFrames(listed)
          const seek=pendingFrame.current
          if(seek?.stream===p.streamId){
            const i=listed.findIndex(f=>seek.pts!==undefined?f.pts===seek.pts:seconds(f.start)===seconds(seek.start??'0'))
            if(i>=0)at(i)
            pendingFrame.current=undefined
          }
        }).catch(e=>{if(!abort.signal.aborted)say(message(e))})
    }
    return ()=>abort.abort()
  },[root,option])
  useEffect(()=>{
    const abort=new AbortController()
    setMatches([])
    void sessionBoundRequest(c=>versionlessApi.get(root+'/source-interest',{...c,params:{query}}),abort.signal)
      .then(r=>setMatches(match.array().parse(r))).catch(e=>{if(!abort.signal.aborted)say(message(e))})
    return ()=>abort.abort()
  },[root,query,refresh])
  function clear(){
    id.current=crypto.randomUUID();setFrom('');setTo('');setLabel('');setNotes('');setBase(undefined);decide('INTEREST')
  }
  function open(m:Match){
    clear();id.current=m.pin.assetId;setBase(m);locate(m.mark.source.streamId,m.mark.start);setFrom(m.mark.start);setTo(m.mark.end)
    setLabel(m.mark.label);setNotes(m.mark.notes);decide(m.mark.decision)
  }
  async function save(){
    if(!option)return
    busy(true)
    try{
      const value={source:option.source,start:from,end:to,decision,label,notes}
      const pin=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/source-interest/'+id.current+'/versions',{prior:base?.pin??null,mark:value},c)))
      setBase({pin,mark:value,mechanism:'MANUAL_BROWSE',matchedTerms:[]});say('Saved mark v'+pin.version);reload(v=>v+1)
    }catch(e){say(message(e))}finally{busy(false)}
  }
  async function analyze(){
    if(!option||!frames.length)return
    busy(true)
    try{
      const input={source:option.source,start:frames[0].start,end:frames[frames.length-1].end},body=JSON.stringify(input)
      if(scanKey.current.body!==body)scanKey.current={body,id:crypto.randomUUID()}
      const r=await sessionBoundRequest(c=>versionlessApi.post(root+'/source-observations/'+scanKey.current.id,input,c))
      const result=z.object({observation:z.object({sampledFrames:z.number(),changes:z.array(z.object({nativePts:z.string(),sourceTime:z.string(),differenceSum:z.number()}))})}).parse(r)
      showCuts(result.observation.changes);say('Scanned '+result.observation.sampledFrames+' original frames; '+result.observation.changes.length+' picture changes.')
    }catch(e){say(message(e))}finally{busy(false)}
  }
  const editing=base ? from!==base.mark.start||to!==base.mark.end||label!==base.mark.label||notes!==base.mark.notes||decision!==base.mark.decision : Boolean(from||to||label||notes)
  return <details><summary>Source browser and interest marks</summary>
    <fieldset disabled={saving}><label>Video source <select disabled={editing} value={selected} onChange={e=>{clear();select(e.target.value)}}>
      <option value="">Select footage</option>{options.map(o=><option key={o.source.streamId} value={o.source.streamId}>{o.name} · {o.source.streamId}</option>)}</select></label>
    {option&&frame&&<div><BoardImage tenant={tenant} project={project} source={option.source as Source} still={false} start={(seconds(frame.start)+seconds(frame.end))/2}/>
      <label>Source frame <input type="range" min={0} max={frames.length-1} value={index} onChange={e=>at(Number(e.target.value))}/></label>
      <p>Frame {index+1} / {frames.length} · PTS {frame.pts} · [{frame.start}, {frame.end}) s</p>
      <button onClick={()=>setFrom(frame.start)}>Mark in</button><button onClick={()=>setTo(frame.end)}>Mark through frame</button></div>}
    <button disabled={!option||!frames.length} onClick={()=>void analyze()}>Analyze frame changes</button>
    {cuts.map(c=><button key={c.nativePts} onClick={()=>{const i=frames.findIndex(f=>f.pts===c.nativePts);if(i>=0)at(i)}}>Change at {c.sourceTime} s · difference {c.differenceSum}</button>)}
    <p>Selected interval [{from||'…'}, {to||'…'}) s</p>
    <label>Mark label <input value={label} maxLength={120} onChange={e=>setLabel(e.target.value)}/></label>
    <label>Source notes <input value={notes} maxLength={2000} onChange={e=>setNotes(e.target.value)}/></label>
    <label>Decision <select value={decision} onChange={e=>decide(e.target.value as Mark['decision'])}><option>INTEREST</option><option>EXCLUDE</option></select></label>
    <button disabled={!editing||!label||!from||!to||seconds(to)<=seconds(from)} onClick={()=>void save()}>Save source mark</button>
    <button onClick={clear}>{editing?'Discard mark draft':'New mark'}</button>
    <label>Search analyzed frames by prompt <input value={prompt} maxLength={300} onChange={e=>{requestSequence.current++;setPrompt(e.target.value);setHits([])}}/></label>
    <button disabled={!prompt.trim()} onClick={()=>void semanticSearch()}>Find semantic matches</button>
    <ul>{hits.map(h=><li key={h.source.streamId+'-'+h.nativePts}><button disabled={editing} onClick={()=>{
      clear();locate(h.source.streamId,h.start,h.nativePts);setFrom(h.start);setTo(h.end);setLabel(prompt)
    }}>Inspect PTS {h.nativePts} · [{h.start}, {h.end}) · cosine {h.cosine.toFixed(3)}</button></li>)}</ul>
    <label>Find marked intervals by keyword <input value={query} onChange={e=>setQuery(e.target.value)}/></label>
    <ul>{matches.map(m=><li key={m.pin.assetId}>
      <button disabled={editing} onClick={()=>open(m)}>{m.mark.label} · {m.mark.decision} · [{m.mark.start}, {m.mark.end})</button>
      {' '+m.mechanism+' '+m.matchedTerms.join(', ')}
      {m.mark.decision==='INTEREST'&&promote&&<button onClick={()=>promote(m.mark)}>Add passage to shot draft</button>}</li>)}</ul>
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
