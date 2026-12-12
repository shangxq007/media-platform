import { useState } from 'react'
import { SurfaceScenePanel } from './SurfaceScenePanel'
import { CameraWorkbench } from './CameraWorkbench'
import { GenerationPanel } from './GenerationPanel'
import { storyboardLibrary, type BoardDraft, type ResolvedShot, type Source, type Trace } from '../../api/storyboards'
import type { AssetSourcePin } from '../timeline/gateways'
import { FormalRenderAPI } from '../../api/formal-render'
import { add, formatRational, parseRational } from '../timeline/trim'
import { BoardImage, plannedTimes } from './BoardPreview'

type Shot=BoardDraft['shots'][number]
type Card=BoardDraft['cards'][number]
type MediaOption={pin:Source;name:string;start:string;end:string;asset:AssetSourcePin}
const uid=()=>crypto.randomUUID()
function move<T>(items:T[],index:number,by:number) {
  const next=items.slice()
  if(index+by>=0&&index+by<items.length) [next[index],next[index+by]]=[next[index+by],next[index]]
  return next
}
function Controls({index,count,change,remove}:{index:number;count:number;change:(by:number)=>void;remove:()=>void}) {
  return <><button type="button" disabled={!index} onClick={()=>change(-1)}>Move earlier</button>
    <button type="button" disabled={index===count-1} onClick={()=>change(1)}>Move later</button>
    <button type="button" onClick={remove}>Remove</button></>
}
function Reference({value,options,change}:{value?:Source|null;options:MediaOption[];change:(s?:Source)=>void}) {
  return <label>Reference image <select value={value?options.findIndex(o=>o.pin.artifactId===value.artifactId&&o.pin.streamId===value.streamId):-1} onChange={e=>change(options[Number(e.target.value)]?.pin)}>
    <option value={-1}>No image</option>{options.map((o,i)=><option key={i} value={i}>{o.name}</option>)}</select></label>
}
export function BoardAuthoring({draft,set,assets,resolved,tenant,project,cameraProtected,protectCamera}:{draft:BoardDraft;set:(d:BoardDraft)=>void;assets:readonly AssetSourcePin[];
  cameraProtected:boolean;protectCamera:(locked:boolean)=>void;resolved:ResolvedShot[];tenant:string;project:string}) {
  const [cameraOpen,openCamera]=useState(false)
  const [shotId,focus]=useState(''); const [source,choose]=useState('');const [inPoint,setIn]=useState('');const [outPoint,setOut]=useState('')
  const [observed,setObserved]=useState<Trace>();const [clip,chooseClip]=useState('');const [run,chooseRun]=useState('')
  const [runs,setRuns]=useState<{runId:string;proposed?:Source|null}[]>([]);const [notice,say]=useState('')
  const shot=draft.shots.find(s=>s.shotId===shotId)??draft.shots[0]
  const pinned=resolved.find(s=>s.shotId===shot?.shotId)
  const pinValid=pinned&&JSON.stringify(pinned.intent)===JSON.stringify(shot)
  function updateShot(fields:Partial<Shot>){set({...draft,shots:draft.shots.map(s=>s===shot?{...s,...fields}:s)})}
  function updateCard(id:string,fields:Partial<Card>){
    const current=draft.cards.find(c=>c.id===id)
    const changedSource=current&&'reference' in fields&&JSON.stringify(current.reference)!==JSON.stringify(fields.reference)
    const changedShot=current&&'shotId' in fields&&current.shotId!==fields.shotId
    set({...draft,cards:draft.cards.map(c=>c.id===id?{...c,...fields,...(changedSource?{referenceProduction:undefined}:{})}:c),
      ...(changedShot?{candidates:draft.candidates.filter(c=>c.occurrenceId!==id)}:{})})
  }
  const images:MediaOption[]=[],pictures:MediaOption[]=[]
  for(const asset of assets)for(const stream of asset.streams) {
    if(stream.kind!=='VIDEO')continue
    const start=stream.playbackStart??'0'
    const duration=parseRational(stream.duration),origin=parseRational(start)
    const item={pin:{artifactId:asset.artifactId,contentDigest:asset.contentDigest,streamId:stream.streamId},
      name:asset.name+' · '+stream.streamId,start,end:duration&&origin?formatRational(add(origin,duration)):stream.duration,asset}
    if(stream.stillImageAspect)images.push(item);else pictures.push(item)
  }
  const times=plannedTimes(draft.cards),media=pictures.find(o=>o.pin.artifactId+'/'+o.pin.streamId===source)
  function newShot(camera?:NonNullable<AssetSourcePin['shotRendition']>['intent']){
    const id=camera?.shotId??uid()
    if(!draft.shots.some(s=>s.shotId===id))set({...draft,shots:[...draft.shots,{shotId:id,subject:'',action:'',framing:'',motion:'',keywords:[],constraints:[],references:[],...(camera?{camera}:{})}]})
    focus(id)
  }
  return <>
    <section aria-label="Script"><h2>Script</h2><label>Board title <input value={draft.title} onChange={e=>set({...draft,title:e.target.value})}/></label>
    <label>Script text <textarea value={draft.script} onChange={e=>set({...draft,script:e.target.value})}/></label>
    <h3>Narrative scenes</h3>{draft.scenes.map((scene,i)=><fieldset key={scene.id}><legend>Scene {i+1}</legend>
      <label>Scene title <input value={scene.title} onChange={e=>set({...draft,scenes:draft.scenes.map(s=>s===scene?{...s,title:e.target.value}:s)})}/></label>
      <label>Scene text <textarea value={scene.text} onChange={e=>set({...draft,scenes:draft.scenes.map(s=>s===scene?{...s,text:e.target.value}:s)})}/></label>
      <Controls index={i} count={draft.scenes.length} change={by=>set({...draft,scenes:move(draft.scenes,i,by)})}
        remove={()=>set({...draft,scenes:draft.scenes.filter(s=>s!==scene),cards:draft.cards.map(c=>c.sceneId===scene.id?{...c,sceneId:null}:c)})}/></fieldset>)}
    <button onClick={()=>set({...draft,scenes:[...draft.scenes,{id:uid(),title:'',text:''}]})}>Add narrative scene</button>
    <details><summary>Spatial environments ({draft.environments.length})</summary>{draft.environments.map(env=><fieldset key={env.id}>
      <label>Environment name <input value={env.name} onChange={e=>set({...draft,environments:draft.environments.map(v=>v===env?{...v,name:e.target.value}:v)})}/></label>
      <label>Spatial description <textarea value={env.description} onChange={e=>set({...draft,environments:draft.environments.map(v=>v===env?{...v,description:e.target.value}:v)})}/></label>
      <button onClick={()=>set({...draft,environments:draft.environments.filter(v=>v!==env),cards:draft.cards.map(c=>c.environmentId===env.id?{...c,environmentId:null}:c)})}>Remove environment</button></fieldset>)}
      <button onClick={()=>set({...draft,environments:[...draft.environments,{id:uid(),name:'',description:''}]})}>Add environment</button></details></section>
    <section aria-label="Shot intent"><h2>Shot intent</h2><select disabled={cameraProtected} aria-label="Select shot" value={shot?.shotId??''} onChange={e=>focus(e.target.value)}>
      {draft.shots.map(s=><option key={s.shotId} value={s.shotId}>{s.subject||s.shotId}</option>)}</select> <button disabled={cameraProtected} onClick={()=>newShot()}>New shot intent</button>
    {shot&&<fieldset><legend>{shot.subject||'Untitled shot'}</legend>
      {(['subject','action','framing','motion'] as const).map(key=><label key={key}>{key} <textarea value={shot[key]} onChange={e=>updateShot({[key]:e.target.value})}/></label>)}
      <label>Intent duration (s) <input value={shot.duration??''} onChange={e=>updateShot({duration:e.target.value||null})}/></label>
      <label>Keywords <input value={shot.keywords.join(',')} onChange={e=>updateShot({keywords:e.target.value.split(',').filter(Boolean)})}/></label>
      <p>Camera {pinned?.cameraVersion??'unknown'} · Creative version {pinned?.intentVersion??'unsaved'}</p>
      {shot.constraints.map((c,i)=><div key={i}>{(['key','value'] as const).map(k=><label key={k}>Constraint {k} <input value={c[k]} onChange={e=>updateShot({constraints:shot.constraints.map((v,j)=>j===i?{...c,[k]:e.target.value}:v)})}/></label>)}
        <select aria-label="Constraint priority" value={c.priority} onChange={e=>updateShot({constraints:shot.constraints.map((v,j)=>j===i?{...c,priority:e.target.value as typeof c.priority}:v)})}><option>REQUIRED</option><option>PREFERRED</option></select>
        <button onClick={()=>updateShot({constraints:shot.constraints.filter((_,j)=>j!==i)})}>Remove constraint</button></div>)}
      <button onClick={()=>updateShot({constraints:[...shot.constraints,{key:'',priority:'PREFERRED',value:''}]})}>Add constraint</button>
      {shot.references.map((r,i)=><div key={i}>{images.find(o=>o.pin.artifactId===r.artifactId)?.name??r.artifactId} <button onClick={()=>updateShot({references:shot.references.filter((_,j)=>j!==i)})}>Remove shot reference</button></div>)}
      <Reference options={images} change={s=>{if(s)updateShot({references:[...shot.references,s]})}}/>
      <button disabled={cameraProtected} onClick={()=>set({...draft,shots:draft.shots.filter(s=>s!==shot),candidates:draft.candidates.filter(c=>c.shotId!==shot.shotId),cards:draft.cards.map(c=>c.shotId===shot.shotId?{...c,shotId:null}:c)})}>Remove shot from draft</button></fieldset>}
    <h3>Candidate footage</h3><label>Authorized source <select value={source} onChange={e=>{chooseClip('');chooseRun('');choose(e.target.value);const o=pictures.find(v=>v.pin.artifactId+'/'+v.pin.streamId===e.target.value);setIn(o?.start??'');setOut(o?.end??'')}}>
      <option value="">Choose an existing source</option>{pictures.map(o=><option key={o.pin.artifactId+'/'+o.pin.streamId} value={o.pin.artifactId+'/'+o.pin.streamId}>{o.name}</option>)}</select></label>
    <button onClick={()=>{const api=storyboardLibrary(tenant,project);void api.deliveries().then(setRuns).catch(e=>say(e.message))
      void FormalRenderAPI.head(project).then(h=>api.trace(h.revisionId)).then(t=>{setObserved(t);chooseClip('')}).catch(e=>say(e.message))}}>Inspect existing placements and deliveries</button>
    {observed&&<label>Associate a selected placement <select value={clip} onChange={e=>{chooseClip(e.target.value);chooseRun('');const entry=observed.pictures.find(p=>p.clipId===e.target.value)
      if(entry){choose(entry.artifactId+'/'+entry.streamId);setIn(entry.sourceRange.start);setOut(entry.sourceRange.end)}}}>
      <option value="">Source alone</option>{observed.pictures.map(p=><option key={p.clipId} value={p.clipId}>{p.trackId} / {p.clipId}</option>)}</select></label>}
    {media&&runs.some(r=>r.proposed?.artifactId===media.pin.artifactId)&&<label>Observed production delivery <select value={run} onChange={e=>chooseRun(e.target.value)}>
      <option value="">Unspecified</option>{runs.filter(r=>r.proposed?.artifactId===media.pin.artifactId&&r.proposed?.contentDigest===media.pin.contentDigest&&r.proposed?.streamId===media.pin.streamId)
      .map(r=><option key={r.runId}>{r.runId}</option>)}</select></label>}
    {notice&&<p role="status">{notice}</p>}
    {media?.asset.shotRendition?.intent&&<button disabled={cameraProtected} onClick={()=>newShot(media.asset.shotRendition!.intent)}>Use existing camera shot</button>}
    <label>Usable start <input value={inPoint} onChange={e=>setIn(e.target.value)}/></label><label>Exclusive end <input value={outPoint} onChange={e=>setOut(e.target.value)}/></label>
    <button disabled={!pinValid||!media||!inPoint||!outPoint} onClick={()=>{if(pinned&&media&&shot)set({...draft,candidates:[...draft.candidates,{id:uid(),label:media.asset.name,source:media.pin,...(clip&&observed?{observedPlacement:{revisionId:observed.revisionId,revisionDigest:observed.revisionDigest,clipId:clip}}:{}),...(run?{production:{deliveryRunId:run}}:{}),usable:{start:inPoint,end:outPoint},shotId:shot.shotId,intentVersion:pinned.intentVersion}]})}}>Attach to saved intent</button>
    {shot&&!pinValid&&<p>Save this shot version before attaching footage.</p>}
    <ul>{draft.candidates.filter(c=>c.shotId===shot?.shotId).map(c=><li key={c.id}>{c.label} [{c.usable.start}, {c.usable.end}) · {c.intentVersion===pinned?.intentVersion?'current intent':'earlier intent'} <button onClick={()=>set({...draft,candidates:draft.candidates.filter(v=>v!==c)})}>Remove candidate</button></li>)}</ul></section>
    {shot?.motionVersion&&<SurfaceScenePanel key={shot.shotId+shot.motionVersion.contentDigest} tenant={tenant} project={project} motion={shot.motionVersion}
      environments={draft.environments} bindEnvironmentScene={(environmentId,pin)=>set({...draft,environments:draft.environments.map(env=>env.id===environmentId?{...env,surfaceScene:pin}:env)})}
      attach={pinned&&pinValid&&shot.duration ? (run,source,label)=>set({...draft,candidates:[...draft.candidates,{id:uid(),label,source,
        shotId:shot.shotId,intentVersion:pinned.intentVersion,usable:{start:'0',end:shot.duration!},production:{deliveryRunId:run}}]}) : undefined}/>}
    {shot&&<><button disabled={cameraProtected} onClick={()=>openCamera(!cameraOpen)} aria-expanded={cameraOpen}>Camera and lens editor</button>
      {cameraOpen&&<CameraWorkbench protect={protectCamera} key={JSON.stringify([shot.shotId,shot.motionVersion])} tenant={tenant} project={project} shotId={shot.shotId} duration={shot.duration} binding={shot.motionVersion}
        bind={(pin,duration)=>set({...draft,shots:draft.shots.map(s=>s===shot?{...s,camera:undefined,motionVersion:pin,duration}:s)})}
        attach={pinned&&shot.motionVersion&&JSON.stringify(shot)===JSON.stringify(pinned.intent)?(delivery,duration)=>set({...draft,candidates:[...draft.candidates,{
          id:uid(),shotId:shot.shotId,intentVersion:pinned.intentVersion,source:delivery.source,label:'Camera preview',usable:{start:'0',end:duration},
          production:{deliveryRunId:delivery.runId}}]}):undefined}/>}</>}
    {shot?.motionVersion&&<GenerationPanel key={shot.shotId+shot.motionVersion.contentDigest} tenant={tenant} project={project} shotId={shot.shotId}
      motion={shot.motionVersion} duration={shot.duration} images={images} occurrences={draft.cards.filter(c=>c.shotId===shot.shotId)
        .map((c,i)=>({id:c.id,label:'Occurrence '+(i+1)+' '+(c.notes||'')}))}
      attachStill={(delivery,occurrenceId)=>{
        const generated=delivery.request.generation,proposed=delivery.proposed
        if(!generated||!proposed)return
        const source={artifactId:proposed.artifactId,contentDigest:proposed.contentDigest,streamId:proposed.mediaStreamId}
        set({...draft,cards:draft.cards.map(c=>c.id===occurrenceId?{...c,reference:source,
          referenceProduction:{deliveryRunId:delivery.runId,generation:generated}}:c)})
      }}/>}
    <section aria-label="Storyboard order"><h2>Storyboard</h2><ol>{draft.cards.map((c,i)=><li key={c.id}><fieldset><legend>Occurrence {i+1} · {times[i].start??'?'}–{times[i].end??'?'} s</legend>
      <label>Narrative scene <select value={c.sceneId??''} onChange={e=>updateCard(c.id,{sceneId:e.target.value||null})}><option value="">Unassigned</option>{draft.scenes.map(s=><option key={s.id} value={s.id}>{s.title||s.id}</option>)}</select></label>
      <label>Environment <select value={c.environmentId??''} onChange={e=>updateCard(c.id,{environmentId:e.target.value||null})}><option value="">Unknown</option>{draft.environments.map(v=><option key={v.id} value={v.id}>{v.name||v.id}</option>)}</select></label>
      <label>Shot <select value={c.shotId??''} onChange={e=>updateCard(c.id,{shotId:e.target.value||null})}><option value="">Unassigned</option>{draft.shots.map(s=><option key={s.shotId} value={s.shotId}>{s.subject||s.shotId}</option>)}</select></label>
      <label>Occurrence notes <textarea value={c.notes} onChange={e=>updateCard(c.id,{notes:e.target.value})}/></label>
      <label>Planned duration (s) <input value={c.plannedDuration??''} onChange={e=>updateCard(c.id,{plannedDuration:e.target.value||null})}/></label>
      <Reference value={c.reference} options={images} change={s=>updateCard(c.id,{reference:s??null})}/>
      {c.reference?<BoardImage tenant={tenant} project={project} source={c.reference} still/>:<span>No occurrence reference</span>}
      <p>{pinnedCount(c.shotId)} current playable candidates · {c.panels.length} panels</p>
      {c.panels.map((p,j)=><fieldset key={p.id}><legend>Panel {j+1}</legend><label>Panel notes <input value={p.notes} onChange={e=>updateCard(c.id,{panels:c.panels.map(v=>v===p?{...p,notes:e.target.value}:v)})}/></label>
        <label>Shot-local time (s) <input value={p.localTime??''} onChange={e=>updateCard(c.id,{panels:c.panels.map(v=>v===p?{...p,localTime:e.target.value||null}:v)})}/></label>
        <Reference value={p.reference} options={images} change={s=>updateCard(c.id,{panels:c.panels.map(v=>v===p?{...p,reference:s??null}:v)})}/>
        <Controls index={j} count={c.panels.length} change={by=>updateCard(c.id,{panels:move(c.panels,j,by)})} remove={()=>updateCard(c.id,{panels:c.panels.filter(v=>v!==p)})}/></fieldset>)}
      <button onClick={()=>updateCard(c.id,{panels:[...c.panels,{id:uid(),notes:''}]})}>Add panel to occurrence</button>
      <Controls index={i} count={draft.cards.length} change={by=>set({...draft,cards:move(draft.cards,i,by)})} remove={()=>set({...draft,cards:draft.cards.filter(v=>v!==c),
        candidates:draft.candidates.filter(v=>v.occurrenceId!==c.id)})}/></fieldset></li>)}</ol>
      <button onClick={()=>set({...draft,cards:[...draft.cards,{id:uid(),notes:'',panels:[]}]})}>Add occurrence</button></section>
  </>
  function pinnedCount(id?:string|null){const version=resolved.find(s=>s.shotId===id)?.intentVersion;return draft.candidates.filter(c=>c.shotId===id&&c.intentVersion===version).length}
}
