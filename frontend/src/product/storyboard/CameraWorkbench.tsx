import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { cameraAssets, type CameraAsset, type CameraPin, type CameraSummary, type Motion, type Sample, type Setup } from '../../api/camera-assets'
import type { Source } from '../../api/storyboards'
import { message } from './AssemblyPanel'
import { CameraViews } from './CameraViews'

const identity={x:0,y:0,z:0,w:1}
const initial:Setup={frameId:'virtual-stage',scale:'AUTHORED_METRIC',positionM:{x:0,y:0,z:0},orientation:identity,gateWidthMm:36,gateHeightMm:20.25,focalMm:35}
type Delivered={runId:string;source:Source}
type Props={tenant:string;project:string;shotId:string;duration?:string|null;binding?:CameraPin;bind:(p:CameraPin,duration:string)=>void;
  protect:(locked:boolean)=>void;attach?:(delivery:Delivered,duration:string)=>void}
type Channel='translation'|'orientation'|'focal'
const seconds=(s:string)=>{const [n,d='1']=s.split('/');return Number(n)/Number(d)}
function compareTime(a:string,b:string) {
  function fraction(s:string) {if(!/^(0|[0-9]{1,18}\/[1-9][0-9]{0,17})$/.test(s))throw Error('Enter exact nonnegative seconds such as 0 or 5/7.')
    const [n,d='1']=s.split('/');return [BigInt(n),BigInt(d)]}
  const [an,ad]=fraction(a),[bn,bd]=fraction(b),diff=an*bd-bn*ad
  return diff>0n?1:diff<0n?-1:0
}
export function CameraWorkbench({tenant,project,shotId,duration,binding,bind,attach,protect}:Props) {
  const api=useMemo(()=>cameraAssets(tenant,project),[tenant,project])
  const [rows,setRows]=useState<CameraSummary[]>([]),[notice,say]=useState(''),[pending,setPending]=useState<'load'|'action'|null>('load')
  const [station,setStation]=useState<CameraAsset>(),[setup,setSetup]=useState<Setup>(initial),[title,setTitle]=useState('Studio camera')
  const [saved,setSaved]=useState<CameraAsset>(),[motion,edit]=useState<Motion>()
  const [motionTitle,nameMotion]=useState('Camera move'),[time,scrub]=useState('0'),[value,setValue]=useState('0, 0, 0')
  const [channel,setChannel]=useState<Channel>('translation'),[sample,setSample]=useState<{key:string;value:Sample}>()
  const [sampleError,showError]=useState(''),[result,deliver]=useState<Delivered>(),[movie,play]=useState('')
  const [motionStation,setMotionStation]=useState<Setup>()
  const [pendingKey,setPendingKey]=useState(false)
  const [listError,setListError]=useState(''),[refreshing,setRefreshing]=useState(false)
  const [uncertain,setUncertain]=useState<'setup'|'motion'>()
  const epoch=useRef(0),listEpoch=useRef(0),requestKey=useRef({pin:'',key:''})
  const busy=pending!==null
  const dirtySetup=title!==(station?.definition.title??'Studio camera')||JSON.stringify(setup)!==JSON.stringify(station?.definition.cameraSetup??initial)
  const dirtyMotion=!!motion&&(pendingKey||!saved||motionTitle!==saved.definition.title||JSON.stringify(motion)!==JSON.stringify(saved.definition.shotMotion))
  const protectedDraft=busy||dirtySetup||dirtyMotion||!!uncertain
  useLayoutEffect(()=>{protect(protectedDraft);return ()=>protect(false)},[protect,protectedDraft])
  const sampleKey=JSON.stringify([motion,time])
  const view=sample?.key===sampleKey?sample.value:undefined
  function acceptSetup(a:CameraAsset){setStation(a);setTitle(a.definition.title);setSetup(a.definition.cameraSetup!)}
  async function load(a:string,v:number,visit:number,digest?:string){
    const record=await api.read(a,v)
    if(visit!==epoch.current)return
    if(digest&&record.pin.contentDigest!==digest)throw Error('Camera revision differs from the requested pin.')
    if(record.definition.cameraSetup){
      acceptSetup(record);setSaved(undefined);edit(undefined)
    }else{
      const m=record.definition.shotMotion!
      if(m.shotId!==shotId)throw Error('This motion belongs to shot '+m.shotId+'. Open that shot to edit it.')
      const st=await api.read(m.setup.assetId,m.setup.version)
      if(visit!==epoch.current)return
      if(st.pin.contentDigest!==m.setup.contentDigest)throw Error('Saved setup digest differs from the motion pin.')
      acceptSetup(st);setMotionStation(st.definition.cameraSetup!);edit(m);setSaved(record);nameMotion(record.definition.title)
    }
    deliver(undefined);play('');scrub('0');resetKey()
  }
  async function refreshList(){
    const request=++listEpoch.current
    setRefreshing(true)
    try{
      const values=await api.list()
      if(request===listEpoch.current){setRows(values);setListError('')}
    }catch(e){
      if(request===listEpoch.current)setListError('Camera list refresh failed. '+message(e))
    }finally{if(request===listEpoch.current)setRefreshing(false)}
  }
  useEffect(()=>{
    void refreshList()
    void act(async visit=>{if(binding)await load(binding.assetId,binding.version,visit,binding.contentDigest)},'load')
    return ()=>{epoch.current++;listEpoch.current++}
  },[api,shotId,binding?.assetId,binding?.version,binding?.contentDigest])
  useEffect(()=>{
    if(!motion)return
    const c=new AbortController()
    showError('')
    void api.sample(motion,time,c.signal).then(v=>{if(!c.signal.aborted)setSample({key:sampleKey,value:v})})
      .catch(e=>{if(!c.signal.aborted)showError(message(e))})
    return ()=>c.abort()
  },[api,motion,time,sampleKey])
  useEffect(()=>()=>{if(movie)URL.revokeObjectURL(movie)},[movie])
  async function act(fn:(visit:number)=>Promise<void>,kind:'load'|'action'='action'){
    const visit=++epoch.current
    setPending(kind)
    say('')
    try{await fn(visit)}catch(e){if(visit===epoch.current)say(message(e))}
    finally{if(visit===epoch.current)setPending(null)}
  }
  function select(row:CameraSummary|undefined,version?:number){
    if(!row)return
    void act(async visit=>{await load(row.pin.assetId,version??row.pin.version,visit)},'load')
  }
  function resetKey(){setChannel('translation');setValue('0, 0, 0');setPendingKey(false)}
  function discardMotion(){
    edit(saved?.definition.shotMotion??undefined);nameMotion(saved?.definition.title??'Camera move')
    resetKey();scrub('0')
  }
  function fresh(){
    if(!station)return
    edit({shotId,setup:station.pin,duration:duration??'3/1',translation:[],orientation:[],focal:[]})
    resetKey();scrub('0');setMotionStation(station.definition.cameraSetup!);nameMotion('Camera move');setSaved(undefined);deliver(undefined);play('')
  }
  function pick(kind:Channel){
    setChannel(kind)
    setValue(kind==='translation'?Object.values(view?.positionM??setup.positionM).join(', '):
      kind==='orientation'?Object.values(view?.orientation??setup.orientation).join(', '):String(view?.focalMm??setup.focalMm))
  }
  function keyframe(remove=false){
    if(!motion)return
    try{
      if(compareTime(time,motion.duration)>0)throw Error('Key time exceeds shot duration.')
      const entries=value.split(',').map(x=>x.trim()===''?NaN:Number(x))
      if(!remove && (entries.some(x=>!Number.isFinite(x))||entries.length!==({translation:3,orientation:4,focal:1})[channel]))throw Error('Enter one finite number per component.')
      const [x,y,z,w]=entries
      const keys=motion[channel].filter(k=>compareTime(k.time,time)!==0)
      if(!remove)keys.push(channel==='translation'?{time,value:{x,y,z}}:channel==='orientation'?{time,value:{x,y,z,w}}:{time,value:x})
      edit({...motion,[channel]:keys.sort((a,b)=>compareTime(a.time,b.time))});setPendingKey(false);say('')
    }catch(e){say(message(e))}
  }
  async function findDelivery(visit:number){
    const matches=(await api.deliveries()).filter(d=>!d.request.cameraPreview?.surface && d.request.cameraPreview?.source.motionVersion.contentDigest===saved?.pin.contentDigest
      && d.request.cameraPreview?.source.motionVersion.assetId===saved?.pin.assetId && d.request.cameraPreview?.source.motionVersion.version===saved?.pin.version)
    if(visit!==epoch.current)return
    const ready=matches.find(d=>d.proposed&&d.status==='SUCCEEDED')
    if(!ready?.proposed){say(matches.length?'Production '+matches[0].status:'No production run for this revision.');return}
    const p=ready.proposed,blob=await api.movie(p.artifactId)
    if(visit!==epoch.current)return
    deliver({runId:ready.runId,source:{artifactId:p.artifactId,contentDigest:p.contentDigest,streamId:p.mediaStreamId}})
    play(URL.createObjectURL(blob));say('Preview ready · '+p.contentDigest)
  }
  async function saveAsset(kind:'setup'|'motion',visit:number){
    const isSetup=kind==='setup'
    let record:CameraAsset
    try{
      record=await api.save(isSetup?{title,cameraSetup:setup}:{title:motionTitle,shotMotion:motion},(isSetup?station:saved)?.pin)
    }catch(e){
      if(visit!==epoch.current)return
      const status=(e as {response?:{status?:number}})?.response?.status
      if(status===409){say('Competing version. Your draft is retained. '+message(e));return}
      if(!status||status>=500){setUncertain(kind);say('Save outcome unknown. Check saved revisions before submitting again.');void refreshList();return}
      throw e
    }
    if(visit!==epoch.current)return
    if(isSetup)acceptSetup(record)
    else{setSaved(record);edit(record.definition.shotMotion!);nameMotion(record.definition.title);deliver(undefined);play('')}
    // The POST receipt identifies the immutable version even if the catalogue is unavailable.
    setRows(existing=>{
      const row={pin:record.pin,kind:record.kind,archived:record.archived,title:record.definition.title}
      const previous=existing.find(r=>r.pin.assetId===row.pin.assetId)
      if(previous&&previous.pin.version>row.pin.version)return existing
      return [...existing.filter(r=>r.pin.assetId!==row.pin.assetId),row]
    })
    say('Saved '+kind+' v'+record.pin.version)
    void refreshList()
  }
  const active=saved??station
  const head=rows.find(r=>r.pin.assetId===active?.pin.assetId)
  return <section aria-label="Camera and lens"><h3>Camera and lens</h3>
    <label>Camera asset <select aria-label="Camera asset" value={active?.pin.assetId??''} disabled={protectedDraft}
      onChange={e=>select(rows.find(r=>r.pin.assetId===e.target.value))}><option value="">Choose a saved asset</option>
      {rows.map(r=><option key={r.pin.assetId} value={r.pin.assetId}>{r.title} · {r.kind} · v{r.pin.version}{r.archived?' · archived':''}</option>)}</select></label>
    {head&&<label>Camera revision <select value={active!.pin.version} disabled={protectedDraft} onChange={e=>select(head,Number(e.target.value))}>
      {Array.from({length:head.pin.version},(_,i)=><option key={i} value={i+1}>v{i+1}</option>)}</select></label>}
    {pending==='load'&&<button onClick={()=>{epoch.current++;setPending(null);say('Camera load cancelled.')}}>Cancel camera load</button>}
    <fieldset disabled={busy}><legend>Reusable setup</legend>
      <p>{station?'Saved setup v'+station.pin.version:'New setup'}{dirtySetup?' · unsaved setup edits':''}</p>
      <label>Setup name <input value={title} onChange={e=>setTitle(e.target.value)}/></label>
      <label>Reference frame <input value={setup.frameId} onChange={e=>setSetup({...setup,frameId:e.target.value})}/></label>
      <label>Scale <select value={setup.scale} onChange={e=>setSetup({...setup,scale:e.target.value as Setup['scale']})}>
        <option value="AUTHORED_METRIC">Authored metres</option><option value="UNKNOWN_PHYSICAL_SCALE">Virtual units · physical scale unknown</option></select></label>
      {(['gateWidthMm','gateHeightMm','focalMm'] as const).map(k=><label key={k}>{({gateWidthMm:'Active gate width',gateHeightMm:'Active gate height',focalMm:'Base focal length'})[k]} (mm)
        <input type="number" step="any" value={Number.isFinite(setup[k])?setup[k]:''} onChange={e=>setSetup({...setup,[k]:e.target.valueAsNumber})}/></label>)}
      <div>{(['x','y','z'] as const).map(axis=><label key={axis}>Setup position {axis.toUpperCase()} (m)
        <input type="number" step="any" value={Number.isFinite(setup.positionM[axis])?setup.positionM[axis]:''}
          onChange={e=>setSetup({...setup,positionM:{...setup.positionM,[axis]:e.target.valueAsNumber}})}/></label>)}</div>
      <div>{(['x','y','z','w'] as const).map(axis=><label key={axis}>Setup quaternion {axis.toUpperCase()}
        <input type="number" step="any" value={Number.isFinite(setup.orientation[axis])?setup.orientation[axis]:''}
          onChange={e=>setSetup({...setup,orientation:{...setup.orientation,[axis]:e.target.valueAsNumber}})}/></label>)}</div>
      <button disabled={!!station&&!dirtySetup||!!uncertain} onClick={()=>void act(visit=>saveAsset('setup',visit))}>Save setup</button>
      {dirtySetup&&<button onClick={()=>{setTitle(station?.definition.title??'Studio camera');setSetup(station?.definition.cameraSetup??initial)}}>Discard setup edits</button>}
      <button disabled={protectedDraft} onClick={()=>{setStation(undefined);setSaved(undefined);edit(undefined);setTitle('Studio camera');setSetup(initial);deliver(undefined);play('')}}>New setup</button>
      <button disabled={!station||protectedDraft} onClick={fresh}>New shot motion</button>
    </fieldset>
    {motion&&<fieldset disabled={busy}><legend>Shot motion · {shotId}</legend>
      <label>Motion name <input value={motionTitle} onChange={e=>nameMotion(e.target.value)}/></label>
      <label>Duration (rational seconds) <input value={motion.duration} onChange={e=>edit({...motion,duration:e.target.value})}/></label>
      <label>Shot-local time (s) <input disabled={pendingKey} value={time} onChange={e=>scrub(e.target.value)}/></label>
      <input disabled={pendingKey} type="range" aria-label="Scrub camera" min="0" max="1000" step="1" value={Math.min(1000,Math.round(seconds(time)/seconds(motion.duration)*1000))||0}
        onChange={e=>{const [n,d='1']=motion.duration.split('/');if(/^\d+$/.test(n)&&/^\d+$/.test(d))scrub(String(BigInt(n)*BigInt(e.target.value))+'/'+String(BigInt(d)*1000n))}}/>
      <label>Camera channel <select disabled={pendingKey} value={channel} onChange={e=>pick(e.target.value as Channel)}><option value="translation">Position XYZ (m)</option>
        <option value="orientation">Orientation XYZW</option><option value="focal">Focal length (mm)</option></select></label>
      <label>Key value <input value={value} onChange={e=>{setValue(e.target.value);setPendingKey(true)}}/></label>
      <button onClick={()=>keyframe()}>Set key at time</button><button disabled={pendingKey} onClick={()=>keyframe(true)}>Remove key at time</button>
      {pendingKey&&<button onClick={()=>{pick(channel);setPendingKey(false)}}>Discard key input</button>}
      <ul aria-label="Channel keys">{motion[channel].map(k=><li key={k.time}><button disabled={pendingKey} onClick={()=>{scrub(k.time);setValue(typeof k.value==='number'?String(k.value):Object.values(k.value).join(', '))}}>{k.time} s · {typeof k.value==='number'?k.value:Object.values(k.value).join(', ')}</button></li>)}</ul>
      {view&&motionStation&&<><CameraViews setup={motionStation} sample={view} motion={motion}/>
        <output aria-label="Sampled camera">{view.time} s · XYZ {Object.values(view.positionM).map(x=>x.toFixed(3)).join(', ')} m · XYZW {Object.values(view.orientation).map(x=>x.toFixed(4)).join(', ')} · {view.focalMm.toFixed(2)} mm · FOV {view.horizontalFovDeg.toFixed(2)}° × {view.verticalFovDeg.toFixed(2)}°</output></>}
      {sampleError&&<p role="alert">{sampleError}</p>}
      <p>{dirtyMotion?'Unsaved motion':saved?'Saved motion v'+saved.pin.version:''} · setup v{motion.setup.version}</p>
      <button disabled={!dirtyMotion||pendingKey||!!uncertain||!view} onClick={()=>void act(visit=>saveAsset('motion',visit))}>Save motion</button>
      {dirtyMotion&&<button onClick={discardMotion}>Discard motion edits</button>}
      {saved&&<><button disabled={protectedDraft} onClick={()=>bind(saved.pin,motion.duration)}>Bind saved motion to shot draft</button>
        <button disabled={protectedDraft} onClick={()=>void act(async visit=>{
          const id=JSON.stringify(saved.pin);if(requestKey.current.pin!==id)requestKey.current={pin:id,key:crypto.randomUUID()}
          const r=await api.produce(saved.pin,requestKey.current.key);if(visit===epoch.current)say('Production accepted · '+r.runId)
        })}>Produce camera preview</button>
        <button disabled={protectedDraft} onClick={()=>void act(findDelivery)}>Check preview delivery</button></>}
      {result&&movie&&!protectedDraft&&<><video controls src={movie} aria-label="Produced camera preview"/>
        {attach&&saved?.pin.assetId===binding?.assetId&&saved?.pin.version===binding?.version&&saved?.pin.contentDigest===binding?.contentDigest&&<button onClick={()=>attach(result,motion.duration)}>Attach preview to saved intent</button>}</>}
    </fieldset>}
    {protectedDraft&&<p>{busy?'Camera request in progress.':'Save or discard camera edits before switching assets, shots or closing the editor.'}</p>}
    {pendingKey&&<p>Set the key at this time or discard the key input.</p>}
    {listError&&<p role="status">{listError} <button disabled={refreshing} onClick={()=>void refreshList()}>Retry camera list</button></p>}
    {uncertain&&<section aria-label="Unconfirmed save"><p>The {uncertain} save has no confirmed receipt. Inspect the library for the submitted title and version before another save.</p>
      <button disabled={refreshing} onClick={()=>void refreshList()}>Read saved revisions</button>
      <ul>{rows.map(r=><li key={r.pin.assetId}>{r.title} · v{r.pin.version} · {r.pin.assetId}</li>)}</ul>
      <button onClick={()=>{setUncertain(undefined);say('Local draft available.')}}>Resume editing after checking revisions</button></section>}
    {notice&&<p role="status">{notice}</p>}
  </section>
}
