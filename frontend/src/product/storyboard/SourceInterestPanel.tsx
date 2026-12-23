import { getOidcSessionKey, subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { isOidcEnabled } from '../../auth/oidcConfig'
import { useTranslation } from '../../localization'
import { useLayoutEffect, useEffect, useMemo, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { AssetSourcePin } from '../timeline/gateways'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'

const pinSchema=z.object({artifactId:z.string(),contentDigest:z.string(),streamId:z.string()})
const evidenceSchema=z.object({query:z.string(),queryDigest:z.string().regex(/^[0-9a-f]{64}$/),indexDigest:z.string().regex(/^[0-9a-f]{64}$/),method:z.string(),indexVersion:z.string(),
  decisionPolicy:z.string(),textModelRevision:z.string().regex(/^[0-9a-f]{40,64}$/),ordinal:z.number().int(),nativePts:z.string(),frameStart:z.string(),frameEnd:z.string(),
  rgbSha256:z.string().regex(/^[0-9a-f]{64}$/),cosine:z.number(),confidenceZ:z.number()})
const mark=z.object({source:pinSchema,start:z.string(),end:z.string(),decision:z.enum(['INTEREST','EXCLUDE']),label:z.string(),notes:z.string(),queryEvidence:evidenceSchema.nullish()})
function sameMark(left:Mark,right:Mark) {
  return sourceKey(left.source)===sourceKey(right.source)&&left.start===right.start&&left.end===right.end&&
    left.label===right.label&&left.notes===right.notes&&left.decision===right.decision&&
    JSON.stringify(left.queryEvidence??null)===JSON.stringify(right.queryEvidence??null)
}
const match=z.object({pin:cameraPin,mark,mechanism:z.string(),matchedTerms:z.string().array()})
const observation=z.object({commonOrigin:z.string(),nativeTimeBase:z.string(),samples:z.array(z.object({pts:z.string(),units:z.string()}))})
const semanticHit=z.object({source:pinSchema,start:z.string(),end:z.string(),nativePts:z.string(),timeBase:z.string(),commonOrigin:z.string(),
  rgbSha256:z.string().regex(/^[0-9a-f]{64}$/),cosine:z.number(),confidenceZ:z.number(),ordinal:z.number().int(),evidence:z.enum(['WEAK','RELATIVE_PEAK']).optional()})
const searchResult=z.object({method:z.string().nullish(),cached:z.boolean(),availability:z.string(),eventPresence:z.string().optional(),indexVersion:z.string().nullable(),decisionPolicy:z.string().nullable(),
  queryDigest:z.string().nullable(),indexDigest:z.string().nullable(),textModelRevision:z.string().nullable(),matches:semanticHit.array()})
const draftSchema=z.object({id:z.string(),selected:z.string(),from:z.string(),to:z.string(),label:z.string(),notes:z.string(),
  decision:z.enum(['INTEREST','EXCLUDE']),base:match.nullish(),query:z.string(),held:z.boolean().optional(),
  queryEvidence:evidenceSchema.nullish(),targetShotId:z.string(),targetOccurrenceId:z.string()})
type Draft=z.infer<typeof draftSchema>
type Mark=z.infer<typeof mark>
type Match=z.infer<typeof match>
type Frame={pts:string;start:string;end:string}
type Target={shotId:string;label:string;occurrences:{id:string;label:string}[]}
const initial:Draft={id:crypto.randomUUID(),selected:'',from:'',to:'',label:'',notes:'',decision:'INTEREST',query:'',
  targetShotId:'',targetOccurrenceId:''}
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

async function digest(value:string){
  const bytes=await crypto.subtle.digest('SHA-256',new TextEncoder().encode(value))
  return Array.from(new Uint8Array(bytes),v=>v.toString(16).padStart(2,'0')).join('')
}

// Never infer who authored an old tenant/project-only v2 draft. Leave that storage intact.
export function SourceInterestPanel(props:Props) {
  const secured=isOidcEnabled()
  const [{owner,epoch},setSession]=useState({owner:secured?'':'ephemeral',epoch:0})
  useLayoutEffect(()=>{
    if(!secured)return
    let visit=0
    function refresh(){
      const issued=++visit
      setSession({owner:'',epoch:issued})
      void getOidcSessionKey().then(key=>key?digest(key):'').then(key=>{
        if(issued===visit)setSession({owner:key,epoch:issued})
      }).catch(()=>{})
    }
    const stop=subscribeOidcSessionRetirement(refresh)
    window.addEventListener('storage',checkSession)
    function checkSession(event:StorageEvent){
      // A sibling tab signals a possible session change. Re-read this tab's
      // trusted binding. Even an unchanged owner must retire transient results.
      if(!event.key||event.key==='user_id'||event.key==='tenant_id'||event.key.startsWith('oidc.'))refresh()
    }
    refresh()
    return ()=>{visit++;stop();window.removeEventListener('storage',checkSession)}
  },[secured])
  if(!owner)return null
  const scope='media-platform:source-interest:v3:'+JSON.stringify([owner,props.tenant,props.project])
  const library=props.assets.flatMap(a=>a.streams.map(s=>[a.artifactId,a.contentDigest,s.streamId,s.kind,!!s.stillImageAspect]))
  return <InterestEditor key={JSON.stringify([scope,epoch,library])} {...props} scope={secured?scope:undefined}/>
}

type Search=z.infer<typeof searchResult>
type Hit=z.infer<typeof semanticHit>
function validHit(hit:Hit) {
  return !!hit.source.artifactId && !!hit.source.streamId && !!hit.source.contentDigest &&
    Number.isSafeInteger(hit.ordinal) && hit.ordinal>=0 && Math.abs(hit.cosine)<=1 && Math.abs(hit.confidenceZ)<=8 &&
    hit.evidence===(hit.confidenceZ>=2?'RELATIVE_PEAK':'WEAK') &&
    /^-?\d{1,30}$/.test(hit.nativePts) && /^[1-9]\d{0,19}\/[1-9]\d{0,19}$/.test(hit.timeBase) &&
    within(hit.commonOrigin,hit.commonOrigin) && within(hit.start,hit.end) && !within(hit.end,hit.start) &&
    interval(BigInt(hit.nativePts),hit.timeBase,hit.commonOrigin)===hit.start
}

function InterestEditor({tenant,project,assets,targets,promote,scope}:Props & {scope?:string}) {
  const {t}=useTranslation()
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const options=useMemo(()=>assets.flatMap(a=>a.streams.filter(s=>s.kind==='VIDEO'&&!s.stillImageAspect)
    .map(s=>({name:a.name,source:{artifactId:a.artifactId,streamId:s.streamId,contentDigest:a.contentDigest}}))),[assets])
  // Keep unsaved query-derived state transient. Reload never turns a hit into a manual decision.
  const [draft,setDraft]=useState<Draft>(()=>{
    if(scope)try{
      const row=draftSchema.safeParse(JSON.parse(localStorage.getItem(scope)??'null'))
      if(row.success&&(!row.data.queryEvidence||JSON.stringify(row.data.queryEvidence)===JSON.stringify(row.data.base?.mark.queryEvidence)))return row.data
    }catch{/* Storage may be unavailable. */}
    return {...initial,id:crypto.randomUUID()}
  })
  const [prompt,setPrompt]=useState('')
  const [result,display]=useState<Search & {query:string;visit:number}>()
  const generation=useRef(0),pending=useRef<AbortController|null>(null)
  const [derived,derive]=useState<{visit:number;hit:Hit}>()
  const [issue,setIssue]=useState('')
  const {id,selected,from,to,label,notes,decision,base,query,queryEvidence,targetShotId,targetOccurrenceId}=draft
  const lastSearch=result?.query===prompt.trim()?result:undefined
  const [frames,setFrames]=useState<Frame[]>([]),[index,at]=useState(0),[matches,setMatches]=useState<Match[]>([])
  const [notice,say]=useState(''),[saving,busy]=useState(false),[refresh,reload]=useState(0)
  const [cuts,showCuts]=useState<{nativePts:string;sourceTime:string;differenceSum:number}[]>([])
  const scanKey=useRef({body:'',id:''})
  const frameRequest=useRef<AbortController|null>(null)
  const requestSequence=useRef(0),mutation=useRef(0)
  const candidates=options.filter(o=>sourceKey(o.source)===selected||o.source.streamId===selected)
  const option=candidates.length===1?candidates[0]:undefined,frame=frames[index]
  const sameSource=option&&(!base||sourceKey(base.mark.source)===sourceKey(option.source))
  const excluded=queryEvidence&&(!within(from,queryEvidence.frameStart)||!within(queryEvidence.frameEnd,to))
  const target=targets.find(t=>t.shotId===targetShotId)
  const rootSource=(value:string)=>patch({held:false,selected:value,from:'',to:'',label:'',notes:'',base:undefined,queryEvidence:undefined,id:crypto.randomUUID()})
  function patch(fields:Partial<Draft>){requestSequence.current++;setDraft(value=>({...value,...fields}))}
  function preserved(hit:Hit):Partial<Draft>{
    const changed=label!==queryEvidence?.query||!!notes||from!==hit.start||to!==hit.end||decision!=='INTEREST'
    return {selected:'',from:changed?from:'',to:changed?to:'',label:changed?label:'',held:changed,queryEvidence:undefined}
  }
  useEffect(()=>{
    if(!scope)return
    const value=derived ? {...draft,...preserved(derived.hit)} : draft
    if(derived&&!value.held)return
    try{localStorage.setItem(scope,JSON.stringify(value))}catch{/* Keep the in-memory draft. */}
  },[draft,scope,derived])
  useLayoutEffect(()=>()=>{generation.current++;pending.current?.abort();requestSequence.current++;mutation.current++},[])
  function retire(reason=''){
    generation.current++
    pending.current?.abort()
    display(undefined);setIssue(reason)
    if(derived){
      const hit=derived.hit
      derive(undefined);setFrames([]);at(0);showCuts([])
      patch(preserved(hit))
    }
  }
  const authorized=(pin:Mark['source'])=>options.filter(o=>sourceKey(o.source)===sourceKey(pin)).length===1
  const validMark=(m:Match)=>matches.includes(m)&&authorized(m.mark.source)
  const active=!draft.held&&(!derived||derived.visit===generation.current&&lastSearch?.matches.includes(derived.hit))
  const currentMark=!base||matches.some(m=>m.pin.assetId===base.pin.assetId&&m.pin.version===base.pin.version&&
    m.pin.contentDigest===base.pin.contentDigest&&sameMark(m.mark,base.mark))
  async function semanticSearch(){
    retire()
    const visit=generation.current,search=prompt.trim()
    if(!search)return
    const controller=new AbortController()
    pending.current=controller
    try{
      const raw=await sessionBoundRequest(c=>versionlessApi.get(root+'/source-search',{...c,params:{query:search}}),controller.signal)
      if(visit!==generation.current)return
      const result=searchResult.parse(raw)
      const ranked=['LOW_CONFIDENCE','RELATIVE_PEAKS'].includes(result.availability)
      if(!ranked){
        const known=['NO_MATCH','UNAUTHORIZED_QUERY','UNANALYSED','EMPTY','SOURCE_UNAVAILABLE','ANALYSIS_UNCERTAIN','ANALYSIS_FAILED']
        setIssue(known.includes(result.availability)?result.availability:'failed')
        return
      }
      if((result.availability==='RELATIVE_PEAKS')!==result.matches.some(h=>h.evidence==='RELATIVE_PEAK'))throw Error()
      if(result.queryDigest!==await digest(search)||result.method!=='multilingual-clip-cosine.v1'
        ||result.indexVersion!=='multilingual-clip.frames.v2'||result.decisionPolicy!=='distinct-mmr.v2'
        ||result.eventPresence!=='UNCALIBRATED'||!result.matches.length
        ||!result.matches.every(h=>authorized(h.source)&&validHit(h))
        ||!result.matches.every(h=>evidenceSchema.safeParse(evidence(result,search,h)).success))throw Error()
      if(visit!==generation.current)return
      display({...result,query:search,visit});setIssue(result.availability)
    }catch{if(visit===generation.current)retire('failed')}
  }
  const invalidate=useRef(retire)
  useLayoutEffect(()=>{invalidate.current=retire})
  async function inspect(p:Mark['source'],signal:AbortSignal,hit?:Hit) {
    const raw=await sessionBoundRequest(c=>versionlessApi.get(root+'/source-media/'+encodeURIComponent(p.artifactId)+'/inspection',
      {...c,params:{contentDigest:p.contentDigest,streamId:p.streamId}}),signal)
    const result=pinSchema.extend({observation:observation.nullable()}).parse(raw)
    const o=result.observation
    if(sourceKey(result)!==sourceKey(p)||!o||hit&&(o.nativeTimeBase!==hit.timeBase||o.commonOrigin!==hit.commonOrigin))throw Error()
    return o.samples.map(s=>({pts:s.pts,start:interval(BigInt(s.pts),o.nativeTimeBase,o.commonOrigin),
      end:interval(BigInt(s.pts)+BigInt(s.units),o.nativeTimeBase,o.commonOrigin)}))
  }
  async function locate(hit:Hit) {
    if(!lastSearch?.matches.includes(hit)||!authorized(hit.source)||editing||saving)return
    const visit=generation.current
    if(lastSearch.visit!==visit)return
    const draftVersion=requestSequence.current, controller=new AbortController()
    pending.current?.abort()
    pending.current=controller
    // Edits forbid filling the draft. They cannot dismiss a current refusal.
    const ownsInspection=()=>pending.current===controller&&!controller.signal.aborted&&visit===generation.current
    try{
      const listed=await inspect(hit.source,controller.signal,hit)
      if(!ownsInspection())return
      const i=listed.findIndex(f=>f.pts===hit.nativePts)
      if(i<0||listed[i].start!==hit.start||listed[i].end!==hit.end||listed.filter(f=>f.pts===hit.nativePts).length!==1)throw Error()
      if(draftVersion!==requestSequence.current)return
      derive({visit,hit});setFrames(listed);at(i);showCuts([])
      patch({selected:sourceKey(hit.source),from:hit.start,to:hit.end,label:lastSearch.query,decision:'INTEREST',
        queryEvidence:evidence(lastSearch,lastSearch.query,hit),base:undefined,id:crypto.randomUUID()})
    }catch{
      if(!ownsInspection())return
      frameRequest.current?.abort()
      setFrames([]);at(0);showCuts([]);say('')
      invalidate.current('failed')
    }
  }
  useEffect(()=>{
    if(derived)return
    const abort=new AbortController(),visit=generation.current
    setFrames([]);at(0);showCuts([])
    frameRequest.current=abort
    if(option)void inspect(option.source,abort.signal).then(listed=>{
      if(!abort.signal.aborted)setFrames(listed)
    }).catch(()=>{if(!abort.signal.aborted&&visit===generation.current)invalidate.current('failed')})
    return ()=>abort.abort()
  },[root,option,derived])
  useEffect(()=>{
    const abort=new AbortController(),visit=generation.current
    setMatches([])
    void sessionBoundRequest(c=>versionlessApi.get(root+'/source-interest',{...c,params:{query}}),abort.signal)
      .then(r=>{if(!abort.signal.aborted)setMatches(match.array().parse(r))}).catch(e=>{if(!abort.signal.aborted&&visit===generation.current){invalidate.current('failed');say(message(e))}})
    return ()=>abort.abort()
  },[root,query,refresh])
  function clear(){retire();patch({...initial,held:false,base:undefined,queryEvidence:undefined,id:crypto.randomUUID(),selected:derived?'':selected,targetShotId,targetOccurrenceId,query})}
  function open(m:Match){
    if(!validMark(m)||editing||saving)return
    retire()
    patch({held:false,id:m.pin.assetId,selected:sourceKey(m.mark.source),base:m,from:m.mark.start,to:m.mark.end,label:m.mark.label,
      notes:m.mark.notes,decision:m.mark.decision,queryEvidence:m.mark.queryEvidence??undefined})
  }
  async function remove(){
    if(!base||!currentMark||!sameSource||editing||saving)return
    const pin=base.pin,seq=++requestSequence.current
    const token=++mutation.current
    busy(true)
    try{
      await sessionBoundRequest(c=>versionlessApi.delete(root+'/source-interest/'+pin.assetId,
        {...c,params:{version:pin.version,digest:pin.contentDigest}}))
      if(seq!==requestSequence.current)return
      clear();reload(v=>v+1);say('Removed source mark from current results.')
    }catch(e){if(seq===requestSequence.current){invalidate.current('failed');say(message(e))}}
    finally{if(token===mutation.current)busy(false)}
  }
  async function save(){
    if(derived&&derived.visit!==generation.current)return
    if(saving||draft.held||!option||!sameSource||excluded||!currentMark||!active||!editing||!label||!within(from,to)||within(to,from))return
    const seq=++requestSequence.current
    const token=++mutation.current
    busy(true)
    try{
      const value:Mark={source:option.source,start:from,end:to,decision,label,notes,...(queryEvidence?{queryEvidence}: {})}
      const pin=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/source-interest/'+id+'/versions',{prior:base?.pin??null,mark:value},c)))
      if(seq!==requestSequence.current)return
      derive(undefined);display(undefined);generation.current++;setIssue('')
      patch({base:{pin,mark:value,mechanism:'MANUAL_BROWSE',matchedTerms:[]}});say('Saved mark v'+pin.version);reload(v=>v+1)
    }catch(e){if(seq===requestSequence.current){invalidate.current('failed');say(message(e))}}finally{if(token===mutation.current)busy(false)}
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
    }catch(e){if(seq===requestSequence.current){invalidate.current('failed');say(message(e))}}finally{if(token===mutation.current)busy(false)}
  }
  const editing=draft.held|| (base ? from!==base.mark.start||to!==base.mark.end||label!==base.mark.label||notes!==base.mark.notes||decision!==base.mark.decision||
    JSON.stringify(queryEvidence??null)!==JSON.stringify(base.mark.queryEvidence??null) : Boolean(from||to||label||notes||queryEvidence))
  function evidence(result:Search,query:string,hit:Hit){
    return {query,queryDigest:result.queryDigest!,indexDigest:result.indexDigest!,
      method:'multilingual-clip-cosine.v1',indexVersion:result.indexVersion!,
      decisionPolicy:result.decisionPolicy!,textModelRevision:result.textModelRevision!,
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
    {draft.held&&<p role="alert">{t('timeline.search.held')}</p>}
    {selected&&!sameSource&&<p role="alert">Original source or stream unavailable. Reopen the original project media.</p>}
    {queryEvidence&&<div>{excluded&&<p role="alert">Selection excludes the observed frame [{queryEvidence.frameStart}, {queryEvidence.frameEnd}). Restore both boundaries or explicitly convert.</p>}
      <button onClick={()=>{derive(undefined);patch({queryEvidence:undefined})}}>Convert to manual mark</button></div>}
    <button disabled={!currentMark||!active||!sameSource||Boolean(excluded)||!editing||!label||!from||!to||seconds(to)<=seconds(from)} onClick={()=>void save()}>Save source mark</button>
    {base&&<button disabled={editing||!sameSource||!currentMark} onClick={()=>void remove()}>Remove saved mark</button>}
    <button onClick={clear}>{editing?'Discard mark draft':'New mark'}</button>
    {queryEvidence&&<p>Mark pins query “{queryEvidence.query}” · {queryEvidence.indexVersion} · text model {queryEvidence.textModelRevision.slice(0,12)} · PTS {queryEvidence.nativePts} · frame {queryEvidence.rgbSha256.slice(0,12)}</p>}
    <label>Search analyzed frames by prompt <input value={prompt} maxLength={300} onChange={e=>{retire();setPrompt(e.target.value)}}/></label>
    <button disabled={!prompt.trim()} onClick={()=>void semanticSearch()}>Find semantic matches</button>
    {issue&&<p role="status">{t('timeline.search.'+issue)}</p>}
    {lastSearch&&<p>{lastSearch.query} · {lastSearch.availability} · {lastSearch.indexVersion} · {lastSearch.queryDigest?.slice(0,12)}</p>}
    <ul>{lastSearch?.matches.map(h=><li key={sourceKey(h.source)+'-'+h.nativePts}><button disabled={editing} onClick={()=>void locate(h)}>Inspect PTS {h.nativePts} · [{h.start}, {h.end}) · cosine {h.cosine.toFixed(3)} · {h.evidence==='RELATIVE_PEAK'?'Relative peak':h.evidence==='WEAK'?'Weak candidate':'Historical score'} · relative z {h.confidenceZ.toFixed(2)}</button></li>)}</ul>
    <label>Find marked intervals by keyword <input value={query} onChange={e=>patch({query:e.target.value})}/></label>
    {promote&&<section><label>Target shot <select value={targetShotId} onChange={e=>patch({targetShotId:e.target.value,targetOccurrenceId:''})}>
      <option value="">Select the intended shot</option>{targets.map(t=><option key={t.shotId} value={t.shotId}>{t.label} · {t.shotId}</option>)}</select></label>
      <label>Target occurrence <select value={targetOccurrenceId} onChange={e=>patch({targetOccurrenceId:e.target.value})}>
        <option value="">Select the exact occurrence</option>{target?.occurrences.map(o=><option key={o.id} value={o.id}>{o.label} · {o.id}</option>)}</select></label></section>}
    <ul>{matches.map(m=><li key={m.pin.assetId+'/'+m.pin.version}>
      <button disabled={editing||!validMark(m)} onClick={()=>open(m)}>{m.mark.label} · {m.mark.decision} · [{m.mark.start}, {m.mark.end})</button>
      {' '+m.mechanism+' '+m.matchedTerms.join(', ')}
      {m.mark.decision==='INTEREST'&&promote&&<button disabled={!targetShotId||!targetOccurrenceId||editing||!validMark(m)}
        onClick={()=>{if(validMark(m)&&!editing&&target?.occurrences.some(o=>o.id===targetOccurrenceId))promote(m,targetShotId,targetOccurrenceId)}}>Add exact marked interval to this shot and occurrence</button>}</li>)}</ul>
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
