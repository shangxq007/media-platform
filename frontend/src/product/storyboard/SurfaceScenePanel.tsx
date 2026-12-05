import { useEffect, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { CameraPin } from '../../api/camera-assets'
import { message } from './AssemblyPanel'
import { BoardImage } from './BoardPreview'

const summary=z.object({title:z.string(),pin:cameraPin})
const delivery=z.object({runId:z.string(),status:z.string(),proposed:z.object({artifactId:z.string(),contentDigest:z.string(),mediaStreamId:z.string()}).nullish(),
  request:z.object({pass:z.string(),cameraPreview:z.object({source:z.object({motionVersion:cameraPin}),surface:z.object({pin:cameraPin}).nullish()}).nullish()})})
type Result=z.infer<typeof delivery>
const same=(a?:CameraPin,b?:CameraPin)=>!!a&&!!b&&a.assetId===b.assetId&&a.version===b.version&&a.contentDigest===b.contentDigest
export function SurfaceScenePanel({tenant,project,motion,attach}:{tenant:string;project:string;motion:CameraPin;
  attach?:(run:string,source:Source,label:string)=>void}) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const scenes=root+'/surface-scenes'
  const [rows,setRows]=useState<z.infer<typeof summary>[]>([]),[selected,setSelected]=useState<CameraPin>()
  const [text,edit]=useState(''),[saved,setSaved]=useState(''),[notice,say]=useState(''),[busy,working]=useState(false)
  const [results,setResults]=useState<Result[]>([]),[pass,setPass]=useState<'PREVIS'|'FINAL'>('PREVIS')
  const newId=useRef<string>(crypto.randomUUID()),keys=useRef(new Map<string,string>())
  const dirty=text!==saved
  async function refresh(){
    const response=await sessionBoundRequest(c=>versionlessApi.get(scenes,c));setRows(summary.array().parse(response))
  }
  useEffect(()=>{const stop=new AbortController()
    void sessionBoundRequest(c=>versionlessApi.get(scenes,c),stop.signal).then(r=>setRows(summary.array().parse(r)))
      .catch(e=>{if(!stop.signal.aborted)say(message(e))})
    return ()=>stop.abort()
  },[scenes])
  async function action(fn:()=>Promise<void>){
    working(true);try{await fn()}catch(e){say(message(e))}finally{working(false)}
  }
  async function choose(pin?:CameraPin){
    if(!pin){setSelected(undefined);newId.current=crypto.randomUUID();edit('');setSaved('');setResults([]);return}
    const r=await sessionBoundRequest(c=>versionlessApi.get(scenes+'/'+pin.assetId+'/versions/'+pin.version,
      {...c,params:{digest:pin.contentDigest}}))
    const value=JSON.stringify(r,null,2);setSelected(pin);edit(value);setSaved(value);setResults([])
  }
  async function save(){
    const id=selected?.assetId??newId.current
    const p=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(scenes+'/'+id+'/versions',JSON.parse(text),
      {...c,params:{priorVersion:selected?.version??0}})))
    setSelected(p);setSaved(text);setResults([]);say('Saved scene v'+p.version);await refresh()
  }
  async function produce(){
    if(!selected)return
    const body={scene:selected,motion,pass},fingerprint=JSON.stringify(body)
    const key=keys.current.get(fingerprint)??crypto.randomUUID();keys.current.set(fingerprint,key)
    const r=z.object({runId:z.string().uuid()}).parse(await sessionBoundRequest(c=>versionlessApi.post(scenes+'/production',body,{...c,headers:{'Idempotency-Key':key}})))
    say('Production admitted · '+r.runId)
  }
  async function deliveries(){
    const r=await sessionBoundRequest(c=>versionlessApi.get(root+'/shot-deliveries',c))
    setResults(z.object({deliveries:delivery.array()}).parse(r).deliveries.filter(d=>
      same(d.request.cameraPreview?.surface?.pin,selected)&&same(d.request.cameraPreview?.source.motionVersion,motion)))
  }
  return <details><summary>Scene surfaces and conventional rendering</summary>
    <fieldset disabled={busy}><label>Scene version <select disabled={dirty} value={selected?.assetId??''} onChange={e=>{
      const next=rows.find(r=>r.pin.assetId===e.target.value);void action(()=>choose(next?.pin))}}>
      <option value="">New scene</option>{rows.map(r=><option key={r.pin.assetId} value={r.pin.assetId}>{r.title} · v{r.pin.version}</option>)}</select></label>
    <label>Import scene JSON <input type="file" accept=".json" onChange={e=>{const f=e.target.files?.[0];if(f)void action(async()=>{
      if(f.size>1_000_000)throw Error('Scene file exceeds 1 MB');edit(await f.text())})}}/></label>
    <label>Meshes, instances and materials <textarea rows={8} value={text} onChange={e=>edit(e.target.value)}/></label>
    <button disabled={!dirty} onClick={()=>void action(save)}>Save scene version</button>
    <button disabled={!dirty} onClick={()=>edit(saved)}>Discard scene draft</button>
    <p>Camera v{motion.version} · {motion.contentDigest.slice(0,12)}</p>
    <label>Surface pass <select value={pass} onChange={e=>setPass(e.target.value as typeof pass)}><option value="PREVIS">White model</option><option value="FINAL">Shaded</option></select></label>
    <button disabled={!selected||dirty} onClick={()=>void action(produce)}>Produce scene footage</button>
    <button disabled={!selected||dirty} onClick={()=>void action(deliveries)}>Inspect scene deliveries</button>
    {results.map(r=>{
      const p=r.proposed,source=p&&{artifactId:p.artifactId,contentDigest:p.contentDigest,streamId:p.mediaStreamId}
      return <section key={r.runId}><p>{r.request.pass} · {r.status} · {r.runId}</p>{source&&<>
        <BoardImage tenant={tenant} project={project} source={source} still={false} playing/>
        <button disabled={!attach} onClick={()=>attach?.(r.runId,source,r.request.pass==='FINAL'?'Shaded scene':'White model')}>Add scene result to shot draft</button></>}</section>})}
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
