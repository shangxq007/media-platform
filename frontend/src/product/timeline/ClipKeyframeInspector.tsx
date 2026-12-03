import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { atLocalFrame, clipContainsKey, keyLimit, localFrame } from './clip-keyframes'
import { changeMode, displayKey, editRows, keyTime, labels, linkedScaleDraft, pairId, sampleRow, setRows, stageChannels, views,
  type Drafts, type Row, type View } from './picture-channel-edit'
import { type Mode, type PictureDraft } from './picture-channels'
import { EasingGraph } from './EasingGraph'
import type { ScalePair } from './spatial-geometry'
import type { ProjectedClip } from './timeline-projection'
import { add, compare, formatRational, parseRational, subtract, toSeconds, type Rational } from './trim'

const names: Record<View,string> = { mx:'Key mask center X (% source width)', my:'Key mask center Y (% source height)',
  mw:'Key mask width (% source width)', mh:'Key mask height (% source height)', ma:'Key mask angle (° clockwise)',
  mf:'Key feather (% short source side)', position:'Key X (%)',x:'Key X (%)',y:'Key Y (%)',scale:'Key scale multiplier',
  sx:'Horizontal scale (×)',sy:'Vertical scale (×)',rotation:'Unwrapped rotation (° clockwise)',opacity:'Key opacity (0–1)' }
const maxLong = 9223372036854775807n
const representable = (t: Rational) => t.numerator <= maxLong && t.denominator <= maxLong
const empty: Drafts = {}

