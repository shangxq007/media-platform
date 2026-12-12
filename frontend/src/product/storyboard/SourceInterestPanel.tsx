import { useEffect, useMemo, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { AssetSourcePin } from '../timeline/gateways'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'
import { isRecord, useProjectDraft } from './projectDraft'

const pinSchema=z.object({artifactId:z.string(),contentDigest:z.string(),streamId:z.string()})
const queryEvidence=z.object({query:z.string(),queryDigest:z.string().regex(/^[0-9a-f]{64}$/),indexDigest:z.string().regex(/^[0-9a-f]{64}$/),method:z.string(),indexVersion:z.string(),
  decisionPolicy:z.string(),textModelRevision:z.string().regex(/^[0-9a-f]{40,64}$/),ordinal:z.number().int(),nativePts:z.string(),frameStart:z.string(),frameEnd:z.string(),
  rgbSha256:z.string().regex(/^[0-9a-f]{64}$/),cosine:z.number(),confidenceZ:z.number()})
const mark=z.object({source:pinSchema,start:z.string(),end:z.string(),decision:z.enum(['INTEREST','EXCLUDE']),label:z.string(),notes:z.string(),queryEvidence:queryEvidence.nullish()})
const match=z.object({pin:cameraPin,mark,mechanism:z.string(),matchedTerms:z.string().array()})
const observation=z.object({commonOrigin:z.string(),nativeTimeBase:z.string(),samples:z.array(z.object({pts:z.string(),units:z.string()}))})
const semanticHit=z.object({source:pinSchema,start:z.string(),end:z.string(),nativePts:z.string(),timeBase:z.string(),commonOrigin:z.string(),
  rgbSha256:z.string().regex(/^[0-9a-f]{64}$/),cosine:z.number(),confidenceZ:z.number(),ordinal:z.number().int(),evidence:z.enum(['WEAK','RELATIVE_PEAK']).optional()})
const searchResult=z.object({query:z.string(),availability:z.string(),eventPresence:z.string().optional(),indexVersion:z.string().nullable(),decisionPolicy:z.string().nullable(),
  queryDigest:z.string().nullable(),indexDigest:z.string().nullable(),textModelRevision:z.string().nullable(),matches:semanticHit.array()})
const draftSchema=z.object({id:z.string(),selected:z.string(),from:z.string(),to:z.string(),label:z.string(),notes:z.string(),
  decision:z.enum(['INTEREST','EXCLUDE']),base:match.nullish(),query:z.string(),prompt:z.string(),lastSearch:searchResult.nullish(),
  queryEvidence:queryEvidence.nullish(),targetShotId:z.string(),targetOccurrenceId:z.string()})
type Draft=z.infer<typeof draftSchema>
type Mark=z.infer<typeof mark>
type Match=z.infer<typeof match>
type Frame={pts:string;start:string;end:string}
type Target={shotId:string;label:string;occurrences:{id:string;label:string}[]}
const initial:Draft={id:crypto.randomUUID(),selected:'',from:'',to:'',label:'',notes:'',decision:'INTEREST',query:'',prompt:'',
  targetShotId:'',targetOccurrenceId:''}
function validDraft(value:unknown):value is Draft{return isRecord(value)&&draftSchema.safeParse(value).success}
function interval(pts:bigint, tick:string, origin:string) {
  const [a,b]=tick.split('/').map(BigInt),[c,d=1n]=origin.split('/').map(BigInt)
  const n=pts*a*d-c*b,den=b*d
  let x=n<0n?-n:n,y=den
  while(y){const r=x%y;x=y;y=r}
  return n===0n?'0':String(n/x)+'/'+String(den/x)
}
function sourceKey(s:Mark['source']) {return JSON.stringify([s.artifactId,s.contentDigest,s.streamId])}
function within(a:string,b:string) {
  if(![a,b].every(v=>/^-?[0-9]{1,40}(\/[1-9][0-9]{0,39})?$/.test(v)))return false
  const [x,u=1n]=a.split('/').map(BigInt),[y,v=1n]=b.split('/').map(BigInt)
  return x*v<=y*u
}
function seconds(value:string) {
  const [n,d=1]=value.split('/').map(Number)
  return n/d
}
type Props={tenant:string;project:string;assets:readonly AssetSourcePin[];targets:readonly Target[];
  promote?:(value:Match,shotId:string,occurrenceId:string)=>void}

export function SourceInterestPanel({tenant,project,assets,targets,promote}:Props) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const options=useMemo(()=>assets.flatMap(a=>a.streams.filter(s=>s.kind==='VIDEO'&&!s.stillImageAspect)
    .map(s=>({name:a.name,source:{artifactId:a.artifactId,streamId:s.streamId,contentDigest:a.contentDigest}}))),[assets])
  const scope='media-platform:source-interest:v2:'+tenant+':'+project
  const [draft,setDraft]=useProjectDraft(scope,initial,validDraft)
  const {id,selected,from,to,label,notes,decision,base,query,prompt,lastSearch,queryEvidence,targetShotId,targetOccurrenceId}=draft
  const [frames,setFrames]=useState<Frame[]>([]),[index,at]=useState(0),[matches,setMatches]=useState<Match[]>([])
  const [notice,say]=useState(''),[saving,busy]=useState(false),[refresh,reload]=useState(0)
  const [cuts,showCuts]=useState<{nativePts:string;sourceTime:string;differenceSum:number}[]>([])
  const scanKey=useRef({body:'',id:''}),pendingFrame=useRef<{stream:string;start?:string;pts?:string}|undefined>(undefined)
  const requestSequence=useRef(0),mutation=useRef(0)
  const candidates=options.filter(o=>sourceKey(o.source)===selected||o.source.streamId===selected)
  const option=candidates.length===1?candidates[0]:undefined,frame=frames[index]
  const sameSource=option&&(!base||sourceKey(base.mark.source)===sourceKey(option.source))
  const excluded=queryEvidence&&(!within(from,queryEvidence.frameStart)||!within(queryEvidence.frameEnd,to))
  const target=targets.find(t=>t.shotId===targetShotId)
  const rootSource=(value:string)=>patch({selected:value,from:'',to:'',label:'',notes:'',base:undefined,queryEvidence:undefined,id:crypto.randomUUID()})
  function patch(fields:Partial<Draft>){requestSequence.current++;setDraft(value=>({...value,...fields}))}
  useEffect(()=>{busy(false);return ()=>{requestSequence.current++;mutation.current++}},[root])
  function locate(stream:string,start?:string,pts?:string){
    const i=frames.findIndex(f=>pts!==undefined?f.pts===pts:seconds(f.start)===seconds(start??'0'))
    if(selected===stream&&i>=0){at(i);pendingFrame.current=undefined}
    else pendingFrame.current={stream,start,pts}
    patch({selected:stream})
  }
  async function semanticSearch(){
    const seq=++requestSequence.current,search=prompt.trim()
    try{
      const raw=await sessionBoundRequest(c=>versionlessApi.get(root+'/source-search',{...c,params:{query:search}}))
      if(seq!==requestSequence.current)return
      const result=z.object({availability:z.string(),eventPresence:z.string().optional(),indexVersion:z.string().nullable(),decisionPolicy:z.string().nullable(),
        queryDigest:z.string().nullable(),indexDigest:z.string().nullable(),textModelRevision:z.string().nullable(),
        cached:z.boolean(),matches:semanticHit.array()}).parse(raw)
      const saved={query:search,...result}
      patch({lastSearch:saved})
      const states:Record<string,string>={RELATIVE_PEAKS:'Relative peaks within this sample. Verify each candidate visually.',
        LOW_CONFIDENCE:'Weak candidates for manual review.',
        NO_MATCH:'No distinguishable ranking signal. This does not establish absence.',
        UNAUTHORIZED_QUERY:'This prompt is outside the frozen local query grant.',
        UNANALYSED:'No authorized frame index is available for this source.',
        EMPTY:'The authorized frame index is empty.',
        SOURCE_UNAVAILABLE:'The indexed source is no longer authorized or its pinned bytes are unavailable.',
        ANALYSIS_UNCERTAIN:'The local query outcome is uncertain; no automatic inference retry was made.',
        ANALYSIS_FAILED:'Local semantic analysis failed. The failed query was retained and was not retried.'}
      say((states[result.availability]||'Semantic query unavailable')+(result.cached?' · recovered cached result':'')+
        (result.decisionPolicy?' · '+result.decisionPolicy:'')+
        (result.textModelRevision?' · text model '+result.textModelRevision.slice(0,12):''))
    }catch(e){if(seq===requestSequence.current)say(message(e))}
  }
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
          if(seek?.stream===sourceKey(p)){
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
      .then(r=>{if(!abort.signal.aborted)setMatches(match.array().parse(r))}).catch(e=>{if(!abort.signal.aborted)say(message(e))})
    return ()=>abort.abort()
  },[root,query,refresh])
  function clear(){pendingFrame.current=undefined;patch({...initial,base:undefined,queryEvidence:undefined,id:crypto.randomUUID(),selected,targetShotId,targetOccurrenceId,lastSearch,prompt,query})}
  function open(m:Match){
    patch({id:m.pin.assetId,selected:sourceKey(m.mark.source),base:m,from:m.mark.start,to:m.mark.end,label:m.mark.label,
      notes:m.mark.notes,decision:m.mark.decision,queryEvidence:m.mark.queryEvidence??undefined})
  }
  async function remove(){
    if(!base)return
    const pin=base.pin,seq=++requestSequence.current
    const token=++mutation.current
    busy(true)
    try{
      await sessionBoundRequest(c=>versionlessApi.delete(root+'/source-interest/'+pin.assetId,
        {...c,params:{version:pin.version,digest:pin.contentDigest}}))
      if(seq!==requestSequence.current)return
      clear();reload(v=>v+1);say('Removed source mark from current results.')
    }catch(e){if(seq===requestSequence.current)say(message(e))}
    finally{if(token===mutation.current)busy(false)}
  }
  async function save(){
    if(!option||!sameSource||excluded)return
    const seq=++requestSequence.current
    const token=++mutation.current
    busy(true)
    try{
      const value:Mark={source:option.source,start:from,end:to,decision,label,notes,...(queryEvidence?{queryEvidence}: {})}
      const pin=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/source-interest/'+id+'/versions',{prior:base?.pin??null,mark:value},c)))
      if(seq!==requestSequence.current)return
      patch({base:{pin,mark:value,mechanism:'MANUAL_BROWSE',matchedTerms:[]}});say('Saved mark v'+pin.version);reload(v=>v+1)
    }catch(e){if(seq===requestSequence.current)say(message(e))}finally{if(token===mutation.current)busy(false)}
  }
  async function analyze(){
    if(!option||!frames.length)return
    const seq=++requestSequence.current
    const token=++mutation.current
    busy(true)
    try{
      const input={source:option.source,start:frames[0].start,end:frames[frames.length-1].end},body=JSON.stringify(input)
      if(scanKey.current.body!==body)scanKey.current={body,id:crypto.randomUUID()}
      const r=await sessionBoundRequest(c=>versionlessApi.post(root+'/source-observations/'+scanKey.current.id,input,c))
      const result=z.object({observation:z.object({sampledFrames:z.number(),changes:z.array(z.object({nativePts:z.string(),sourceTime:z.string(),differenceSum:z.number()}))})}).parse(r)
      if(seq!==requestSequence.current)return
      showCuts(result.observation.changes);say('Scanned '+result.observation.sampledFrames+' original frames; '+result.observation.changes.length+' picture changes.')
    }catch(e){if(seq===requestSequence.current)say(message(e))}finally{if(token===mutation.current)busy(false)}
  }
  const editing=base ? from!==base.mark.start||to!==base.mark.end||label!==base.mark.label||notes!==base.mark.notes||decision!==base.mark.decision||
    JSON.stringify(queryEvidence??null)!==JSON.stringify(base.mark.queryEvidence??null) : Boolean(from||to||label||notes||queryEvidence)
  function evidence(hit:z.infer<typeof semanticHit>){
    if(!lastSearch?.queryDigest||!lastSearch.indexDigest||!lastSearch.indexVersion||!lastSearch.decisionPolicy||!lastSearch.textModelRevision)return undefined
    return {query:lastSearch.query.trim(),queryDigest:lastSearch.queryDigest,indexDigest:lastSearch.indexDigest,
      method:'multilingual-clip-cosine.v1',indexVersion:lastSearch.indexVersion,
      decisionPolicy:lastSearch.decisionPolicy,textModelRevision:lastSearch.textModelRevision,
      ordinal:hit.ordinal,nativePts:hit.nativePts,frameStart:hit.start,frameEnd:hit.end,
      rgbSha256:hit.rgbSha256,cosine:hit.cosine,confidenceZ:hit.confidenceZ}
  }
  return <details><summary>Source browser and interest marks</summary>
    <fieldset disabled={saving}><label>Video source <select disabled={editing} value={option?sourceKey(option.source):selected} onChange={e=>rootSource(e.target.value)}>
      <option value="">Select footage</option>{options.map(o=><option key={sourceKey(o.source)} value={sourceKey(o.source)}>{o.name} · {o.source.streamId}</option>)}</select></label>
    {option&&frame&&<div><BoardImage tenant={tenant} project={project} source={option.source as Source} still={false} start={(seconds(frame.start)+seconds(frame.end))/2}/>
      <label>Source frame <input type="range" min={0} max={frames.length-1} value={index} onChange={e=>at(Number(e.target.value))}/></label>
      <p>Frame {index+1} / {frames.length} · PTS {frame.pts} · [{frame.start}, {frame.end}) s</p>
      <button onClick={()=>patch({from:frame.start})}>Mark in</button><button onClick={()=>patch({to:frame.end})}>Mark through frame</button></div>}
    <button disabled={!option||!frames.length} onClick={()=>void analyze()}>Analyze frame changes</button>
    {cuts.map(c=><button key={c.nativePts} onClick={()=>{const i=frames.findIndex(f=>f.pts===c.nativePts);if(i>=0)at(i)}}>Change at {c.sourceTime} s · difference {c.differenceSum}</button>)}
    <p>Selected interval [{from||'…'}, {to||'…'}) s</p>
    <label>Mark label <input value={label} maxLength={120} onChange={e=>patch({label:e.target.value})}/></label>
    <label>Source notes <input value={notes} maxLength={2000} onChange={e=>patch({notes:e.target.value})}/></label>
    <label>Decision <select value={decision} onChange={e=>patch({decision:e.target.value as Draft['decision']})}><option>INTEREST</option><option>EXCLUDE</option></select></label>
    {selected&&!sameSource&&<p role="alert">Original source or stream unavailable. Reopen the original project media.</p>}
    {queryEvidence&&<div>{excluded&&<p role="alert">Selection excludes the observed frame [{queryEvidence.frameStart}, {queryEvidence.frameEnd}). Restore both boundaries or explicitly convert.</p>}
      <button onClick={()=>patch({queryEvidence:undefined})}>Convert to manual mark</button></div>}
    <button disabled={!sameSource||Boolean(excluded)||!editing||!label||!from||!to||seconds(to)<=seconds(from)} onClick={()=>void save()}>Save source mark</button>
    {base&&<button disabled={editing} onClick={()=>void remove()}>Remove saved mark</button>}
    <button onClick={clear}>{editing?'Discard mark draft':'New mark'}</button>
    {queryEvidence&&<p>Mark pins query “{queryEvidence.query}” · {queryEvidence.indexVersion} · text model {queryEvidence.textModelRevision.slice(0,12)} · PTS {queryEvidence.nativePts} · frame {queryEvidence.rgbSha256.slice(0,12)}</p>}
    <label>Search analyzed frames by prompt <input value={prompt} maxLength={300} onChange={e=>patch({prompt:e.target.value})}/></label>
    <button disabled={!prompt.trim()} onClick={()=>void semanticSearch()}>Find semantic matches</button>
    {lastSearch&&<p>{lastSearch.availability} · {lastSearch.eventPresence==='UNCALIBRATED'?'Event presence unverified':lastSearch.eventPresence==='NOT_EVALUATED'?'Event not evaluated':'Historical ranking · unverified'} · {lastSearch.indexVersion??'index unavailable'} · query {lastSearch.queryDigest?.slice(0,12)??'not authorized'}</p>}
    <ul>{lastSearch?.matches.map(h=><li key={h.source.artifactId+'-'+h.source.streamId+'-'+h.nativePts}><button disabled={editing} onClick={()=>{
      const pinned=evidence(h)
      if(!pinned){say('Incomplete query evidence. Browse manually or reopen an intact result.');return}
      patch({selected:sourceKey(h.source),from:h.start,to:h.end,label:lastSearch.query,queryEvidence:pinned,base:undefined,id:crypto.randomUUID()})
      locate(sourceKey(h.source),h.start,h.nativePts)
      }}>Inspect PTS {h.nativePts} · [{h.start}, {h.end}) · cosine {h.cosine.toFixed(3)} · {h.evidence==='RELATIVE_PEAK'?'Relative peak':h.evidence==='WEAK'?'Weak candidate':'Historical score'} · relative z {h.confidenceZ.toFixed(2)}</button></li>)}</ul>
    <label>Find marked intervals by keyword <input value={query} onChange={e=>patch({query:e.target.value})}/></label>
    {promote&&<section><label>Target shot <select value={targetShotId} onChange={e=>patch({targetShotId:e.target.value,targetOccurrenceId:''})}>
      <option value="">Select the intended shot</option>{targets.map(t=><option key={t.shotId} value={t.shotId}>{t.label} · {t.shotId}</option>)}</select></label>
      <label>Target occurrence <select value={targetOccurrenceId} onChange={e=>patch({targetOccurrenceId:e.target.value})}>
        <option value="">Select the exact occurrence</option>{target?.occurrences.map(o=><option key={o.id} value={o.id}>{o.label} · {o.id}</option>)}</select></label></section>}
    <ul>{matches.map(m=><li key={m.pin.assetId+'/'+m.pin.version}>
      <button disabled={editing} onClick={()=>open(m)}>{m.mark.label} · {m.mark.decision} · [{m.mark.start}, {m.mark.end})</button>
      {' '+m.mechanism+' '+m.matchedTerms.join(', ')}
      {m.mark.decision==='INTEREST'&&promote&&<button disabled={!targetShotId||!targetOccurrenceId||editing}
        onClick={()=>promote(m,targetShotId,targetOccurrenceId)}>Add exact marked interval to this shot and occurrence</button>}</li>)}</ul>
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
