import { useEffect, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'
import { isRecord, useProjectDraft } from './projectDraft'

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
export function GenerationPanel({tenant,project,shotId,motion,duration,images,occurrences,attachStill}:Props) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const scope='media-platform:shot-generation:v2:'+tenant+':'+project+':'+shotId+':'+motion.contentDigest
  const [draft,setDraft]=useProjectDraft(scope,initial,validDraft)
  const {mode,prompt,negative,reference,rights,seed,occurrenceId}=draft
  const [busy,setBusy]=useState(false),[notice,say]=useState(''),[rows,setRows]=useState<z.infer<typeof output>[]>([])
  const [states,setStates]=useState<Record<string,string>>({})
  const [review,reviewed]=useState<{key:string;data:z.infer<typeof preview>}>()
  const pin=images.find(i=>i.pin.artifactId===reference)?.pin
  const request={motion,modality:mode,prompt,negative,control:'APPROXIMATE_FRAMING',width:mode==='IMAGE'?512:320,height:mode==='IMAGE'?288:192,
    frames:mode==='IMAGE'?1:17,inputRights:rights,seed:Number(seed),reference:mode==='IMAGE'&&pin?{artifactId:pin.artifactId,contentDigest:pin.contentDigest,mediaStreamId:pin.streamId}:null}
  const key=JSON.stringify([request,seed]),inspection=review?.key===key?review.data:undefined
  async function act(fn:()=>Promise<void>){setBusy(true);try{await fn()}catch(e){say(message(e))}finally{setBusy(false)}}
  async function inspect(){
    const p=preview.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/preview',request,c)))
    reviewed({key,data:p});say(p.reason)
  }
  async function launch(){
    if(!inspection?.eligible)return
    const bytes=new Uint8Array(await crypto.subtle.digest('SHA-256',new TextEncoder().encode(tenant+'\n'+project+'\n'+inspection.requestDigest))).slice(0,16)
    bytes[6]=(bytes[6]&0x0f)|0x50;bytes[8]=(bytes[8]&0x3f)|0x80
    const hex=Array.from(bytes,v=>v.toString(16).padStart(2,'0')).join('')
    const resultId=`${hex.slice(0,8)}-${hex.slice(8,12)}-${hex.slice(12,16)}-${hex.slice(16,20)}-${hex.slice(20)}`
    const r=z.object({runId:z.string()}).parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/runs',
      {resultId,seed:Number(seed),request},{...c,headers:{...c.headers,'If-Match':'"'+inspection.requestDigest+'"'}})))
    say('Accepted result '+resultId+' · run '+r.runId)
    await refresh()
  }
  async function refresh(){
    const r=z.object({deliveries:output.array()}).parse(await sessionBoundRequest(c=>versionlessApi.get(root+'/shot-deliveries',c)))
    const matching=r.deliveries.filter(v=>{const m=v.request.generation?.admission.request.motion
      return m?.assetId===motion.assetId&&m.version===motion.version&&m.contentDigest===motion.contentDigest})
    setRows(matching)
    const latest:Record<string,string>={}
    await Promise.all(matching.flatMap(v=>{
      const generation=v.request.generation
      if(!generation)return []
      return [sessionBoundRequest(c=>versionlessApi.get(root+'/shot-generation/results/'+encodeURIComponent(generation.admission.resultId),c))
        .then(value=>{const status=z.object({state:z.string()}).parse(value);latest[generation.admission.resultId]=status.state})
        .catch(()=>{latest[generation.admission.resultId]='STATUS_UNAVAILABLE'})]
    }))
    setStates(latest)
  }
  async function cancel(resultId:string){
    const r=z.object({state:z.string(),cancellationRequested:z.boolean()}).parse(
      await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/results/'+encodeURIComponent(resultId)+'/cancel',{},c)))
    say('Generation state: '+r.state+(r.cancellationRequested?' · cancellation requested':' · publication has already won the race'))
    await refresh()
  }
  useEffect(()=>{
    let live=true
    const update=()=>{if(live)void refresh().catch(e=>say(message(e)))}
    update();const timer=window.setInterval(update,3000)
    return ()=>{live=false;window.clearInterval(timer)}
  },[root,motion.assetId,motion.version,motion.contentDigest])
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
    <button disabled={!prompt||!rights||mode==='IMAGE'&&!pin||!/^[0-9]{1,12}$/.test(seed)} onClick={()=>void act(inspect)}>Preview generation inputs</button>
    {inspection&&<p>{inspection.capabilityVersion} · {inspection.destination} · {inspection.cameraControl} · profile {inspection.profileDigest}
      · {inspection.requestedFrames} frame(s) · max {inspection.maxOutputBytes} bytes · estimated external cost {inspection.estimatedExternalCostCents}¢
      · authorized attempts {inspection.maximumAttempts} · {inspection.reason}</p>}
    <button disabled={!inspection?.eligible} onClick={()=>void act(launch)}>Start reviewed generation</button>
    <button onClick={()=>void act(refresh)}>Refresh alternatives</button>
    {rows.map(r=>{
      const generation=r.request.generation!,resultId=generation.admission.resultId
      const image=r.proposed&&{artifactId:r.proposed.artifactId,contentDigest:r.proposed.contentDigest,streamId:r.proposed.mediaStreamId}
      return <section key={r.runId}><p>{generation.admission.request.modality} · seed {generation.admission.seed} · {states[resultId]??r.status} · {r.runId}</p>
        {image&&<><BoardImage tenant={tenant} project={project} source={image} still={generation.admission.request.modality==='IMAGE'} playing/>
          {generation.admission.request.modality==='IMAGE'&&attachStill&&<>
            <label>Attach this still to occurrence <select value={occurrenceId} onChange={e=>setDraft(d=>({...d,occurrenceId:e.target.value}))}>
              <option value="">Choose exact shot occurrence</option>{occurrences.map(o=><option key={o.id} value={o.id}>{o.label} · {o.id}</option>)}</select></label>
            <button disabled={!occurrenceId||!occurrences.some(o=>o.id===occurrenceId)} onClick={()=>attachStill(r,occurrenceId)}>Select this generated alternative for occurrence</button></>}
        </>}
        <button onClick={()=>void act(()=>cancel(resultId))}>Cancel or inspect cancellation</button></section>
    })}
    <button onClick={()=>setDraft(initial)}>Discard saved generation draft</button>
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