export function ClipKeyframeInspector({ clip, stillPhoto=false, playhead, editingFps, onPreview, onDraft, seek, ...props }: ConfirmedEditProps & {
  clip?: ProjectedClip; stillPhoto?: boolean; playhead: Rational; editingFps: number
  onPreview(batch: SemanticBatch | null): void; onDraft?(draft: PictureDraft | null): void; seek?(t: Rational): void
}) {
  const scope = JSON.stringify([props.head?.projectId,props.head?.revisionId,props.head?.contentHash,clip?.trackId,clip?.clipId])
  const [view,setView] = useState<View>('position')
  const [pending,setPending] = useState<{ scope: string; drafts: Drafts } | null>(null)
  const drafts = pending?.scope===scope ? pending.drafts : empty
  const [selected,setSelected] = useState<string | null>(null)
  const [interval,setSelectedInterval] = useState('')
  const [timeInput,setTimeInput] = useState<{ kind:'frame'|'seconds'; raw:string } | null>(null)
  const [handleInput,setHandleInput] = useState<string | null>(null)
  const [notice,setNotice] = useState('')
  const [issue,setIssue] = useState('')
  const [reference,setReference] = useState<ScalePair | null>(null)
  const [lockedText,setLockedText] = useState<string | null>(null)
  const beforeTyping = useRef<{ row: string; drafts: Drafts } | null>(null)
  const found = clip ? editRows(clip,view,drafts) : []
  const rows = found ?? []
  const row = rows.find(k => keyTime(k)===selected)
  const intervals = rows.slice(0,-1).map((left,i)=>({ left,id:pairId(left,rows[i+1]) }))
  const segment = intervals.find(i => i.id===interval)
  const occupied = rows.find(k=>compare(k.time,playhead)===0)
  const available = !!clip && clipContainsKey(clip,playhead)
  const axisView = view==='sx' || view==='sy'
  const stage = useMemo(()=>clip ? stageChannels(clip,drafts,stillPhoto) : {},[clip,drafts,stillPhoto])
  const revision = props.head?.revisionId, clipId = clip?.clipId
  useLayoutEffect(()=>{
    if (onDraft && stage.channels && revision && clipId && !props.disabled) onDraft({ revisionId:revision,clipId,channels:stage.channels })
    return ()=>onDraft?.(null)
  },[onDraft,revision,clipId,stage,props.disabled])
  useLayoutEffect(()=>{ setPending(null); setSelected(null); setSelectedInterval(''); setTimeInput(null); setHandleInput(null); setReference(null); setLockedText(null); setIssue(''); setNotice('')
    if (!clip?.layer?.mask) setView(v=>v.startsWith('m') ? 'position' : v)
  },[scope,!!clip?.layer?.mask])
  const reset = () => { setPending(null); setSelectedInterval(''); setSelected(null); setHandleInput(null); setTimeInput(null); setIssue(''); setNotice(''); setReference(null); setLockedText(null) }
  function change(next: Row[]) {
    setPending({ scope,drafts:setRows(drafts,view,next) }); setIssue(''); setNotice('')
  }
  function select(k: Row) {
    setSelected(keyTime(k)); setTimeInput(null); setIssue(''); setNotice(''); setReference(null); setLockedText(null)
  }
  function atCursor() {
    if (!clip || !available || !found) return
    if (occupied) { select(occupied); setNotice('Selected the existing key at the playhead. Nothing was replaced.'); return }
    try { const k=sampleRow(clip,view,rows,playhead); change([...rows,k]); select(k) }
    catch(error) { setIssue(String(error)) }
  }
  function move() {
    if (!clip || !row || !timeInput) return
    const local = timeInput.kind==='seconds' && parseRational(timeInput.raw)
    const next = local ? add(clip.start,local) : timeInput.kind==='frame' ? atLocalFrame(clip,timeInput.raw,editingFps) : null
    if (!next || !representable(next) || !clipContainsKey(clip,next)) { setIssue('Enter an exact time inside the clip. Its end is excluded.'); return }
    if (rows.some(k=>k!==row && compare(k.time,next)===0)) { setIssue('This time already has a key. Neither key was changed.'); return }
    const moved={ ...row,time:next }
    change(rows.map(k=>k===row ? moved : k)); select(moved)
  }
  function convertZoom() {
    if (!clip) return
    const zoom=editRows(clip,'scale',drafts) ?? []
    const scaled=(axis:number)=>zoom.map(k=>({ ...k,value:String(Math.round(axis * Number(k.value)*1e6)/1e6) }))
    setPending({scope,drafts:{...drafts,scale:[],sx:scaled(clip.transform.scaleX),sy:scaled(clip.transform.scaleY)}})
    setNotice('Review clearing zoom and replacing it with both effective scale axes, rounded to one millionth.')
  }
  function lockRatio() {
    if (!clip || !row) return
    setLockedText(null); setIssue('')
    if (reference) { setReference(null); return }
    try {
      const sample=(v:'sx'|'sy')=>Number(sampleRow(clip,v,editRows(clip,v,drafts) ?? [],row.time).value)
      setReference({ scaleX:sample('sx'),scaleY:sample('sy') })
    } catch(error) { setIssue(String(error)) }
  }
  function commitLocked() {
    if (lockedText === null || !reference || !row || !clip || !axisView) return
    try {
      const next = linkedScaleDraft(clip,drafts,view,row,lockedText,reference)
      if (next !== drafts) setPending({scope,drafts:next})
      setLockedText(null); setIssue('')
    } catch (error) { setIssue(error instanceof Error ? error.message : 'Invalid scale.') }
  }
  const frame = clip && row ? localFrame(clip,row.time,editingFps) : null
  const eligible=stage.step && lockedText===null && timeInput===null && handleInput===null && !issue
  const rawValues = Object.entries(drafts).map(([name, keys]) =>
    [name, keys.map(k => [keyTime(k), k.value, k.y, k.easing, k.controls])])
  const scopeIdentity=JSON.stringify([scope,view,selected,interval,lockedText,timeInput,handleInput,issue,rawValues,stage.step])
  return <section aria-label="Clip keyframe inspector">
    <ConfirmedClipEdit {...props} edit={views[view][0].toLowerCase()} onPreview={onPreview} onDiscardDraft={reset} inputIdentity={scopeIdentity}
      draft={eligible && stage.ranges && stage.step ? ()=>({step:stage.step!,ranges:stage.ranges!}) : null}>
      <label>Keyframe property <select aria-label="Keyframe property" value={view} disabled={handleInput!==null || timeInput!==null}
        onChange={e=>{ setView(e.target.value as View);setLockedText(null);setSelected(null);setSelectedInterval('');setReference(null);setIssue('');setNotice('') }}>
        {(Object.keys(views) as View[]).filter(v => !v.startsWith('m') || clip?.layer?.mask).map(v=><option key={v} value={v}>{views[v][0]}</option>)}
      </select></label>
      {Object.keys(drafts).length>0 && <p>Pending channels · {(Object.keys(drafts) as View[]).map(v=>views[v][0]).join(', ')}</p>}
      {!clip ? <p>Select a video clip to edit keyframes.</p> : <>
        <p>{clip.clipId} · {views[view][0]} · Values hold outside the keyed interval.</p>
        <p data-keyframe-playhead={formatRational(playhead)}>Playhead {formatRational(playhead)} s · {editingFps} fps
          {available && ' · clip '+formatRational(subtract(playhead,clip.start))+' s'}</p>
        {view==='rotation' && <p>Angles increase clockwise. Use 170° → 190° to cross +180°, or add 360° for a full clockwise turn.</p>}
        {found===null && <p>Position axes have independent intervals. Select Position X or Position Y to edit them.</p>}
        {rows.length>0 && <div className="picture-key-strip" aria-label="Placement key markers">
          {rows.map(k=><button type="button" key={keyTime(k)} aria-label={'Seek to '+keyTime(k)+' seconds'}
            style={{left:(100*toSeconds(subtract(k.time,clip.start))/toSeconds(subtract(clip.end,clip.start)))+'%'}}
            onClick={()=>{select(k);seek?.(k.time)}}>◆</button>)}</div>}
        {rows.length>0 && <ul aria-label="Keyframes">{rows.map(k=><li key={keyTime(k)}><Button type="button"
          aria-pressed={k===row} onClick={()=>select(k)}>{'Key at '+keyTime(k)+' s · clip '+formatRational(subtract(k.time,clip.start))+' s · '+displayKey(view,k)}</Button></li>)}</ul>}
        {intervals.length>0 && <fieldset><legend>Interval easing</legend>
          <label>Keyframe interval <select aria-label="Keyframe interval" value={segment?.id ?? ''} disabled={handleInput!==null}
            onChange={e=>setSelectedInterval(e.target.value)}><option value="">Select an interval</option>
            {intervals.map(i=><option key={i.id} value={i.id}>{i.id} s</option>)}</select></label>
          {segment && <><label>Interval easing <select aria-label="Interval easing" value={segment.left.easing ?? 'LINEAR'}
            onChange={e=>{change(rows.map(k=>k===segment.left?changeMode(k,e.target.value as Mode):k));setHandleInput(null)}}>
            {(Object.keys(labels) as Mode[]).map(mode=><option key={mode} value={mode}>{labels[mode]}</option>)}</select></label>
            <EasingGraph key={view+segment.id+(segment.left.easing??'LINEAR')} mode={segment.left.easing??'LINEAR'} controls={segment.left.controls}
              onUnfinished={setHandleInput} onChange={controls=>change(rows.map(k=>k===segment.left?{...k,controls}:k))}/></>}
        </fieldset>}
        <Button type="button" disabled={!found || !available || !occupied && (rows.length>=keyLimit || !representable(playhead))}
          onClick={atCursor}>{occupied?'Select key at playhead':'Add key at playhead'}</Button>
        {axisView && !!editRows(clip,'scale',drafts)?.length && <Button type="button" onClick={convertZoom}>Convert zoom to X/Y scale keys</Button>}
        {row && <div aria-label="Selected key">
          {(view==='position'?['value','y'] as const:['value'] as const).map(axis=><label key={axis}>{axis==='y'?'Key Y (%)':names[view]}
            <Input aria-label={axis==='y'?'Key Y (%)':names[view]} value={reference && lockedText!==null ? lockedText : row[axis] ?? ''}
              onFocus={()=>{beforeTyping.current={row:keyTime(row),drafts}}}
              onChange={e=>{
                if (reference) { setLockedText(e.target.value); setIssue('') }
                else change(rows.map(k=>k===row?{...k,[axis]:e.target.value}:k))
              }}
              onBlur={commitLocked} onKeyDown={e=>{
                if (e.key==='Enter') commitLocked()
                if (e.key==='Escape') {
                  if (reference) { setLockedText(null); setIssue('') }
                  else if (beforeTyping.current?.row===keyTime(row)) {
                    setPending({scope,drafts:beforeTyping.current.drafts});setIssue('')
                  }
                }
              }}/></label>)}
          {axisView && <Button type="button" aria-pressed={!!reference} onClick={lockRatio}>Lock scale aspect</Button>}
          <label>Clip-local editing frame <Input aria-label="Clip-local editing frame"
            value={timeInput?.kind==='frame'?timeInput.raw:frame?.denominator===1n?String(frame.numerator):''}
            onKeyDown={e=>{if(e.key==='Escape'){setTimeInput(null);setIssue('')}}}
            onChange={e=>{setTimeInput({kind:'frame',raw:e.target.value});setIssue('')}}/></label>
          <label>Clip-local time (rational seconds) <Input aria-label="Clip-local time (rational seconds)"
            value={timeInput?.kind==='seconds'?timeInput.raw:formatRational(subtract(row.time,clip.start))}
            onKeyDown={e=>{if(e.key==='Escape'){setTimeInput(null);setIssue('')}}}
            onChange={e=>{setTimeInput({kind:'seconds',raw:e.target.value});setIssue('')}}/></label>
          <Button type="button" onClick={move}>Move selected key</Button>
          <Button type="button" onClick={()=>{change(rows.filter(k=>k!==row));setReference(null);setLockedText(null);setSelected(null);setTimeInput(null);setHandleInput(null)}}>Delete selected key</Button>
        </div>}
        {notice && <p role="status">{notice}</p>}{issue && <p role="alert">{issue}</p>}{stage.error && <p>{stage.error}</p>}
        {rows.length>0 && <Button type="button" onClick={()=>{change([]);setReference(null);setLockedText(null);setSelected(null);setTimeInput(null);setHandleInput(null)}}>Clear all {view} keys</Button>}
        {Object.keys(drafts).length>0 && <Button type="button" onClick={reset}>Discard keyframe draft</Button>}
      </>}
    </ConfirmedClipEdit>
  </section>
}
