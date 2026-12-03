import { useLayoutEffect, useMemo, useState, type RefObject } from 'react'
import { createPortal } from 'react-dom'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { ShapeHandles } from './ShapeHandles'
import { defaultShape, maskFields, normalLayer, type Layer, type LayerEdit, type ShapeMask } from './picture-layer'
import { poseAtLocal, readChannels } from './picture-channels'
import { positionAt, scaleAt } from './timeline-preview'
import type { Point } from './spatial-geometry'
import type { ProjectedClip } from './timeline-projection'
import { formatRational, subtract, type Rational } from './trim'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'

export type LayerDraft = { revision: string; clipId: string; edit: LayerEdit }
type Numeric = typeof maskFields[keyof typeof maskFields]
type Shape = ShapeMask['shape'] | 'NONE' | 'EDGE'
const fields: [Numeric, string, number, number, number][] = [
  ['centerXMicros','Center X (% source width)',10000,-16e6,16e6], ['centerYMicros','Center Y (% source height)',10000,-16e6,16e6],
  ['widthMicros','Width (% source width)',10000,1,16e6], ['heightMicros','Height (% source height)',10000,1,16e6],
  ['angleMicroDegrees','Angle (° clockwise)',1e6,-3600e6,3600e6], ['featherMicros','Feather (% short source side)',10000,0,500000],
]
const texts = (m: ShapeMask) => Object.fromEntries(fields.map(([field,,factor])=>[field,String(m[field]/factor)])) as Record<Numeric,string>

