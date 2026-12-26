import { useEffect, useRef, useState } from 'react'
import { ShotDeliveryPanel } from './ShotDeliveryPanel'
import { assetGateway, listShotRenditions } from '../../api/app/asset.gateway'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { AssetSourcePin } from './gateways'
import type { ProjectedClip, ProjectedTrack } from './timeline-projection'
import { add, subtract, toSeconds, formatRational as time } from './trim'

import { useTranslation } from '../../localization'
import { clockCursor, sourceTimeAt } from './timeline-preview'

function shotId(row: AssetSourcePin) {
  return row.shotRendition?.intent?.shotId ?? row.shotRendition?.cameraSource?.shotId
}

export function PicturePair({ tenant, project, clip, a, b, availability, aspect, measured, proposalStart, onDenied }: {
  onDenied?:()=>void; proposalStart?:number; aspect?:number; measured?:(ratio:number)=>void
  tenant: string; project: string; clip: ProjectedClip; a: AssetSourcePin; b: AssetSourcePin; availability: (value: boolean) => void
}) {
  const zh = useTranslation().locale.startsWith('zh')
  const left = useRef<HTMLVideoElement>(null)
  const right = useRef<HTMLVideoElement>(null)
  const before = useRef<HTMLImageElement>(null)
  const image = useRef<HTMLImageElement>(null)
  const held = !!a.streams.find(s=>s.streamId===clip.mediaStreamId)?.stillImageAspect
  const [grid, dimensions] = useState("")
  const still = !!b.streams.find(s => s.kind === 'VIDEO')?.stillImageAspect
  const [offset, seek] = useState(0)
  const startAt = useRef(0)
  const [playing, play] = useState(false)
  const [failed, fail] = useState(false)
  const [ready, show] = useState(false)
  const duration = toSeconds(subtract(clip.end, clip.start))
  const position = add(clip.start, clockCursor(offset))
  const seconds = toSeconds(sourceTimeAt(clip, position))
  useEffect(() => {
    if (failed) return
    const request = new AbortController()
    const urls: string[] = []
    const videos = [left.current, right.current]
    void Promise.all([a, b].map(async (row, i) => {
      const result = await assetGateway.readSourceContent(tenant, project, row.artifactId, request.signal)
      if (!result.ok) {
        if (!request.signal.aborted && ['UNAUTHENTICATED','AUTHORIZATION_DENIED','AUTHORIZATION_CONTEXT_MISMATCH'].includes(result.code)) onDenied?.()
        throw Error()
      }
      if (request.signal.aborted) return
      const bytes = await result.value.arrayBuffer()
      const digest = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), v => v.toString(16).padStart(2,'0')).join('')
      if (request.signal.aborted) return
      if (digest !== row.contentDigest) throw Error()
      const url = URL.createObjectURL(result.value)
      urls.push(url)
      const element = videos[i] ?? (i ? image : before).current
      if(element)element.src=url
    })).catch(() => { if (!request.signal.aborted) fail(true) })
    return () => {
      request.abort()
      videos.forEach(video => { if(!video)return; video.pause(); video.removeAttribute('src'); video.load() })
      urls.forEach(url => URL.revokeObjectURL(url))
    }
  }, [tenant, project, a, b, failed, still, held, onDenied])
  useEffect(() => {
    if (ready || failed || playing) return
    const timeout = window.setTimeout(() => fail(true), 15000)
    return () => window.clearTimeout(timeout)
  }, [ready, failed, playing])
  function sync() {
    if ((held && !before.current?.naturalWidth) || (still && !image.current?.naturalWidth)) return
    const pair = [left.current,right.current].filter((v):v is HTMLVideoElement=>!!v)
    if(pair.length!==Number(!held)+Number(!still))return
    if (pair.some(v => !v || v.readyState < 1)) return
    for (const video of pair) {
      const at = video===right.current && proposalStart!==undefined ? proposalStart+offset : seconds
      if (at >= video.duration) { fail(true); return }
      if (Math.abs(video.currentTime - at) > 0.0005) video.currentTime = at
    }
    show(pair.every(v => v && !v.seeking && v.readyState >= 2))
  }
  useEffect(sync, [seconds,offset,proposalStart])
  useEffect(() => {
    availability(!failed && ready && !playing)
  }, [availability, failed, ready, playing])
  // One timeline clock drives both muted decoders, including reverse and rate edits.
  // Wait for the matching pair before requesting another frame.
  useEffect(() => {
    if (!playing || failed) return
    const origin = performance.now() - startAt.current * 1000
    let frame = 0
    function advance(now: number) {
      const elapsed = (now - origin) / 1000
      if (elapsed >= duration) { play(false); return }
      if ((held || (left.current && !left.current.seeking)) && (still || (right.current && !right.current.seeking))) seek(Math.max(0, elapsed))
      frame = requestAnimationFrame(advance)
    }
    frame = requestAnimationFrame(advance)
    return () => cancelAnimationFrame(frame)
  }, [playing, failed, duration, still, held])
  if (failed) return <p role="alert">{zh?'无法核对画面。请检查读取权限，重新选择版本。':'Picture comparison unavailable. Check access and reselect a version.'}</p>
  return <fieldset>
    <legend>A/B · {zh?'时间线':'timeline'} {time(position)} s · A {held?(zh?'静帧':'still'):seconds.toFixed(3)+' s'} · B {still?(zh?'静帧':'still'):((proposalStart??seconds-offset)+offset).toFixed(3)+' s'}</legend>
    {[a, b].map((row, i) => <figure key={row.artifactId} style={{ display:'inline-block', width:'46%', margin:'1%' }}>
      <figcaption style={{overflowWrap:'anywhere'}}>{i ? (zh?'B 候选':'B Proposed') : (zh?'A 当前':'A Current')} · {row.shotRendition?.shotVersion ?? row.contentDigest.slice(0,12)} · {row.name} {i===1 ? grid : ""}</figcaption>
      {(i ? still : held) ? <img ref={i?image:before} alt={row.name} style={{width:'100%',objectFit:'contain',aspectRatio:aspect,background:'black'}} onLoad={e=>{
        if(i)measured?.(e.currentTarget.naturalWidth/e.currentTarget.naturalHeight)
        sync()
      }} onError={() => fail(true)} /> :
      <video aria-label={zh ? (i?'画面 B':'画面 A') : i ? 'Picture B' : 'Picture A'} ref={i ? right : left} muted playsInline preload="auto"
        style={{ width:'100%', objectFit:"contain", aspectRatio:aspect, background:"black", visibility: ready || playing ? 'visible' : 'hidden' }}
        onError={() => fail(true)} onLoadedMetadata={e=>{if(i){
          dimensions(e.currentTarget.videoWidth+" × "+e.currentTarget.videoHeight)
          measured?.(e.currentTarget.videoWidth/e.currentTarget.videoHeight)
        }
        sync()}} onLoadedData={sync} onSeeked={sync} />}
    </figure>)}
    {!playing && !ready && <p role="status">{zh?'正在核对画面…':'Checking pictures…'}</p>}
    <button type="button" disabled={!ready && !playing} onClick={() => {
      startAt.current = duration - offset < 0.04 ? 0 : offset
      play(!playing)
    }}>{zh ? (playing?'暂停对比':'播放对比') : playing ? 'Pause comparison' : 'Play comparison'}</button>
    <label>{zh?'对比画面':'Compare pictures'} <input type="range" min={0} max={Math.max(0,duration - 0.001)} step="0.001" value={offset}
      onChange={e => { play(false); show(false); seek(e.currentTarget.valueAsNumber) }} /></label>
  </fieldset>
}

