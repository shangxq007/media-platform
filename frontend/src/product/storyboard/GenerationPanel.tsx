import { useTranslation } from '../../localization'
import { mediaActor } from '../../api/source-representations'
import { subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { useEffect, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'
import { isRecord, useProjectDraft } from './projectDraft'

const denied=(e:unknown)=>[401,403].includes((e as {response?:{status:number}})?.response?.status ?? 0)
const preview=z.object({requestDigest:z.string(),eligible:z.boolean(),reason:z.string(),cameraControl:z.string(),
  destination:z.string(),requestedFrames:z.number(),seed:z.number().nullable(),capabilityVersion:z.string().nullable(),
  profileDigest:z.string().nullable(),maxOutputBytes:z.number(),estimatedExternalCostCents:z.number(),maximumAttempts:z.number()})
const generation=z.object({admission:z.object({resultId:z.string(),seed:z.number(),request:z.object({motion:cameraPin,modality:z.enum(['IMAGE','VIDEO'])}).passthrough()}),
  effective:z.any(),requestDigest:z.string(),capabilityVersion:z.string(),profileDigest:z.string(),maximumAttempts:z.number().int()})
const output=z.object({runId:z.string(),status:z.string(),proposed:z.object({artifactId:z.string(),contentDigest:z.string(),mediaStreamId:z.string()}).nullish(),
  request:z.object({generation:generation.nullish()})})
type Draft={mode:'IMAGE'|'VIDEO';prompt:string;negative:string;reference:string;rights:string;seed:string;occurrenceId:string}
const initial:Draft={mode:'IMAGE',prompt:'',negative:'',reference:'',rights:'',seed:'1',occurrenceId:''}
function validDraft(value:unknown):value is Draft {
  return isRecord(value)&&['IMAGE','VIDEO'].includes(String(value.mode))&&typeof value.prompt==='string'
    &&typeof value.negative==='string'&&typeof value.reference==='string'&&typeof value.rights==='string'&&typeof value.seed==='string'
    &&typeof value.occurrenceId==='string'
}
type Props={tenant:string;project:string;shotId:string;motion: z.infer<typeof cameraPin>;duration:string|null|undefined;
  images:{name:string;pin:Source}[];occurrences:{id:string;label:string}[];
  attachStill?:(delivery:z.infer<typeof output>,occurrenceId:string)=>void}
export function GenerationPanel(props:Props) {
  const [session,identify]=useState<{tenant:string;actor:string}>()
  useEffect(()=>{
    const controller=new AbortController()
    const retire=()=>{controller.abort();identify(undefined)}
    const unsubscribe=subscribeOidcSessionRetirement(retire)
    void mediaActor(props.tenant,controller.signal).then(actor=>{
      if(!controller.signal.aborted)identify({tenant:props.tenant,actor})
    }).catch(()=>{if(!controller.signal.aborted)identify(undefined)})
    return ()=>{unsubscribe();controller.abort()}
  },[props.tenant])
  if(!session||session.tenant!==props.tenant)return null
  const scope=JSON.stringify([session.actor,props.tenant,props.project,props.shotId,props.motion.assetId,props.motion.version,props.motion.contentDigest])
  return <Alternatives key={scope} {...props} scope={'media-platform:shot-generation:v3:'+scope}/>
}
function Alternatives({tenant,project,shotId,motion,duration,images,occurrences,attachStill,scope}:Props & {scope:string}) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const zh=useTranslation().locale.startsWith('zh')
  const [quality,report]=useState<'loading'|'ready'|'denied'|'unavailable'|'expired'>('loading')
  const authority=useRef(0)
  const refreshNow=useRef<()=>void>(()=>{})
  const refresh=async()=>refreshNow.current()
  const [draft,setDraft]=useProjectDraft(scope,initial,validDraft)
  const {mode,prompt,negative,reference,rights,seed,occurrenceId}=draft
  const [busy,setBusy]=useState(false),[notice,say]=useState(''),[rows,setRows]=useState<z.infer<typeof output>[]>([])
  // A refresh suspends selection, not a still-authorized transfer of the identical bytes.
  const [published,remember]=useState<Record<string,string>>({})
  const mediaKey=(row:z.infer<typeof output>)=>JSON.stringify([row.runId,row.proposed,row.request.generation?.admission.request.modality])
  const [states,setStates]=useState<Record<string,string>>({})
  const [review,reviewed]=useState<{key:string;data:z.infer<typeof preview>}>()
  const pin=images.find(i=>i.pin.artifactId===reference)?.pin
  const request={motion,modality:mode,prompt,negative,control:'APPROXIMATE_FRAMING',width:mode==='IMAGE'?512:320,height:mode==='IMAGE'?288:192,
    frames:mode==='IMAGE'?1:17,inputRights:rights,seed:Number(seed),reference:mode==='IMAGE'&&pin?{artifactId:pin.artifactId,contentDigest:pin.contentDigest,mediaStreamId:pin.streamId}:null}
  const key=JSON.stringify([request,seed]),inspection=review?.key===key?review.data:undefined
  const refuse=useRef<()=>void>(()=>{})
  async function act(fn:(version:number)=>Promise<void>){
    const version=authority.current
    setBusy(true)
    try{await fn(version)}
    catch(e){
      if(denied(e))refuse.current()
      else if(authority.current===version)say(message(e))
    }finally{setBusy(false)}
  }
  async function inspect(){
    const version=authority.current
    const p=preview.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/preview',request,c)))
    if(version!==authority.current)return
    reviewed({key,data:p});say(p.reason)
  }
  async function launch(version:number){
    if(!inspection?.eligible)return
    const bytes=new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(tenant+'\n'+project+'\n'+inspection.requestDigest))).slice(0,16)
    bytes[6]=(bytes[6]&0x0f)|0x50;bytes[8]=(bytes[8]&0x3f)|0x80
    const hex=Array.from(bytes,v=>v.toString(16).padStart(2,'0')).join('')
    if(version!==authority.current)return
    const resultId=`${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`
    const r=z.object({runId:z.string()}).parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/runs',
      {resultId,seed:Number(seed),request},{...c,headers:{'If-Match':'"'+inspection.requestDigest+'"'}})))
    if(version!==authority.current)return
    say('Accepted result '+resultId+' · run '+r.runId)
    await refresh()
  }
  async function cancel(resultId:string,version:number){
    const r=z.object({state:z.string(),cancellationRequested:z.boolean()}).parse(
      await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/results/'+encodeURIComponent(resultId)+'/cancel',{},c)))
    if(version!==authority.current)return
    say('Generation state: '+r.state+(r.cancellationRequested?' · cancellation requested':' · publication has already won the race'))
    await refresh()
  }
  useEffect(()=>{
    const life=new AbortController()
    let active=false, queued=false, paused=false
    let pending:AbortController|undefined
    function invalidate(reason:'denied'|'expired'|'unavailable'){
      authority.current++
      paused=reason!=='unavailable'
      queued=false
      pending?.abort()
      setRows([]);remember({});setStates({});reviewed(undefined);say('')
      report(reason)
    }
    refuse.current=()=>invalidate('denied')
    async function update(manual=false) {
      if(life.signal.aborted || (paused&&!manual))return
      if(active&&!pending?.signal.aborted){queued ||= manual;return}
      active=true
      paused=false
      const round=new AbortController()
      pending=round
      const get=(path:string)=>sessionBoundRequest(c=>versionlessApi.get(root+path,c),
        AbortSignal.any([life.signal,round.signal,AbortSignal.timeout(15000)]))
      try {
        const [data,association]=await Promise.all([
          get('/shot-deliveries').then(value=>z.object({deliveries:output.array()}).parse(value)),
          get('/camera-assets/'+encodeURIComponent(motion.assetId)+'/versions/'+motion.version)
            .then(value=>z.object({pin:cameraPin,archived:z.boolean(),definition:z.object({
              shotMotion:z.object({shotId:z.string()}).nullish()})}).parse(value))
        ])
        if(life.signal.aborted||round.signal.aborted)return
        const exact=(m:Props['motion']|undefined)=>m?.assetId===motion.assetId&&m.version===motion.version&&m.contentDigest===motion.contentDigest
        if(!exact(association.pin)||association.archived||association.definition.shotMotion?.shotId!==shotId){
          invalidate('expired');return
        }
        const matching=data.deliveries.filter(v=>exact(v.request.generation?.admission.request.motion))
        remember(old=>Object.fromEntries(matching.flatMap(row=>{
          const id=row.request.generation!.admission.resultId
          return old[id]===mediaKey(row)&&row.status==='SUCCEEDED'?[[id,old[id]]]:[]
        })))
        setStates({});setRows(matching)
        report('ready')
        await Promise.all(matching.map(async row=>{
          const id=row.request.generation!.admission.resultId
          let status='STATUS_UNAVAILABLE'
          try {
            status=z.object({state:z.string()}).parse(await get('/shot-generation/results/'+encodeURIComponent(id))).state
          }catch(e){if(denied(e))throw e}
          if(!life.signal.aborted&&!round.signal.aborted){
            remember(old=>({...old,[id]:status==='PUBLISHED'?mediaKey(row):''}))
            setStates(old=>({...old,[id]:status}))
          }
        }))
      } catch(e) {
        if(!life.signal.aborted&&!round.signal.aborted)invalidate(denied(e)?'denied':'unavailable')
      } finally {
        if(pending===round){
          active=false
          if(queued&&!paused&&!life.signal.aborted){queued=false;void update()}
          else queued=false
        }
      }
    }
    refreshNow.current=()=>{void update(true)}
    void update()
    const timer=window.setInterval(()=>void update(),3000)
    return ()=>{authority.current++;life.abort();refuse.current=()=>{};refreshNow.current=()=>{};window.clearInterval(timer)}
  },[root,shotId,motion.assetId,motion.version,motion.contentDigest])
  const notices=zh?{loading:'正在读取候选',unavailable:'读取失败，请刷新重试',denied:'读取权限已失效，请恢复权限后刷新',expired:'镜头关联已失效',ready:'没有候选'}:
    {loading:'Loading alternatives',unavailable:'Unavailable. Refresh to retry.',denied:'Access denied. Restore access and refresh.',expired:'Shot association expired',ready:'No alternatives'}
  return <details><summary>Generate shot alternatives</summary><fieldset disabled={busy}>
    <label>Result <select value={mode} onChange={e=>setDraft(d=>({...d,mode:e.target.value as Draft['mode']}))}><option value="IMAGE">Still image</option><option value="VIDEO">Moving image</option></select></label>
    {mode==='IMAGE'&&<label>Conditioning image <select value={reference} onChange={e=>setDraft(d=>({...d,reference:e.target.value}))}>
      <option value="">Select a reference</option>{images.map(i=><option key={i.pin.artifactId} value={i.pin.artifactId}>{i.name}</option>)}</select></label>}
    <label>Prompt <textarea value={prompt} maxLength={1800} onChange={e=>setDraft(d=>({...d,prompt:e.target.value}))}/></label>
    <label>Negative prompt <input value={negative} maxLength={1800} onChange={e=>setDraft(d=>({...d,negative:e.target.value}))}/></label>
    <label>Input rights reference <input value={rights} onChange={e=>setDraft(d=>({...d,rights:e.target.value}))}/></label>
    <label>Alternative seed <input type="number" min="0" value={seed} onChange={e=>setDraft(d=>({...d,seed:e.target.value}))}/></label>
    <p>{request.width} × {request.height} · {mode==='IMAGE'?'one still, placement duration chosen in editor':'17 generated frames at 8 fps, text conditioning'} · approximate framing
      {duration?' · shot duration '+duration+' s':''}</p>
    <button disabled={quality!=='ready'||!prompt||!rights||mode==='IMAGE'&&!pin||!/^[0-9]{1,12}$/.test(seed)} onClick={()=>void act(inspect)}>Preview generation inputs</button>
    {inspection&&<p>{inspection.capabilityVersion} · {inspection.destination} · {inspection.cameraControl} · profile {inspection.profileDigest}
      · {inspection.requestedFrames} frame(s) · max {inspection.maxOutputBytes} bytes · estimated external cost {inspection.estimatedExternalCostCents}¢
      · authorized attempts {inspection.maximumAttempts} · {inspection.reason}</p>}
    <button disabled={!inspection?.eligible||quality!=='ready'} onClick={()=>void act(launch)}>Start reviewed generation</button>
    <button onClick={()=>void act(refresh)}>{zh?'刷新候选':'Refresh alternatives'}</button>
    {!rows.length&&<p role="status">{notices[quality]}</p>}
    {rows.length>0&&<p>Saved motion · {shotId}. To compare a delivered picture, open Source media in the editor and choose one placement.</p>}
    {rows.map(r=>{
      const generation=r.request.generation!,resultId=generation.admission.resultId
      const image=r.proposed&&{artifactId:r.proposed.artifactId,contentDigest:r.proposed.contentDigest,streamId:r.proposed.mediaStreamId}
      return <section key={r.runId}><p>{generation.admission.request.modality} · seed {generation.admission.seed} · {states[resultId]??(zh?'核对中':'Checking status')} · {r.runId}</p>
        {image&&published[resultId]===mediaKey(r)&&r.status==='SUCCEEDED'&&<><BoardImage tenant={tenant} project={project} source={image} still={generation.admission.request.modality==='IMAGE'} playing/>
          {states[resultId]==='PUBLISHED'&&generation.admission.request.modality==='IMAGE'&&attachStill&&<>
            <label>Attach this still to occurrence <select value={occurrenceId} onChange={e=>setDraft(d=>({...d,occurrenceId:e.target.value}))}>
              <option value="">Choose exact shot occurrence</option>{occurrences.map(o=><option key={o.id} value={o.id}>{o.label} · {o.id}</option>)}</select></label>
            <button disabled={!occurrenceId||!occurrences.some(o=>o.id===occurrenceId)} onClick={()=>attachStill(r,occurrenceId)}>Select this generated alternative for occurrence</button></>}
        </>}
        <button onClick={()=>void act(version=>cancel(resultId,version))}>Cancel or inspect cancellation</button></section>
    })}
    <button onClick={()=>setDraft(initial)}>Discard saved generation draft</button>
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
