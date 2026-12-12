import { useEffect, useRef, useState } from 'react'
import { z } from 'zod'
import { versionlessApi } from '../../api/app/versionless-api'
import { sessionBoundRequest } from '../../api/oidc-transport'
import { cameraPin, type Source } from '../../api/storyboards'
import type { CameraPin } from '../../api/camera-assets'
import { message } from './AssemblyPanel'
import { BoardImage } from './BoardPreview'
import { isRecord, useProjectDraft } from './projectDraft'

const summary=z.object({title:z.string(),pin:cameraPin})
const entry=z.object({title:z.string(),pin:cameraPin})
const environment=z.object({id:z.string(),name:z.string(),description:z.string(),surfaceScene:cameraPin.nullish()})
const delivery=z.object({runId:z.string(),status:z.string(),proposed:z.object({artifactId:z.string(),contentDigest:z.string(),mediaStreamId:z.string()}).nullish(),
  request:z.object({pass:z.string(),cameraPreview:z.object({source:z.object({motionVersion:cameraPin}),surface:z.object({pin:cameraPin}).nullish()}).nullish()})})
const manifest=z.object({setup:z.object({frameId:z.string(),scale:z.enum(['AUTHORED_METRIC','UNKNOWN_PHYSICAL_SCALE'])})})
const impactReport=z.object({sceneVersions:z.array(z.unknown()),storyboardVersions:z.array(z.unknown()),productionRuns:z.array(z.unknown()),timelineAdoptions:z.array(z.unknown())})
const meshExample={title:'Untitled mesh',importOrigin:'hand-authored:model-a',sourceUnit:'m',unitToMetres:1,
  geometry:{name:'Triangle',vertices:[{x:0,y:0,z:0},{x:1,y:0,z:0},{x:0,y:1,z:0}],triangles:[{a:0,b:1,c:2}]}}
const materialExample={title:'Untitled material',baseColor:'#7799aa',finish:'SOLID',lightingProfile:'lambert-ambient-0.34-diffuse-0.66-key(-0.4,0.8,0.7).v1'}
const format=(value:unknown)=>JSON.stringify(value,null,2)
const surfaceDraftSchema=z.object({sceneText:z.string(),sceneSaved:z.string(),selected:cameraPin.nullish(),meshPin:cameraPin.nullish(),materialPin:cameraPin.nullish(),
  meshEditPin:cameraPin.nullish(),materialEditPin:cameraPin.nullish(),meshText:z.string(),materialText:z.string(),environmentId:z.string(),pass:z.enum(['PREVIS','FINAL'])})
type SurfaceDraft=z.infer<typeof surfaceDraftSchema>
const initialSurfaceDraft:SurfaceDraft={sceneText:'',sceneSaved:'',selected:null,meshPin:null,materialPin:null,meshEditPin:null,materialEditPin:null,
  meshText:format(meshExample),materialText:format(materialExample),environmentId:'',pass:'PREVIS'}
type Result=z.infer<typeof delivery>
type Environment=z.infer<typeof environment>
const same=(a?:CameraPin,b?:CameraPin)=>!!a&&!!b&&a.assetId===b.assetId&&a.version===b.version&&a.contentDigest===b.contentDigest