export function ShotRenditionEdit({ project, tracks, ...props }: ConfirmedEditProps & {
  project: string; refId?: string; tracks: readonly ProjectedTrack[]
}) {
  const [available, setAvailable] = useState(false)
  const [placement, choosePlacement] = useState('')
  const [replacement, chooseReplacement] = useState<{ target: string; id: string; digest: string; stream: string }>()
  const [refresh, setRefresh] = useState(0)
  const [catalog, setCatalog] = useState<{ scope: string; rows: readonly AssetSourcePin[]; failed: boolean }>()
  const clips = tracks.filter(track => track.type === 'VIDEO').flatMap(track => track.clips)
  const clip = clips.find(item => item.clipId === placement)
  const { tenant } = props
  const artifact = clip?.artifactId, digest = clip?.contentDigest
  const target = JSON.stringify([tenant, project, props.refId, clip?.trackId, placement, artifact, digest, clip?.mediaStreamId])
  const scope = JSON.stringify([target, props.head?.revisionId, props.head?.contentHash])
  useEffect(() => {
    setAvailable(false)
    if (!tenant || !artifact || !digest) return
    const request = new AbortController()
    void listShotRenditions(tenant, project, artifact, digest, request.signal).then(result => {
      if (!request.signal.aborted) setCatalog({ scope, rows: result.ok ? result.value : [], failed: !result.ok })
    })
    return () => request.abort()
  }, [tenant, project, artifact, digest, scope, refresh])
  const rows = catalog?.scope === scope ? catalog.rows : []
  const current = rows.find(row => row.artifactId === artifact && row.contentDigest === digest)
  const shot = current?.shotRendition
  const alternatives = rows.filter(row => row.artifactId !== artifact && current && shotId(current) && shotId(row) === shotId(current))
  const next = replacement?.target === target ? alternatives.find(row =>
    row.artifactId === replacement.id && row.contentDigest === replacement.digest && row.mediaStreamId === replacement.stream) : undefined
  return <><ShotDeliveryPanel {...props} project={project} placement={shot ? placement : undefined} enhancementPlacement={clip} tracks={tracks} />
    <ConfirmedClipEdit {...props} edit="shot rendition" onConflict={() => { setCatalog(undefined); setRefresh(n => n + 1) }} inputIdentity={JSON.stringify([scope, next?.artifactId, next?.contentDigest])}
    draft={available && clip && current && shot && next && current.mediaStreamId === clip.mediaStreamId ? () => ({
      step: { definitionId: 'timeline.clip.shot-rendition.replace', target: { clipId: clip.clipId },
        parameters: { shotVersion: shot.shotVersion,
          ...(next.shotRendition && next.shotRendition.shotVersion !== shot.shotVersion ? { targetShotVersion: next.shotRendition.shotVersion } : {}), fromArtifactId: current.artifactId, fromContentDigest: current.contentDigest,
          fromStreamId: clip.mediaStreamId, artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: next.mediaStreamId } },
      ranges: [`Placement ${clip.clipId} · timeline [${time(clip.start)}, ${time(clip.end)}) · source [${time(clip.sourceStart)}, ${time(clip.sourceEnd)}) s`,
        `Previous picture: ${current.artifactId} · ${clip.mediaStreamId} · ${current.contentDigest}`,
        `New picture: ${next.artifactId} · ${next.mediaStreamId} · ${next.contentDigest}`],
    }) : null}>
    <label>Shot placement <select value={clip?.clipId ?? ''} onChange={e => { setAvailable(false); choosePlacement(e.target.value); chooseReplacement(undefined) }}>
      <option value="">Choose a picture placement</option>
      {clips.map(row => <option key={row.clipId} value={row.clipId}>{row.clipId} · {row.trackId} · {time(row.start)} s</option>)}
    </select></label>
    {clip && catalog?.scope === scope && (shot ? <>
      <p>{shot.intent?.shotId ?? shot.cameraSource?.shotId} · {shot.pass} · shot version <code>{shot.shotVersion}</code></p>
      <label>Picture rendition <select aria-label="Picture rendition" value={next?.artifactId ?? ''} onChange={e => {
        const row = alternatives.find(candidate => candidate.artifactId === e.target.value)
        setAvailable(false)
        chooseReplacement(row ? { target, id: row.artifactId, digest: row.contentDigest, stream: row.mediaStreamId } : undefined)
      }}>
        <option value="">Choose a replacement picture</option>
        {alternatives.map(row => <option key={row.artifactId} value={row.artifactId}>{row.name} · {row.shotRendition?.pass} · {row.shotRendition?.shotVersion.slice(0,12)}</option>)}
      </select></label>
      {next && current && <dl aria-label="Picture comparison">
        <dt>Current picture</dt><dd>{current.name} · {shot.pass} · {current.duration}</dd>
        <dt>Proposed picture</dt><dd>{next.name} · {next.shotRendition?.pass} · {next.duration}</dd>
      </dl>}
      {tenant && next && current && <PicturePair key={scope + next.artifactId} tenant={tenant} project={project} clip={clip} a={current} b={next} availability={setAvailable} />}
    </> : <p role="status">{catalog.failed ? 'Could not load shot renditions.' : 'This source has no recorded camera shot.'}</p>)}
  </ConfirmedClipEdit></>
}
