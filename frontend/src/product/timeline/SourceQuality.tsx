import { useEffect, useRef, useState } from 'react'
import { assetGateway } from '../../api/app/asset.gateway'
import { createRepresentation, discoverRepresentation, inspectSource, representationBytes,
  type Inspection, type Representation, type SourcePin, type Purpose } from '../../api/source-representations'
import { projectId } from './types'
import { parseRational, toSeconds } from './trim'

function FrameIndex({ pin, inspection }: { pin: SourcePin; inspection: Inspection }) {
  const video = useRef<HTMLVideoElement>(null)
  const [error, fail] = useState(false)
  const obs = inspection.observation
  const samples = obs?.samples ?? []
  const tick = parseRational(obs?.nativeTimeBase)
  const zero = parseRational(inspection.sourcePlaybackStart)
  useEffect(() => {
    const request = new AbortController()
    const player = video.current!
    let url: string | undefined
    void assetGateway.readSourceContent(pin.tenant, pin.project, pin.artifactId, request.signal).then(result => {
      if (request.signal.aborted) return
      if (!result.ok) { fail(true); return }
      url = URL.createObjectURL(result.value)
      player.src = url
    })
    return () => {
      request.abort()
      player.pause()
      player.removeAttribute('src')
      if (url) URL.revokeObjectURL(url)
    }
  }, [pin])
  const markers = samples.filter(s => s.intraFrame)
  const points = markers.length > 1 ? markers : samples.filter((_, i) => i % Math.max(1, Math.ceil(samples.length / 8)) === 0)
  const strip = useRef<HTMLCanvasElement>(null)
  useEffect(() => {
    if (!tick || !zero || !points.length || !strip.current) return
    const player = video.current!
    const context = strip.current.getContext('2d')
    if (!context) return
    const sample = points.slice(0, 8)
    let index = 0
    function capture() {
      if (!player.paused || !context || !tick || !zero || index >= sample.length) return
      const time = toSeconds(zero) + Number(BigInt(sample[index].pts) - BigInt(samples[0].pts)) * toSeconds(tick)
      if (Math.abs(player.currentTime - time) > 0.0001) { player.currentTime = time; return }
      context.drawImage(player, index * 96, 0, 96, 64)
      index++
      if (index === sample.length) player.currentTime = toSeconds(zero)
      else capture()
    }
    const stop = () => { index = sample.length }
    player.addEventListener('loadeddata', capture)
    player.addEventListener('seeked', capture)
    player.addEventListener('play', stop)
    player.addEventListener('pointerdown', stop)
    strip.current.parentElement?.addEventListener('pointerdown', stop)
    const parent = strip.current.parentElement
    return () => {
      player.removeEventListener('loadeddata', capture)
      player.removeEventListener('seeked', capture)
      player.removeEventListener('play', stop)
      player.removeEventListener('pointerdown', stop)
      parent?.removeEventListener('pointerdown', stop)
    }
  }, [inspection])
  return <details open>
    <summary>{samples.length} decoded frames · {markers.length ? markers.length + " intra pictures" : "sampled frame positions"} · {obs?.nativeTimeBase} s/tick</summary>
    <p>{pin.streamId} · {pin.contentDigest.slice(0,12)} · analysis {inspection.observationHash?.slice(0,12)}</p>
    <video ref={video} aria-label="Analyzed original" controls playsInline preload="metadata" style={{width:'100%',maxHeight:200}} />
    <canvas aria-label="Observed frame strip" ref={strip} width={96 * Math.min(points.length, 8)} height={64} style={{width:'100%'}}/>
    {error && <p role="alert">Original unavailable</p>}
    {tick && zero && points.slice(0,32).map(s => {
      const seconds = toSeconds(zero) + Number(BigInt(s.pts) - BigInt(samples[0].pts)) * toSeconds(tick)
      return <button key={s.pts} type="button" title={'Native PTS ' + s.pts}
        onClick={() => { if (video.current) { video.current.pause(); video.current.currentTime = seconds } }}>
        {s.intraFrame ? 'I · ' : ''}{seconds.toFixed(3)} s</button>
    })}
  </details>
}

