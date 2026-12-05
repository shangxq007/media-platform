import { useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { CameraPin } from '../../api/camera-assets'
import { BoardImage } from './BoardPreview'
import { message } from './AssemblyPanel'

const preview=z.object({requestDigest:z.string(),eligible:z.boolean(),reason:z.string(),cameraControl:z.string(),
  destination:z.string(),requestedFrames:z.number()})
const output=z.object({runId:z.string(),status:z.string(),proposed:z.object({artifactId:z.string(),contentDigest:z.string(),mediaStreamId:z.string()}).nullish(),
  request:z.object({generation:z.object({admission:z.object({request:z.object({motion:cameraPin,modality:z.enum(['IMAGE','VIDEO'])})})}).nullish()})})
type Props={tenant:string;project:string;motion:CameraPin;images:{name:string;pin:Source}[]}
export function GenerationPanel({tenant,project,motion,images}:Props) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const [mode,choose]=useState<'IMAGE'|'VIDEO'>('IMAGE'),[prompt,edit]=useState(''),[negative,avoid]=useState('')
  const [reference,selectReference]=useState(''),[rights,setRights]=useState(''),[seed,setSeed]=useState('1')
  const [busy,setBusy]=useState(false),[notice,say]=useState(''),[rows,setRows]=useState<z.infer<typeof output>[]>([])
  const [review,reviewed]=useState<{key:string;data:z.infer<typeof preview>}>()
  const id=useRef({key:'',id:''})
  const pin=images.find(i=>i.pin.artifactId===reference)?.pin
  const request={motion,modality:mode,prompt,negative,control:'APPROXIMATE_FRAMING',width:mode==='IMAGE'?512:320,height:mode==='IMAGE'?288:192,
    frames:mode==='IMAGE'?1:17,inputRights:rights,reference:mode==='IMAGE'&&pin?{artifactId:pin.artifactId,contentDigest:pin.contentDigest,mediaStreamId:pin.streamId}:null}
  const key=JSON.stringify([request,seed]),inspection=review?.key===key?review.data:undefined
  async function act(fn:()=>Promise<void>){
    setBusy(true);try{await fn()}catch(e){say(message(e))}finally{setBusy(false)}
  }
  async function inspect(){
    const p=preview.parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/preview',request,c)))
    reviewed({key,data:p});say(p.reason)
  }
  async function launch(){
    if(!inspection?.eligible)return
    if(id.current.key!==key)id.current={key,id:crypto.randomUUID()}
    const r=z.object({runId:z.string()}).parse(await sessionBoundRequest(c=>versionlessApi.post(root+'/shot-generation/runs',
      {resultId:id.current.id,seed:Number(seed),request},c)))
    say('Accepted result '+id.current.id+' · run '+r.runId)
  }
  async function refresh(){
    const r=z.object({deliveries:output.array()}).parse(await sessionBoundRequest(c=>versionlessApi.get(root+'/shot-deliveries',c)))
    setRows(r.deliveries.filter(v=>{const m=v.request.generation?.admission.request.motion
      return m?.assetId===motion.assetId&&m.version===motion.version&&m.contentDigest===motion.contentDigest}))
  }
  return <details><summary>Generate shot alternatives</summary><fieldset disabled={busy}>
    <label>Result <select value={mode} onChange={e=>choose(e.target.value as typeof mode)}><option value="IMAGE">Still image</option><option value="VIDEO">Moving image</option></select></label>
    {mode==='IMAGE'&&<label>Conditioning image <select value={reference} onChange={e=>selectReference(e.target.value)}>
      <option value="">Select a reference</option>{images.map(i=><option key={i.pin.artifactId} value={i.pin.artifactId}>{i.name}</option>)}</select></label>}
    <label>Prompt <textarea value={prompt} maxLength={1800} onChange={e=>edit(e.target.value)}/></label>
    <label>Negative prompt <input value={negative} maxLength={1800} onChange={e=>avoid(e.target.value)}/></label>
    <label>Input rights reference <input value={rights} onChange={e=>setRights(e.target.value)}/></label>
    <label>Alternative seed <input type="number" min="0" value={seed} onChange={e=>setSeed(e.target.value)}/></label>
    <p>{request.width} × {request.height} · {mode==='IMAGE'?'one still, placement duration chosen in editor':'17 generated frames at 8 fps, text conditioning'} · approximate framing</p>
    <button disabled={!prompt||!rights||mode==='IMAGE'&&!pin||!/^\d{1,12}$/.test(seed)} onClick={()=>void act(inspect)}>Preview generation inputs</button>
    {inspection&&<p>{inspection.destination} · {inspection.cameraControl} · {inspection.requestDigest}</p>}
    <button disabled={!inspection?.eligible} onClick={()=>void act(launch)}>Start reviewed generation</button>
    <button onClick={()=>void act(refresh)}>Refresh alternatives</button>
    {rows.map(r=><section key={r.runId}><p>{r.request.generation!.admission.request.modality} · {r.status} · {r.runId}</p>
      {r.proposed&&<BoardImage tenant={tenant} project={project} source={{...r.proposed,streamId:r.proposed.mediaStreamId}}
        still={r.request.generation!.admission.request.modality==='IMAGE'} playing/>}</section>)}
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