export function SurfaceScenePanel({tenant,project,motion,environments,bindEnvironmentScene,attach}:{tenant:string;project:string;motion:CameraPin;
  environments:Environment[];bindEnvironmentScene:(environmentId:string,pin:CameraPin|null)=>void;
  attach?:(run:string,source:Source,label:string)=>void}) {
  const root='/tenants/'+encodeURIComponent(tenant)+'/projects/'+encodeURIComponent(project)
  const scenes=root+'/surface-scenes', meshes=root+'/surface-meshes', materials=root+'/surface-materials'
  const draftKey='media-platform:surface-scene:v1:'+tenant+':'+project+':'+motion.assetId+':'+motion.version+':'+motion.contentDigest
  const [localDraft,setLocalDraft]=useProjectDraft(draftKey,initialSurfaceDraft,
    (value:unknown):value is SurfaceDraft=>isRecord(value)&&surfaceDraftSchema.safeParse(value).success)
  const recovered=useRef(localDraft.sceneText!==localDraft.sceneSaved&&localDraft.sceneText.length>0)
  const [rows,setRows]=useState<z.infer<typeof summary>[]>([]),[meshRows,setMeshRows]=useState<z.infer<typeof entry>[]>([]),[materialRows,setMaterialRows]=useState<z.infer<typeof entry>[]>([])
  const [selected,setSelected]=useState<CameraPin|undefined>(localDraft.selected??undefined),[sceneVersions,setSceneVersions]=useState<z.infer<typeof entry>[]>([]),[sceneTemplate,setSceneTemplate]=useState('')
  const [meshVersions,setMeshVersions]=useState<z.infer<typeof entry>[]>([]),[materialVersions,setMaterialVersions]=useState<z.infer<typeof entry>[]>([])
  const [text,edit]=useState(localDraft.sceneText),[saved,setSaved]=useState(localDraft.sceneSaved),[notice,say]=useState(''),[busy,working]=useState(true)
  const [environmentId,setEnvironmentId]=useState(localDraft.environmentId||environments[0]?.id||''),[meshPin,setMeshPin]=useState<CameraPin|undefined>(localDraft.meshPin??undefined),[materialPin,setMaterialPin]=useState<CameraPin|undefined>(localDraft.materialPin??undefined)
  const [meshEditPin,setMeshEditPin]=useState<CameraPin|undefined>(localDraft.meshEditPin??undefined),[materialEditPin,setMaterialEditPin]=useState<CameraPin|undefined>(localDraft.materialEditPin??undefined)
  const [meshText,setMeshText]=useState(localDraft.meshText),[materialText,setMaterialText]=useState(localDraft.materialText),[impactText,setImpactText]=useState('')
  const [results,setResults]=useState<Result[]>([]),[pass,setPass]=useState<'PREVIS'|'FINAL'>(localDraft.pass)
  const newId=useRef<string>(crypto.randomUUID()),newMeshId=useRef<string>(crypto.randomUUID()),newMaterialId=useRef<string>(crypto.randomUUID())
  const keys=useRef(new Map<string,string>()),dirty=text!==saved
  useEffect(()=>setLocalDraft(current=>({...current,sceneText:text,sceneSaved:saved,selected:selected??null,meshPin:meshPin??null,
    materialPin:materialPin??null,meshEditPin:meshEditPin??null,materialEditPin:materialEditPin??null,meshText,materialText,environmentId,pass})),
    [text,saved,selected,meshPin,materialPin,meshEditPin,materialEditPin,meshText,materialText,environmentId,pass])

  async function refresh(){
    const [scenesValue,meshesValue,materialsValue]=await Promise.all([
      sessionBoundRequest(c=>versionlessApi.get(scenes,c)),sessionBoundRequest(c=>versionlessApi.get(meshes,c)),sessionBoundRequest(c=>versionlessApi.get(materials,c))])
    setRows(summary.array().parse(scenesValue));setMeshRows(entry.array().parse(meshesValue));setMaterialRows(entry.array().parse(materialsValue))
  }
  useEffect(()=>{const stop=new AbortController()
    void Promise.all([
      sessionBoundRequest(c=>versionlessApi.get(scenes,c),stop.signal),
      sessionBoundRequest(c=>versionlessApi.get(meshes,c),stop.signal),
      sessionBoundRequest(c=>versionlessApi.get(materials,c),stop.signal),
      sessionBoundRequest(c=>versionlessApi.get(root+'/camera-assets/'+motion.assetId+'/versions/'+motion.version+'/manifest',
        {...c,params:{digest:motion.contentDigest}}),stop.signal)])
      .then(([sceneValue,meshValue,materialValue,cameraValue])=>{
        setRows(summary.array().parse(sceneValue));setMeshRows(entry.array().parse(meshValue));setMaterialRows(entry.array().parse(materialValue))
        const camera=manifest.parse(cameraValue)
        const initial=format({title:'New scene',frameId:camera.setup.frameId,scale:camera.setup.scale,meshes:[],instances:[],reusableInstances:[]})
        setSceneTemplate(initial)
        if(!localDraft.sceneText){edit(initial);setSaved(initial)}
        else if(recovered.current)say('Recovered the unsaved scene draft for this camera version.')
      }).catch(e=>{if(!stop.signal.aborted)say(message(e))}).finally(()=>{if(!stop.signal.aborted)working(false)})
    return ()=>stop.abort()
  },[scenes,meshes,materials,root,motion.assetId,motion.version,motion.contentDigest])
  useEffect(()=>{if(!environments.some(item=>item.id===environmentId))setEnvironmentId(environments[0]?.id??'')},[environments,environmentId])
  async function action(fn:()=>Promise<void>){working(true);try{await fn()}catch(e){say(message(e))}finally{working(false)}}
  async function choose(pin?:CameraPin){
    if(!pin){setSelected(undefined);newId.current=crypto.randomUUID();setSceneVersions([]);setResults([])
      if(sceneTemplate){edit(sceneTemplate);setSaved(sceneTemplate)}return}
    const [value,history]=await Promise.all([
      sessionBoundRequest(c=>versionlessApi.get(scenes+'/'+pin.assetId+'/versions/'+pin.version,{...c,params:{digest:pin.contentDigest}})),
      sessionBoundRequest(c=>versionlessApi.get(scenes+'/'+pin.assetId+'/versions',c))])
    const body=format(value);setSelected(pin);setSceneVersions(entry.array().parse(history));edit(body);setSaved(body);setResults([])
  }
  async function saveScene(){
    const id=selected?.assetId??newId.current
    const pin=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(scenes+'/'+id+'/versions',JSON.parse(text),
      {...c,params:{priorVersion:selected?.version??0}})))
    setSelected(pin);setSaved(text);setResults([]);say('Saved scene v'+pin.version);await refresh()
  }
  async function saveAsset(kind:'mesh'|'material'){
    const isMesh=kind==='mesh',path=isMesh?meshes:materials,prior=isMesh?meshEditPin:materialEditPin,id=prior?.assetId??(isMesh?newMeshId.current:newMaterialId.current)
    const raw=isMesh?meshText:materialText
    const pin=cameraPin.parse(await sessionBoundRequest(c=>versionlessApi.post(path+'/'+id+'/versions',JSON.parse(raw),
      {...c,params:{priorVersion:prior?.version??0}})))
    const versionsValue=await sessionBoundRequest(c=>versionlessApi.get(path+'/'+pin.assetId+'/versions',c))
    if(isMesh){setMeshEditPin(pin);newMeshId.current=crypto.randomUUID();setMeshPin(pin);setMeshVersions(entry.array().parse(versionsValue));setMeshText(format(JSON.parse(raw)))}
    else{setMaterialEditPin(pin);newMaterialId.current=crypto.randomUUID();setMaterialPin(pin);setMaterialVersions(entry.array().parse(versionsValue));setMaterialText(format(JSON.parse(raw)))}
    setImpactText('');say('Saved '+kind+' v'+pin.version);await refresh()
  }
  async function loadAsset(kind:'mesh'|'material',pin:CameraPin){
    const path=kind==='mesh'?meshes:materials
    const value=await sessionBoundRequest(c=>versionlessApi.get(path+'/'+pin.assetId+'/versions/'+pin.version,{...c,params:{digest:pin.contentDigest}}))
    if(kind==='mesh'){setMeshEditPin(pin);setMeshText(format(value));setMeshPin(pin)}else{setMaterialEditPin(pin);setMaterialText(format(value));setMaterialPin(pin)}
  }
  async function loadAssetVersions(kind:'mesh'|'material',pin:CameraPin){
    const path=kind==='mesh'?meshes:materials
    const value=await sessionBoundRequest(c=>versionlessApi.get(path+'/'+pin.assetId+'/versions',c))
    const history=entry.array().parse(value)
    if(kind==='mesh')setMeshVersions(history);else setMaterialVersions(history)
    await loadAsset(kind,pin)
  }
  async function inspectImpact(kind:'mesh'|'material',pin?:CameraPin){
    if(!pin)return
    const path=kind==='mesh'?meshes:materials
    const value=await sessionBoundRequest(c=>versionlessApi.get(path+'/'+pin.assetId+'/versions/'+pin.version+'/impact',
      {...c,params:{digest:pin.contentDigest}}))
    const report=impactReport.parse(value)
    setImpactText(format({sceneVersions:report.sceneVersions.length,storyboardVersions:report.storyboardVersions.length,
      productionRuns:report.productionRuns.length,timelineAdoptions:report.timelineAdoptions.length,report:value}))
  }
  function addInstance(){
    if(!meshPin||!materialPin)throw Error('Select an exact mesh and material version first')
    const value=JSON.parse(text) as Record<string,unknown>
    const instances=Array.isArray(value.reusableInstances)?value.reusableInstances:[]
    value.reusableInstances=[...instances,{mesh:meshPin,material:materialPin,translationM:{x:0,y:0,z:0},uniformScale:1,yawDegrees:0}]
    edit(format(value))
  }
  async function produce(){
    if(!selected)return
    const body={scene:selected,motion,pass},fingerprint=JSON.stringify(body)
    const key=keys.current.get(fingerprint)??crypto.randomUUID();keys.current.set(fingerprint,key)
    const r=z.object({runId:z.string().uuid()}).parse(await sessionBoundRequest(c=>versionlessApi.post(scenes+'/production',body,{...c,headers:{'Idempotency-Key':key}})))
    say('Production admitted · '+r.runId)
  }
  async function findDeliveries(){
    const r=await sessionBoundRequest(c=>versionlessApi.get(root+'/shot-deliveries',c))
    setResults(z.object({deliveries:delivery.array()}).parse(r).deliveries.filter(d=>
      same(d.request.cameraPreview?.surface?.pin,selected)&&same(d.request.cameraPreview?.source.motionVersion,motion)))
  }
  const sceneOptions=(pins:z.infer<typeof entry>[])=>pins.map(item=><option key={item.pin.assetId} value={item.pin.assetId}>{item.title} · v{item.pin.version}</option>)
  const chooseEnvironment=environments.find(item=>item.id===environmentId)
  return <details><summary>Reusable scene assets and conventional rendering</summary>
    <fieldset disabled={busy}>
      <h3>Versioned mesh assets</h3>
      <label>Mesh asset <select value={meshPin?.assetId??''} onChange={e=>{const item=meshRows.find(row=>row.pin.assetId===e.target.value);if(item)void action(()=>loadAssetVersions('mesh',item.pin));else{setMeshPin(undefined);setMeshEditPin(undefined);setMeshVersions([])}}}>
        <option value="">Choose a mesh version</option>{sceneOptions(meshRows)}</select></label>
      {meshVersions.length>0&&<label>Exact mesh version <select value={meshPin?.version??''} onChange={e=>{const item=meshVersions.find(row=>row.pin.version===Number(e.target.value));if(item)void action(()=>loadAsset('mesh',item.pin))}}>
        {meshVersions.map(item=><option key={item.pin.version} value={item.pin.version}>v{item.pin.version} · {item.pin.contentDigest.slice(0,12)}</option>)}</select></label>}
      <label>Mesh asset JSON <textarea rows={6} value={meshText} onChange={e=>setMeshText(e.target.value)}/></label>
      <button onClick={()=>void action(()=>saveAsset('mesh'))}>Save mesh version</button>
      <button disabled={!meshPin} onClick={()=>void action(()=>inspectImpact('mesh',meshPin))}>Inspect mesh impact</button>
      <button onClick={()=>{newMeshId.current=crypto.randomUUID();setMeshEditPin(undefined);setMeshPin(undefined);setMeshVersions([]);setMeshText(format(meshExample))}}>New mesh</button>
      <h3>Versioned material assets</h3>
      <label>Material asset <select value={materialPin?.assetId??''} onChange={e=>{const item=materialRows.find(row=>row.pin.assetId===e.target.value);if(item)void action(()=>loadAssetVersions('material',item.pin));else{setMaterialPin(undefined);setMaterialEditPin(undefined);setMaterialVersions([])}}}>
        <option value="">Choose a material version</option>{sceneOptions(materialRows)}</select></label>
      {materialVersions.length>0&&<label>Exact material version <select value={materialPin?.version??''} onChange={e=>{const item=materialVersions.find(row=>row.pin.version===Number(e.target.value));if(item)void action(()=>loadAsset('material',item.pin))}}>
        {materialVersions.map(item=><option key={item.pin.version} value={item.pin.version}>v{item.pin.version} · {item.pin.contentDigest.slice(0,12)}</option>)}</select></label>}
      <label>Material asset JSON <textarea rows={5} value={materialText} onChange={e=>setMaterialText(e.target.value)}/></label>
      <button onClick={()=>void action(()=>saveAsset('material'))}>Save material version</button>
      <button disabled={!materialPin} onClick={()=>void action(()=>inspectImpact('material',materialPin))}>Inspect material impact</button>
      <button onClick={()=>{newMaterialId.current=crypto.randomUUID();setMaterialEditPin(undefined);setMaterialPin(undefined);setMaterialVersions([]);setMaterialText(format(materialExample))}}>New material</button>
      {impactText&&<details><summary>Dependency and history impact</summary><pre>{impactText}</pre></details>}
      <h3>Immutable scene versions</h3>
      <label>Scene asset <select disabled={dirty} value={selected?.assetId??''} onChange={e=>{
        const item=rows.find(row=>row.pin.assetId===e.target.value);void action(()=>choose(item?.pin))}}>
        <option value="">New scene</option>{sceneOptions(rows)}</select></label>
      {selected&&sceneVersions.length>0&&<label>Scene version <select disabled={dirty} value={selected.version} onChange={e=>{
        const item=sceneVersions.find(row=>row.pin.version===Number(e.target.value));void action(()=>choose(item?.pin))}}>
        {sceneVersions.map(item=><option key={item.pin.version} value={item.pin.version}>v{item.pin.version} · {item.pin.contentDigest.slice(0,12)}</option>)}</select></label>}
      <label>Import scene JSON <input type="file" accept=".json" onChange={e=>{const f=e.target.files?.[0];if(f)void action(async()=>{
        if(f.size>1_000_000)throw Error('Scene file exceeds 1 MB');edit(await f.text())})}}/></label>
      <label>Scene definition <textarea rows={8} value={text} onChange={e=>edit(e.target.value)}/></label>
      <button disabled={!meshPin||!materialPin} onClick={()=>void action(async()=>addInstance())}>Add selected reusable mesh and material</button>
      <button disabled={!dirty} onClick={()=>void action(saveScene)}>Save scene version</button>
      <button disabled={!dirty} onClick={()=>edit(saved)}>Discard scene draft</button>
      <label>Storyboard environment <select value={environmentId} onChange={e=>setEnvironmentId(e.target.value)}>
        <option value="">Choose an environment</option>{environments.map(item=><option key={item.id} value={item.id}>{item.name||item.id}</option>)}</select></label>
      <button disabled={!selected||!chooseEnvironment} onClick={()=>{
        if(selected&&chooseEnvironment){bindEnvironmentScene(chooseEnvironment.id,selected);say('Scene pin attached to the unsaved storyboard draft')}}}>Pin scene to environment</button>
      {chooseEnvironment?.surfaceScene&&<p>Environment uses scene v{chooseEnvironment.surfaceScene.version} · {chooseEnvironment.surfaceScene.contentDigest.slice(0,12)}</p>}
      <p>Camera v{motion.version} · {motion.contentDigest.slice(0,12)}</p>
      <label>Surface pass <select value={pass} onChange={e=>setPass(e.target.value as typeof pass)}><option value="PREVIS">White model</option><option value="FINAL">Shaded</option></select></label>
      <button disabled={!selected||dirty} onClick={()=>void action(produce)}>Produce scene footage</button>
      <button disabled={!selected||dirty} onClick={()=>void action(findDeliveries)}>Inspect scene deliveries</button>
      {results.map(r=>{
        const p=r.proposed,source=p&&{artifactId:p.artifactId,contentDigest:p.contentDigest,streamId:p.mediaStreamId}
        return <section key={r.runId}><p>{r.request.pass} · {r.status} · {r.runId}</p>{source&&<>
          <BoardImage tenant={tenant} project={project} source={source} still={false} playing/>
          <button disabled={!attach} onClick={()=>attach?.(r.runId,source,r.request.pass==='FINAL'?'Shaded scene':'White model')}>Add scene result to shot draft</button></>}</section>})}
    </fieldset>{notice&&<p role="status">{notice}</p>}</details>
}
