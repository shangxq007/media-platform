import { useState, useLayoutEffect, useCallback } from 'react'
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
  const [choice, chooseSource] = useState<Pin>()
  const candidate = choice?.artifactId ?? ''
  const [denied, setDenied] = useState(false)
  const deny = useCallback(() => {
    setDenied(true); choose(''); chooseSource(undefined); show(false); mark(''); setTrim(''); setBrowse(false)
  }, [])
  function select(key: string) {
    mark('')
    chooseSource(key ? sources.find(row => row.artifactId === key) : undefined)
  }
  const [ready, show] = useState(false)
  const occurrences = tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const family = selected ? pictureFamily(sources, selected, tracks) : []
  const uses = family.filter(row => row.relation === 'Direct')
  const seen = new Set<string>()
  const repeated = new Set<string>()
  for (const {clipId} of occurrences) {
    if (seen.has(clipId)) repeated.add(clipId)
    seen.add(clipId)
  }
  const distinct = family.filter(row => !repeated.has(row.clip.clipId))
  const current = distinct.find(row => row.clip.clipId === id)
  function label(row: typeof family[number]) {
    const group = family.filter(item => same(item.source, row.source))
    const index = group.indexOf(row) + 1
    const {clip:c, source, track} = row
    const position = zh ? '第 ' + index + ' 处，共 ' + group.length + ' 处' : 'Placement ' + index + ' of ' + group.length
    return [position, track, time(c.start) + ' s – ' + time(c.end) + ' s', toSeconds(c.start).toFixed(3) + ' s', source.name].join(' · ')
  }
  const clip = current?.clip
  const original = current?.source ?? selected
  const counts = new Map<string, number>()
  for (const row of sources) counts.set(row.artifactId,(counts.get(row.artifactId) ?? 0)+1)
  const uniqueSources = sources.filter(r => counts.get(r.artifactId) === 1)
  const options = uniqueSources.filter(r => !same(r,original) && r.streams.some(s => s.kind === 'VIDEO'))
  const next = options.find(r => same(choice, r))
  const identical = !!next && next.contentDigest === original?.contentDigest
  const [browse, setBrowse] = useState(false)
  const videos = next?.streams.filter(s => s.kind === 'VIDEO')
  const stream = videos?.length === 1 ? videos[0] : undefined
  const still = !!stream?.stillImageAspect
  const limit = parseRational(stream?.duration)
  const [trim, setTrim]=useState('')
  const start = still ? parseRational('0') : trim ? parseRational(trim) : clip?.sourceStart
  const end = start && clip && add(start,subtract(clip.end,clip.start))
  const fits = !!start && start.numerator>=0n && !!end && !!limit && compare(end,limit)<=0
  const length = clip && time(subtract(clip.end,clip.start))
  const scope = JSON.stringify([actorScope, props.tenant, props.head?.projectId, props.head?.revisionId, props.head?.contentHash, id,trim,stream?.streamId,stream?.duration,still,aspect,original?.artifactId, original?.contentDigest, candidate, next?.contentDigest])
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
  const enabled = clip && original && counts.get(original.artifactId) === 1 && !identical && original?.streams.some(s => s.kind==='VIDEO' && s.streamId===clip.mediaStreamId) && clip.rate.numerator === clip.rate.denominator && clip.direction === 'FORWARD' && !clip.freezePosition
  const comparable = !!(enabled && next && stream && fits && props.tenant && props.head)
  useLayoutEffect(() => {
    if (!comparable) {
      show(false)
      mark('')
      measure(undefined)
    }
  }, [comparable])


  useLayoutEffect(()=>{
    choose('');chooseSource(undefined);show(false);mark('');setTrim('');chooseReset(''); setBrowse(false)
  },[actorScope, props.tenant,props.head?.projectId,props.head?.contentHash,selected?.artifactId,selected?.contentDigest,props.head?.revisionId])
  useLayoutEffect(()=>{
    const dirty=!!candidate && !!selected
    onPictureDirty?.(dirty);onSourceDirty?.(dirty)
    return ()=>{onPictureDirty?.(false);onSourceDirty?.(false)}
  },[candidate,selected,onPictureDirty,onSourceDirty])
  if (denied) return <p role="alert">{zh?'无法读取画面。请确认权限后刷新，再到历史记录核对结果。':'Access lost. Check permissions, reload and verify history.'}</p>
  return <ConfirmedClipEdit {...props} edit="picture update" rangeScope={JSON.stringify(['picture',props.tenant,actorScope,props.head?.projectId,'main'])}
    rangeLabels={{preview:zh?'预览画面替换':'Preview picture update',cancel:zh?'取消替换':'Cancel picture update',retry:zh?'核对原替换请求':'Retry confirmed picture update',result:zh?'预览摘要':'Preview hash',unknown:zh?'结果待核对，请检查历史。重试只发送原请求。':'Outcome unknown. Check history. Retry sends only the original batch.',verified:zh?'已确认替换':'Verified picture update'}}
    confirmLabel={zh?'确认画面替换':'Confirm picture update'} rangeDenied={deny}
    inputIdentity={JSON.stringify([scope,fit,relative])} keepRejectedDraft
    onConflict={() => { show(false); mark('') }}
    draft={original && enabled && next && stream && fits && relative > 0 && (!adjust || fit) && ready && review === scope ? () => {
      const steps: [SemanticStep,...SemanticStep[]] = [{ definitionId: 'timeline.clip.picture-source.replace', target: { clipId: clip.clipId }, parameters: {
        fromArtifactId: original.artifactId, fromContentDigest: original.contentDigest, fromStreamId: clip.mediaStreamId,
        artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: stream.streamId, sourceStart: time(start!),
      } }]
      if (fit) steps.push({definitionId:'timeline.clip.transform.set',target:{clipId:clip.clipId},
        parameters:videoTransformParameters({...IDENTITY_VIDEO_TRANSFORM,scaleX,scaleY,positionX:(1-scaleX)/2,positionY:(1-scaleY)/2})})
      return {steps, pictureEnd:time(clip.end), ranges: [framing,label(current) + (zh?' · 仅此处':' only') + ' · [' + time(clip.start) + ', ' + time(clip.end) + ') s',
        still ? (zh?'静帧保持 · ':'Hold · ') + length + ' s' : (zh?'源区间 [':'Source [') + time(start!) + ', ' + time(end!) + ') s',
        original.name + ' · ' + original.contentDigest, next.name + ' · ' + next.contentDigest, zh?'保留独立音轨和其他位置。':'Independent audio and all other placements stay pinned.'],
    }} : null}>
    {selected && original ? <>
    <p>{selected.name} · {zh?'直接使用 '+uses.length+' 处':'Direct placements: '+uses.length}</p>
    <p>{zh?'只显示可见的轨道和版本，其他位置可能也在使用。':'Only visible tracks and versions are listed. Other uses may exist.'}</p>
    {selected.previous && !sources.some(r => same(r,selected.previous)) && <p>{zh?'原版本暂不可用，关联范围未知。':'Parent unavailable. Family impact unknown.'}</p>}
    {!family.length && <p role="status">{zh?'没有可替换的位置，请选择时间线上的素材。':'No placement here. Choose a source used on the timeline.'}</p>}
    <label>{zh?'替换位置':'Occurrence to update'} <select style={{maxWidth:'100%'}} value={clip?.clipId ?? ''} onChange={e => {
      show(false); choose(e.target.value); setTrim(''); select(''); mark('')
    }}>
      <option value="">{zh?'选择一个位置':'Choose one placement'}</option>
      {distinct.map(row => <option key={row.clip.clipId} value={row.clip.clipId}>{label(row)}</option>)}
    </select></label>
    {family.length !== distinct.length && <p role="alert">{zh?'位置标识重复，请刷新。':'Ambiguous placement. Refresh the timeline.'}</p>}
    {current && <p style={{overflowWrap:'anywhere'}}>{label(current)}</p>}
    <details style={{overflowWrap:'anywhere'}}>
      <summary>{zh?'位置与来源标识':'Placement and source IDs'}</summary>
      {distinct.map(({clip:c, relation, source, track}) => <p key={c.clipId}>
        {track} · {time(c.start)} s · {source.name} · {c.clipId} · {source.artifactId} · {source.contentDigest} · {relation}
      </p>)}
    </details>
    {distinct.filter(row=>row.relation !== 'Direct').map(row=><div key={row.clip.clipId}>
      {row.relation === 'Sibling' && <span>{zh?'只共用原素材，不继承其他处理。':'Shared parent only. Processing is not carried over.'}</span>}
      <button type="button" onClick={()=>{
        show(false);setTrim('');choose(row.clip.clipId);select(selected.artifactId);mark('')
      }}>{zh?'对比':'Compare'} {selected.name} · {label(row)}</button>
    </div>)}
    {clip && props.tenant && props.head && <details key={scope} open={browse} onToggle={e=>setBrowse(e.currentTarget.open)}>
      <summary>{zh ? '并排查看项目静帧' : 'Compare project stills'}</summary>
      <div style={{display:'flex', flexWrap:'wrap',gap:8}}>
        {browse && uniqueSources.map(row => {
          const pin = row.streams.find(s => s.stillImageAspect)
          if (!pin || same(row, original)) return null
          return <button type="button" key={row.artifactId} aria-pressed={row === next}
            onClick={() => {if (row !== next || trim) {show(false);setTrim('');select(row.artifactId)}}}>
            <BoardImage onDenied={deny} tenant={props.tenant!} project={props.head!.projectId} still source={{artifactId:row.artifactId,
              contentDigest:row.contentDigest,streamId:pin.streamId}}/>
            <br/>{row.name} · {row.contentDigest.slice(0,12)}
          </button>
        })}
      </div>
    </details>}
    <label>{zh?'候选版本':'Compare version'} <select style={{maxWidth:'100%'}} value={next?.artifactId ?? ''} onChange={e => { show(false); setTrim('');select(e.target.value) }}>
      <option value="">{zh?'选择候选画面':'Choose a picture'}</option>
      {options
        .map(r => <option key={r.artifactId} value={r.artifactId}>{r.name} · {r.contentDigest.slice(0,12)} · {occurrences.filter(c => c.artifactId === r.artifactId && c.contentDigest === r.contentDigest).length}{zh?' 处':' uses'}</option>)}
    </select></label>
    {clip && !options.length && <p role="status">{zh?'暂无可用候选，请刷新素材列表。':'No alternatives. Refresh your sources.'}</p>}
    {candidate && !next && <p role="alert">{zh?'版本已失效或不唯一，请重新选择。':'Version unavailable or ambiguous. Reselect a picture.'}</p>}
    {clip && !enabled && <p>{identical ? (zh?'内容相同，无需替换。':'Same content. No change.') :
      (zh?'请检查素材流，并选择正向常速片段。':'Check the source stream and choose a forward, normal-speed picture.')}</p>}
    <p>{zh?'未确认的选择不会保存。重新打开后请重新选择。':'Unconfirmed choices are discarded on close. Select again after reopening.'}</p>
    {clip && next && !still && <label>{zh?'新素材入点（秒）':'Replacement in-point (seconds)'}<input value={trim} placeholder={time(clip.sourceStart)} onChange={e=>{mark('');show(false);setTrim(e.target.value)}}/></label>}
    {custom && clip && next && <label><input type="checkbox" checked={reset===scope} onChange={e=>{mark('');chooseReset(e.target.checked?scope:'')}}/>{zh?'替换原构图并重新居中适配':'Replace current framing with centered fit'}</label>}
    {clip && next && !stream && <p role="alert">{zh?'需选择只含一个画面流的版本。':'Choose a version with one picture stream.'}</p>}
    {clip && next && stream && !fits && <p role="alert">{zh?'入点无效或素材时长不足':'Invalid in-point or insufficient footage'}</p>}
    {clip && next && !identical && fits && <p role="status">
      {zh ? '只更新这个位置' : 'Update this placement only'} [{time(clip.start)}, {time(clip.end)}) s · {original.name} → {next.name}.
      {' '}{still ? (zh ? '静帧保持 ' : 'Hold still for ') + length + ' s' : (zh ? '素材区间 ' : 'Source ') + '[' + time(start!) + ', ' + time(end!) + ') s'}.
      {' '}{zh ? '保留画面效果、字幕和独立音轨。' : 'Keep effects, captions and separate audio.'}
      {relative > 0 && framing}
    </p>}
    {enabled && fits && next && props.tenant && props.head && <PicturePair key={scope} onDenied={deny} tenant={props.tenant} project={props.head.projectId}
      clip={clip} proposalStart={toSeconds(start!)} a={original} b={next} aspect={aspect} measured={ratio=>measure({scope,ratio})} availability={show} />}
    {comparable && ready && relative > 0 && (!adjust || fit) && <button type="button" aria-pressed={review === scope} onClick={() => mark(scope)}>{zh?'核对这组画面':'Review this pair'}</button>}
    {candidate && <button type="button" onClick={()=>{select('');show(false);mark('');setTrim('')}}>{zh?'放弃选择':'Discard picture choice'}</button>}
    </>:null}
  </ConfirmedClipEdit>
}
