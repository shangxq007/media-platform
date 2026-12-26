import { useState, useLayoutEffect } from 'react'
import { PicturePair } from './ShotRenditionEdit'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { AssetSourcePin } from './gateways'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { videoTransformParameters, IDENTITY_VIDEO_TRANSFORM, type ProjectedTrack } from './timeline-projection'
import { useTranslation } from '../../localization'
import { BoardImage } from '../storyboard/BoardPreview'
import { add, toSeconds, compare, subtract, parseRational, formatRational as time } from './trim'

export type PictureReview = ConfirmedEditProps & { tracks: readonly ProjectedTrack[]; aspect?:number; onPictureDirty?:(value:boolean)=>void }

type Pin = NonNullable<AssetSourcePin['previous']>
function same(a: Pin | undefined, b: Pin | undefined) {
  return !!a && !!b && a.artifactId === b.artifactId && a.contentDigest === b.contentDigest
}

// Only visible, exact one-hop relationships. Never substitute the sibling's processing.
export function pictureFamily(sources: readonly AssetSourcePin[], selected: AssetSourcePin, tracks: readonly ProjectedTrack[]) {
  const parent = sources.find(r => same(r, selected.previous))
  return tracks.filter(t => t.type === 'VIDEO').flatMap(track => track.clips.flatMap(clip => {
    const source = sources.find(r => r.artifactId === clip.artifactId && r.contentDigest === clip.contentDigest)
    if (!source) return []
    const relation = same(source,selected) ? 'Direct' : same(source,parent) ? 'Parent'
      : same(source.previous,selected) ? 'Derived' : parent && same(parent,source.previous) ? 'Sibling' : undefined
    return relation ? [{source, clip, relation, track:track.name || track.trackId}] : []
  }))
}

