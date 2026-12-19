import { z } from 'zod'
import { useEffect, useRef, useState } from 'react'
import { assetGateway } from '../../api/app/asset.gateway'
import { copyPin, mediaActor, createRepresentation, discoverRepresentation, inspectSource, representationBytes,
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

const intent = z.discriminatedUnion('kind', [
  z.object({ kind:z.literal('create'), generation:z.number().int().positive() }),
  z.object({ kind:z.literal('copy'), output:copyPin, filename:z.string().min(1), key:z.string().min(1) }),
])
type Intent = z.infer<typeof intent>
const processing = (v: Representation) => ['ADMITTED','RUNNING','RETRYING'].includes(v.state)

function recover(key: string): Intent | undefined {
  const raw = sessionStorage.getItem(key)
  if (!raw) return
  const parsed = intent.parse(JSON.parse(raw))
  if (parsed.kind === 'copy' && parsed.key !== 'master-' + parsed.output.executionId) throw Error()
  return parsed
}

function Generation({ pin, purpose, onImported, analysis, actor, workspace }: {
  pin: SourcePin; purpose: Purpose; onImported: () => Promise<void>; analysis: Inspection; actor: string; workspace?: string
}) {
  const master = purpose === 'MONOCHROME_MASTER_V1'
  const index = JSON.stringify(['picture-request-v1',actor,pin.tenant,workspace,pin.project,pin.artifactId,pin.contentDigest,pin.streamId,purpose])
  const [view, setView] = useState<Representation>()
  const [message, report] = useState('')
  const [busy, setBusy] = useState(false)
  const [receipt, confirm] = useState('')
  const [pending, hold] = useState<Intent | null | undefined>(() => {
    try { return recover(index) } catch { return null }
  })
  const active = useRef<AbortController | null>(null)
  const [reading, refresh] = useState(1)

  function remember(command?: Intent) {
    if (command) sessionStorage.setItem(index, JSON.stringify(command))
    else sessionStorage.removeItem(index)
    hold(command)
  }
  useEffect(() => {
    if (!reading) return
    const request = new AbortController()
    active.current = request
    let timer: ReturnType<typeof setTimeout>
    let remaining = 12
    async function read() {
      try {
        const result = await discoverRepresentation(pin, request.signal, purpose)
        if (request.signal.aborted) return
        setView(result)
        const command = recover(index)
        if (command?.kind === 'create' && result.generation === command.generation && result.executionId) {
          remember()
          report('Generation found. ' + result.executionId)
        }
        if (processing(result)) {
          if (--remaining) timer = setTimeout(read, 1600)
          else report('Processing still pending. Check status again.')
        }
      } catch { if (!request.signal.aborted) report('Status unavailable. Check access and read again.') }
    }
    void read()
    return () => { clearTimeout(timer); request.abort() }
  }, [pin, purpose, reading, index])
  useEffect(() => () => active.current?.abort(), [])

  async function submit(command: Intent) {
    if (busy) return
    active.current?.abort()
    refresh(0)
    const request = new AbortController()
    active.current = request
    const { signal } = request
    setBusy(true)
    report('')
    let dispatched = false
    let beforeWrite = 'Cannot verify the current session. Check access and try again.'
    function arm() {
      beforeWrite = 'Cannot record this operation safely. Check browser storage and reopen the project.'
      // Compare decoded pins. Object property order can differ after schema decoding.
      const current = recover(index)
      if (current?.kind !== pending?.kind ||
          (current?.kind === 'create' && pending?.kind === 'create' && current.generation !== pending.generation) ||
          (current?.kind === 'copy' && pending?.kind === 'copy' && current.key !== pending.key)) throw Error()
      if (!pending) remember(command)
      dispatched = true
    }
    try {
      if (await mediaActor(pin.tenant, signal) !== actor) {
        if (!signal.aborted) report('Session changed. Reopen the project.')
        return
      }
      if (signal.aborted) return
      if (command.kind === 'create') {
        arm()
        const accepted = await createRepresentation(pin, purpose, command.generation, signal)
        if (signal.aborted) return
        remember()
        report('Generation admitted · ' + accepted.executionId)
        if (!view || accepted.generation >= view.generation) setView(accepted)
        if (processing(accepted)) refresh(1)
        return
      }
      const { output, filename, key } = command
      beforeWrite = 'Cannot read or verify the original picture. Check source access and try again.'
      if (!master || !analysis.observationHash || output.observationHash !== analysis.observationHash) throw Error()
      const bytes = await representationBytes(pin, output, signal)
      if (signal.aborted) return
      const file = new File([bytes],filename,{ type:'video/mp4' })
      arm()
      const saved = await assetGateway.uploadSource(pin.tenant,projectId(pin.project),file,key,undefined,
        { artifactId:pin.artifactId, contentDigest:pin.contentDigest }, signal)
      if (signal.aborted) return
      // Authorization precedes idempotency lookup. A refused retry says nothing about the first write.
      if (!saved.ok) {
        if (!pending && ['AUTHORIZATION_DENIED', 'UNAUTHENTICATED', 'AUTHORIZATION_CONTEXT_MISMATCH',
          'TENANT_CONTEXT_MISMATCH'].includes(saved.code)) {
          remember()
          report('Upload refused. Check project access and upload allowance before saving again.')
          return
        }
        throw Error()
      }
      if (saved.value.contentDigest !== output.outputDigest || saved.value.byteLength !== output.byteLength ||
          saved.value.name !== filename ||
          saved.value.previous?.artifactId !== pin.artifactId || saved.value.previous.contentDigest !== pin.contentDigest) throw Error()
      confirm('Library version verified · generation ' + output.generation + ' · ' + saved.value.artifactId)
      remember()
      await onImported().catch(() => {
        if (!signal.aborted) report('List unavailable. Use Refresh sources to read again.')
      })
    } catch (error) {
      if (signal.aborted) return
      const status = (error as { response?: { status?: number } })?.response?.status
      if (!dispatched) {
        report(beforeWrite + (pending ? ' The original operation remains unconfirmed.' : ' No write sent.'))
      } else if (!pending && command.kind === 'create' && status && [400,401,403,404,409,422].includes(status)) {
        remember()
        report('Request rejected (HTTP ' + status + '). Check permissions, source and generation.')
      } else {
        report('Not confirmed. Check access and status before retrying the original request.')
      }
    } finally { if (!signal.aborted) setBusy(false) }
  }
  const label = master ? 'Monochrome master' : 'Editing proxy'
  const output = copyPin.safeParse(view)
  const blocked = busy || pending !== undefined
  return <div>
    {view && <p>Latest · {label} {view.state.toLowerCase()}{view.width && ' · ' + view.width + '×' + view.height}
      {view.generation > 0 && ' · generation ' + view.generation}{view.reason && ' · ' + view.reason}</p>}
    {master && view?.executionId && <details><summary>Processing receipt</summary><p style={{overflowWrap:'anywhere'}}>
      {view.executionId} · {view.outputDigest ?? 'No committed picture'} · {view.verification?.frames ?? 0} frames</p></details>}
    {view && view.state !== 'UNAVAILABLE' && <button type="button" disabled={blocked || processing(view)}
      onClick={() => void submit({kind:'create', generation:view.generation + 1})}>{master ? 'Create monochrome master' : view.generation ? 'Regenerate editing proxy' : 'Create editing proxy'}</button>}
    {master && output.success && view?.verification && <button type="button" disabled={blocked}
      onClick={() => void submit({kind:'copy', output:output.data, key:'master-' + output.data.executionId,
        filename:'Mono ' + pin.contentDigest.slice(0,12) + ' v' + output.data.generation + '.mp4'})}>Save picture to library</button>}
    <button type="button" disabled={busy} onClick={() => refresh(n => n+1)}>Check {label} status</button>
    {pending === null && <p>Cannot read the recovery record. Check the library before continuing.</p>}
    {pending && <div>Unconfirmed {pending.kind} · generation {pending.kind === 'copy'
      ? <>{pending.output.generation} · {pending.filename} · {pending.output.executionId} · {pending.output.outputDigest}</> : pending.generation}
      <button type="button" disabled={busy} onClick={() => void submit(pending)}>Retry original {pending.kind}</button>
      <button type="button" disabled={busy} onClick={() => { remember(); report('Reminder dismissed. The server result is unchanged and unconfirmed.') }}>Dismiss reminder</button>
    </div>}
    {receipt && <p role="status">{receipt}</p>}
    {message && <p role="status">{message}</p>}
  </div>
}

// The owning SourceBrowser keys this subtree by the complete source pin.
export function SourceQuality({ pin: source, onImported, actor, workspace }: { actor: string; workspace?: string; pin: SourcePin; onImported: () => Promise<void> }) {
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
      <Generation actor={actor} workspace={workspace} pin={pin} analysis={inspection} purpose="EDIT_PROXY_V1" onImported={onImported}/>
      {inspection.sourcePlaybackStart === '0/1' && <>
        <p>Full-size black and white picture. Keep sound on its own track.</p>
        <Generation actor={actor} workspace={workspace} pin={pin} analysis={inspection} purpose="MONOCHROME_MASTER_V1" onImported={onImported}/>
      </>}
    </>}
  </section>
}