export function PictureLayerEdit({ clip, canvas, aspect, source, cursor, inspect, show, push, ...props }: ConfirmedEditProps & {
  clip: ProjectedClip; canvas: RefObject<HTMLDivElement|null>; aspect: number; source?: [number, number]; cursor: Rational
  push?: Point; inspect(): void; show(draft: LayerDraft|null): void; onPreview(batch: SemanticBatch|null): void
}) {
  const saved = clip.layer ?? normalLayer
  const initial: Shape = saved.mask?.shape ?? (clip.mask ? 'EDGE' : 'NONE')
  const [open,setOpen] = useState(false), [guides,setGuides] = useState(false)
  const [shape,setShape] = useState<Shape>(initial), [blend,setBlend] = useState(saved.blend)
  const [raw,setRaw] = useState(()=>texts(saved.mask ?? defaultShape))
  const [invert,setInvert] = useState(saved.mask?.inverted ?? false), [accept,setAccept] = useState(false)
  const [generation,setGeneration] = useState(0)
  const isShape = shape === 'ELLIPSE' || shape === 'RECTANGLE'
  const mask = useMemo(()=>{
    if (!isShape) return undefined
    const result: ShapeMask = { ...defaultShape, shape, inverted:invert }
    for (const [f,,factor,min,max] of fields) {
      if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/.test(raw[f].trim())) return undefined
      const value = Number(raw[f]), units = Math.round(value*factor)
      if (units/factor !== value || units<min || units>max) return undefined
      result[f] = units
    }
    return result
  },[shape,invert,raw,isShape])
  const changed = !!mask && (!saved.mask || mask.inverted !== saved.mask.inverted || fields.some(([f])=>mask[f] !== saved.mask![f]))
  const removal = initial !== 'NONE' && shape !== initial
  const edit = useMemo<LayerEdit>(()=>({
    ...(shape !== initial || changed ? {mask:mask ?? {shape:'NONE'}} : {}),
    ...(saved.blend !== blend ? {blend} : {}), ...(removal && accept ? {acceptMaskRemoval:true} : {}),
  }),[shape,initial,changed,mask,saved.blend,blend,removal,accept])
  const active = (!isShape || !!mask) && Object.keys(edit).length > 0
  const revision = props.head?.revisionId
  useLayoutEffect(()=>{
    if (open && active && revision && !props.disabled) show({ revision, clipId:clip.clipId, edit })
    return ()=>show(null)
  },[open,active,revision,props.disabled,clip.clipId,edit,show])
  function reset() {
    setShape(initial); setBlend(saved.blend); setRaw(texts(saved.mask ?? defaultShape)); setInvert(saved.mask?.inverted ?? false)
    setAccept(false); setGeneration(n=>n+1)
  }
  const channels = readChannels(clip)
  const local = subtract(cursor,clip.start)
  const pose = clip.pictureChannels ? poseAtLocal(clip.transform,channels,local) : { ...clip.transform,...positionAt(clip.positionKeys,cursor,clip.transform) }
  const removed = Object.entries(channels).filter(([p])=>p.startsWith('MASK_')).flatMap(([p,keys])=>
    (keys ?? []).map(k=>p+' · '+formatRational(k.time)+' s · '+(k.easing ?? 'LINEAR')))
  const ranges = [clip.clipId+' · '+initial+' → '+shape+' · blend '+saved.blend+' → '+blend,
    ...(mask ? fields.map(([f,label,factor])=>label+' · '+(saved.mask ? saved.mask[f]/factor : '—')+' → '+mask[f]/factor)
      .concat('Inverted · '+(saved.mask?.inverted ?? false)+' → '+mask.inverted) : []),
    ...(removal ? ['Remove '+initial+' mask',...removed.map(line=>'Remove '+line)] : [])]
  return <details className="spatial-inspector" onToggle={e=>setOpen(e.currentTarget.open)} onKeyDown={e=>{if(e.key==='Escape')reset()}}>
    <summary>Shape mask and layer blending</summary>
    <ConfirmedClipEdit {...props} edit="picture layer" inputIdentity={JSON.stringify([shape,raw,invert,blend,accept,generation,open])}
      onDiscardDraft={reset} draft={open && active && (!removal || accept) ? ()=>({
        step:{definitionId:'timeline.clip.picture-layer.set',target:{clipId:clip.clipId},parameters:edit},ranges,
      }) : null}>
      <label>Source shape <select aria-label="Source shape" value={shape} onChange={e=>{setShape(e.target.value as Shape);setAccept(false)}}>
        <option value="NONE">None</option>{initial==='EDGE' && <option value="EDGE">Straight edge</option>}
        <option value="RECTANGLE">Rectangle</option><option value="ELLIPSE">Ellipse</option></select></label>
      <label>Layer blend <select aria-label="Layer blend" value={blend} onChange={e=>setBlend(e.target.value as Layer['blend'])}>
        <option value="NORMAL">Normal</option><option value="MULTIPLY">Multiply</option><option value="SCREEN">Screen</option></select></label>
      {isShape && <fieldset className="spatial-fields"><legend>Static mask values</legend>
        {fields.map(([f,label])=><label key={f}>{label}<input inputMode="decimal" value={raw[f]} onChange={e=>setRaw({...raw,[f]:e.target.value})}/></label>)}
        <label>Invert mask <input type="checkbox" checked={invert} onChange={e=>setInvert(e.target.checked)}/></label>
        <label>Adjust static mask on canvas <input type="checkbox" checked={guides} onChange={e=>{setGuides(e.target.checked);inspect()}}/></label>
        {removed.length>0 && <p>Keyed properties use the keyframe inspector. These controls edit their static fallback.</p>}
        {!mask && <p role="status">Complete the mask geometry within its supported bounds.</p>}
      </fieldset>}
      {removal && <label><input type="checkbox" checked={accept} onChange={e=>setAccept(e.target.checked)}/>
        Accept removal of the {initial.toLowerCase()} mask and {removed.length} keys</label>}
      {active && <button type="button" onClick={reset}>Discard layer draft</button>}
      {open && guides && mask && source?.every(n=>n>0) && !props.disabled && !props.access.blocked && canvas.current &&
        createPortal(<ShapeHandles mask={mask} pose={pose} zoom={clip.pictureChannels ? 1 : scaleAt(clip.scaleKeys,cursor)}
          aspect={aspect} source={source} push={push} change={m=>setRaw(texts(m))}/>,canvas.current)}
    </ConfirmedClipEdit>
  </details>
}