function Generation({ pin, purpose, onImported, analysis }: {
  pin: SourcePin; purpose: Purpose; onImported: () => Promise<void>; analysis: Inspection
}) {
  const master = purpose === 'MONOCHROME_MASTER_V1'
  const [view, setView] = useState<Representation>()
  const [message, report] = useState('')
  const [busy, setBusy] = useState(false)
  const [pending, hold] = useState<number>()
  const active = useRef<AbortController | null>(null)
  const running = view && ['ADMITTED','RUNNING','RETRYING'].includes(view.state)
  useEffect(() => {
    const request = new AbortController()
    if (!busy) active.current = request
    let timer: ReturnType<typeof setTimeout>
    async function read() {
      try {
        const result = await discoverRepresentation(pin, request.signal, purpose)
        if (request.signal.aborted) return
        setView(result)
        if (pending && result.generation >= pending) {
          hold(undefined)
          report(result.generation === pending ? 'Generation found.' : 'A newer generation exists. Review it before continuing.')
        }
        if (['ADMITTED','RUNNING','RETRYING'].includes(result.state) || (pending && result.generation < pending))
          timer = setTimeout(read, 1600)
      } catch { if (!request.signal.aborted) report('Unable to read status. Reopen the source to check again.') }
    }
    if (!busy) void read()
    return () => { clearTimeout(timer); request.abort() }
  }, [pin, purpose, pending, busy])
  async function submit(importFile: boolean) {
    if (!view || busy) return
    const request = new AbortController()
    active.current?.abort()
    active.current = request
    setBusy(true)
    report('')
    const generation = pending ?? view.generation + 1
    try {
      if (!importFile) {
        const accepted = await createRepresentation(pin, purpose, generation, request.signal)
        if (!request.signal.aborted) { hold(undefined); setView(accepted) }
        return
      }
      if (!master || !view.executionId || view.observationHash !== analysis.observationHash || !view.verification)
        throw Error()
      const bytes = await representationBytes(pin, view, request.signal)
      if (request.signal.aborted) return
      const file = new File([bytes], 'Mono ' + pin.contentDigest.slice(0,12) + ' v' + view.generation + '.mp4', { type: 'video/mp4' })
      const saved = await assetGateway.uploadSource(pin.tenant, projectId(pin.project), file, 'master-' + view.executionId,
        undefined, { artifactId: pin.artifactId, contentDigest: pin.contentDigest })
      if (request.signal.aborted) return
      if (!saved.ok || saved.value.contentDigest !== view.outputDigest) throw Error()
      report('Library version verified · ' + saved.value.artifactId + '. Review one occurrence below.')
      await onImported()
    } catch {
      if (!request.signal.aborted) {
        if (!importFile) hold(generation)
        report(importFile ? 'Library copy unconfirmed. Check sources or retry this exact copy.' : 'Request unconfirmed. Checking the same generation.')
      }
    } finally { if (!request.signal.aborted) setBusy(false) }
  }
  useEffect(() => () => active.current?.abort(), [])
  const label = master ? 'Monochrome master' : 'Editing proxy'
  return <div>
    {view && <p>{label} {view.state.toLowerCase()}{view.width && ' · ' + view.width + '×' + view.height}
      {view.generation > 0 && ' · generation ' + view.generation}{view.reason && ' · ' + view.reason}</p>}
    {master && view?.executionId && <details><summary>Processing receipt</summary><p style={{overflowWrap:'anywhere'}}>
      {view.executionId} · {view.outputDigest ?? 'No committed picture'} · {view.verification?.frames ?? 0} frames</p></details>}
    {view && view.state !== 'UNAVAILABLE' && <button type="button" disabled={busy || running}
      onClick={() => void submit(false)}>{pending ? 'Retry generation ' + pending : master ? 'Create monochrome master' : view.generation ? 'Regenerate editing proxy' : 'Create editing proxy'}</button>}
    {master && view?.state === 'COMPLETED' && view.verification && <button type="button" disabled={busy || !!pending}
      onClick={() => void submit(true)}>Save picture to library</button>}
    {message && <p role="status">{message}</p>}
  </div>
}

// The owning SourceBrowser keys this subtree by the complete source pin.
export function SourceQuality({ pin: source, onImported }: { pin: SourcePin; onImported: () => Promise<void> }) {
  const [pin] = useState(source)
  const [inspection, setInspection] = useState<Inspection>()
  const [error, fail] = useState(false)
  useEffect(() => {
    const request = new AbortController()
    inspectSource(pin, request.signal).then(result => { if (!request.signal.aborted) setInspection(result) })
      .catch(() => { if (!request.signal.aborted) fail(true) })
    return () => request.abort()
  }, [pin])
  const obs = inspection?.observation
  return <section aria-label="Source quality" style={{overflowWrap:'anywhere'}}>
    {error && <p role="alert">Source inspection unavailable.</p>}
    {inspection && <>
      <p>Spatial editing {inspection.spatialEditing ? 'available' : 'unavailable'} · Export [{inspection.from}, {inspection.to}) {inspection.deliverable ? 'available' : inspection.reason}</p>
      {inspection.codedRaster && <p>Coded {inspection.codedRaster.width}×{inspection.codedRaster.height} · Display {obs?.displayWidth ?? '?'}×{obs?.displayHeight ?? '?'} ·
        {' '}Rotation {obs?.displayRotationDegrees ?? '?'}° · SAR {obs?.sampleAspectRatio ?? 'unknown'} · Color {obs?.matrix ?? 'unknown'} / {obs?.colorRange ?? 'unknown'}</p>}
      <FrameIndex inspection={inspection} pin={pin}/>
      <Generation pin={pin} analysis={inspection} purpose="EDIT_PROXY_V1" onImported={onImported}/>
      {inspection.sourcePlaybackStart === '0/1' && <>
        <p>Full-size black and white picture. Keep sound on its own track.</p>
        <Generation pin={pin} analysis={inspection} purpose="MONOCHROME_MASTER_V1" onImported={onImported}/>
      </>}
    </>}
  </section>
}