/** Pick one occurrence, independently of the audio track. A new head invalidates the comparison. */
export function PictureUpdate({ sources, selected, tracks, aspect, actorScope, onPictureDirty, onSourceDirty, ...props }: PictureReview & {
  actorScope?:string; onSourceDirty?:(value:boolean)=>void; sources: readonly AssetSourcePin[]; selected?: AssetSourcePin
}) {
  const zh = useTranslation().locale.startsWith('zh')
  const [id, choose] = useState('')
  const [candidate, select] = useState('')
  const [ready, show] = useState(false)
  const occurrences = tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const family = selected ? pictureFamily(sources, selected, tracks) : []
  const uses = family.filter(row => row.relation === 'Direct')
  const current = family.find(row => row.clip.clipId === id)
  const clip = current?.clip
  const original = current?.source ?? selected
  const next = sources.find(r => candidate === r.artifactId && !same(r,original))
  const stream = next?.streams.find(s => s.kind === 'VIDEO')
  const still = !!stream?.stillImageAspect
  const limit = parseRational(stream?.duration)
  const [trim, setTrim]=useState('')
  const start = still ? parseRational('0') : trim ? parseRational(trim) : clip?.sourceStart
  const end = start && clip && add(start,subtract(clip.end,clip.start))
  const fits = !!start && start.numerator>=0n && !!end && !!limit && compare(end,limit)<=0
  const length = clip && time(subtract(clip.end,clip.start))
  const scope = JSON.stringify([props.tenant, props.head?.projectId, props.head?.revisionId, props.head?.contentHash, id,trim,stream?.streamId,aspect,original?.artifactId, original?.contentDigest, candidate, next?.contentDigest])
  const [geometry, measure] = useState<{scope:string;ratio:number}>()
  const ratio = geometry?.scope === scope ? geometry.ratio : undefined
  const relative = ratio && aspect ? ratio / aspect : 0
  const offAspect = relative > 0 && Math.abs(relative - 1) > 0.000001
  const neutral = clip && !clip.transform.pivot && !clip.positionKeys?.length && !clip.scaleKeys?.length &&
    JSON.stringify(videoTransformParameters(clip.transform)) === JSON.stringify(videoTransformParameters(IDENTITY_VIDEO_TRANSFORM))
  const scaleX = Math.min(1,relative), scaleY = Math.min(1,1/relative)
  const [reset,chooseReset]=useState('')
  const custom=!!clip && !neutral
  const adjust=offAspect||custom
  const fit = adjust && (neutral || (reset===scope && clip && !clip.transform.pivot && !clip.positionKeys?.length && !clip.scaleKeys?.length)) && scaleX >= 0.1 && scaleY >= 0.1
  const framing = adjust ? (fit ? (zh?'完整显示并居中，保留边栏':'Fit entire frame, centered with bars') +
    ' · ' + (scaleX*100).toFixed(2) + '% × ' + (scaleY*100).toFixed(2) + '%' :
    (zh?'当前构图无法自动适配，请先检查变换。':'Cannot fit safely over this transform.')) : (zh?'保持当前构图':'Keep framing')
  const [review, mark] = useState('')
  const enabled = clip && clip.rate.numerator === clip.rate.denominator && clip.direction === 'FORWARD' && !clip.freezePosition

  useLayoutEffect(()=>{
    choose('');select('');show(false);mark('');setTrim('');chooseReset('')
  },[selected?.artifactId,selected?.contentDigest,props.head?.revisionId])
  useLayoutEffect(()=>{
    const dirty=!!candidate && !!selected
    onPictureDirty?.(dirty);onSourceDirty?.(dirty)
    return ()=>{onPictureDirty?.(false);onSourceDirty?.(false)}
  },[candidate,selected,onPictureDirty,onSourceDirty])
  return <ConfirmedClipEdit {...props} edit="picture update" rangeScope={JSON.stringify(['picture',props.tenant,actorScope,props.head?.projectId,'main'])}
    rangeLabels={{preview:zh?'预览画面替换':'Preview picture update',cancel:zh?'取消替换':'Cancel picture update',retry:zh?'核对原替换请求':'Retry confirmed picture update',result:zh?'预览摘要':'Preview hash',unknown:zh?'结果待核对，请检查历史。重试只发送原请求。':'Outcome unknown. Check history. Retry sends only the original batch.',verified:zh?'已确认替换':'Verified picture update'}}
    confirmLabel={zh?'确认画面替换':'Confirm picture update'} rangeDenied={()=>{show(false);select('');mark('')}}
    inputIdentity={JSON.stringify([scope,fit,relative])} keepRejectedDraft
    onConflict={() => { show(false); mark('') }}
    draft={original && enabled && next && stream && fits && relative > 0 && (!adjust || fit) && ready && review === scope ? () => {
      const steps: [SemanticStep,...SemanticStep[]] = [{ definitionId: 'timeline.clip.picture-source.replace', target: { clipId: clip.clipId }, parameters: {
        fromArtifactId: original.artifactId, fromContentDigest: original.contentDigest, fromStreamId: clip.mediaStreamId,
        artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: stream.streamId, sourceStart: time(start!),
      } }]
      if (fit) steps.push({definitionId:'timeline.clip.transform.set',target:{clipId:clip.clipId},
        parameters:videoTransformParameters({...IDENTITY_VIDEO_TRANSFORM,scaleX,scaleY,positionX:(1-scaleX)/2,positionY:(1-scaleY)/2})})
      return {steps, pictureEnd:time(clip.end), ranges: [framing,clip.clipId + ' only · [' + time(clip.start) + ', ' + time(clip.end) + ') s',
        still ? 'Hold · ' + length + ' s' : 'Source [' + time(start!) + ', ' + time(end!) + ') s',
        original.name + ' · ' + original.contentDigest, next.name + ' · ' + next.contentDigest, 'Independent audio and all other placements stay pinned.'],
    }} : null}>
    {selected && original ? <>
    <p>{uses.length} direct picture placements · {selected.name} · {selected.artifactId} · {selected.contentDigest.slice(0,12)}</p>
    <p>Showing visible versions and tracks only. Missing or older sources may have other uses.</p>
    {selected.previous && !sources.some(r => same(r,selected.previous)) && <p>Parent unavailable. Family impact unknown.</p>}
    {family.map(({clip:c, relation, source, track}) => <div key={c.clipId}>
      {relation} · {source.name} · {source.artifactId} · {track} [{time(c.start)}, {time(c.end)}) s
      {relation === 'Sibling' && <span> · Shared parent only. This does not carry over the sibling’s processing.</span>}
      {relation !== 'Direct' && <button type="button" onClick={() => {
        if (id !== c.clipId || candidate !== selected.artifactId) show(false)
        choose(c.clipId); select(selected.artifactId); mark('')
      }}>Compare {selected.name} at {time(c.start)} s · {track}</button>}
    </div>)}
    <label>Occurrence to update <select value={clip?.clipId ?? ''} onChange={e => { show(false); choose(e.target.value); setTrim(''); select('') }}>
      <option value="">Choose one placement</option>
      {family.map(({clip:c, track, source}) => <option key={c.clipId} value={c.clipId}>{time(c.start)} s · {track} · {source.name} · {c.clipId}</option>)}
    </select></label>
    {clip && props.tenant && props.head && <details>
      <summary>{zh ? '并排查看项目静帧' : 'Compare project stills'}</summary>
      <div style={{display:'flex', flexWrap:'wrap',gap:8}}>
        {sources.map(row => {
          const pin = row.streams.find(s => s.stillImageAspect)
          if (!pin || same(row, original)) return null
          return <button type="button" key={row.artifactId} aria-pressed={row === next}
            onClick={() => {show(false);setTrim('');select(row.artifactId)}}>
            <BoardImage tenant={props.tenant!} project={props.head!.projectId} still source={{artifactId:row.artifactId,
              contentDigest:row.contentDigest,streamId:pin.streamId}}/>
            <br/>{row.name} · {row.contentDigest.slice(0,12)}
          </button>
        })}
      </div>
    </details>}
    <label>Compare version <select value={next?.artifactId ?? ''} onChange={e => { show(false); setTrim('');select(e.target.value) }}>
      <option value="">Choose a picture</option>
      {sources.filter(r => !same(r, original) && r.streams.some(s => s.kind === 'VIDEO'))
        .map(r => <option key={r.artifactId} value={r.artifactId}>{r.name} · {r.contentDigest.slice(0,12)} · {occurrences.filter(c => c.artifactId === r.artifactId && c.contentDigest === r.contentDigest).length} uses</option>)}
    </select></label>
    {clip && !enabled && <p>Choose a forward, normal-speed picture.</p>}
    <p>{zh?'未确认的选择不会保存。重新打开后请重新选择。':'Unconfirmed choices are discarded on close. Select again after reopening.'}</p>
    {clip && next && !still && <label>{zh?'新素材入点（秒）':'Replacement in-point (seconds)'}<input value={trim} placeholder={time(clip.sourceStart)} onChange={e=>{mark('');show(false);setTrim(e.target.value)}}/></label>}
    {custom && clip && next && <label><input type="checkbox" checked={reset===scope} onChange={e=>{mark('');chooseReset(e.target.checked?scope:'')}}/>{zh?'替换原构图并重新居中适配':'Replace current framing with centered fit'}</label>}
    {clip && next && !fits && <p role="alert">{zh?'入点无效或素材时长不足':'Invalid in-point or insufficient footage'}</p>}
    {clip && next && fits && <p role="status">
      {zh ? '只更新这个位置' : 'Update this placement only'} [{time(clip.start)}, {time(clip.end)}) s · {original.name} → {next.name}.
      {' '}{still ? (zh ? '静帧保持 ' : 'Hold still for ') + length + ' s' : (zh ? '素材区间 ' : 'Source ') + '[' + time(start!) + ', ' + time(end!) + ') s'}.
      {' '}{zh ? '保留画面效果、字幕和独立音轨。' : 'Keep effects, captions and separate audio.'}
      {relative > 0 && framing}
      {!fits && (zh ? ' 可用时长不足，不能替换。' : ' Not enough usable duration for this placement.')}
    </p>}
    {enabled && fits && next && props.tenant && props.head && <PicturePair key={scope} tenant={props.tenant} project={props.head.projectId}
      clip={clip} proposalStart={toSeconds(start!)} a={original} b={next} aspect={aspect} measured={ratio=>measure({scope,ratio})} availability={show} />}
    {ready && relative > 0 && (!adjust || fit) && scope !== review && <button type="button" onClick={() => mark(scope)}>Review this pair</button>}
    {candidate && <button type="button" onClick={()=>{select('');show(false);mark('');setTrim('')}}>{zh?'放弃选择':'Discard picture choice'}</button>}
    </>:null}
  </ConfirmedClipEdit>
}
