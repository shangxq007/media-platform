import { useEffect, useRef, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import { FormalRenderAPI, type RasterProfile, type RenderLifecycle } from '../../api/formal-render'
import { DeliveryAPI, type Delivery } from '../../api/delivery'
import { renderReadSource } from '../../api/render-jobs'
import type { RenderJobSummary } from '../../contracts/app/render-job'
import { aspectLabel, DEFAULT_COMPOSITION_ASPECT, type CompositionAspectRatio } from '../../contracts/app/composition-aspect'
import { outputRasterError, suggestedOutputRaster } from './composition-raster'
import type { CanonicalHeadReference } from './gateways'
import { useProjectContext } from '../../foundation/projectContext'

const terminal = new Set(['COMPLETED', 'FAILED', 'CANCELLED', 'REJECTED'])
function save(blob: Blob) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a'); link.href = url; link.download = 'render-output.mp4'; link.click()
  setTimeout(() => URL.revokeObjectURL(url), 0)
}

export function NleRenderPanel({ head, version, fps, setFps, timelineEndMillis = 3000, aspectRatio = DEFAULT_COMPOSITION_ASPECT }: {
  head: CanonicalHeadReference | null
  version: string
  fps: number
  setFps: (value: number) => void
  timelineEndMillis?: number
  aspectRatio?: CompositionAspectRatio
}) {
  const project = useProjectContext()
  const [outputProfile, setOutputProfile] = useState('default')
  const [startMillis, setStartMillis] = useState(0)
  const [requestedEnd, setEndMillis] = useState<number | null>(null)
  const endMillis = requestedEnd ?? timelineEndMillis
  const [raster, setRaster] = useState<{ aspect: string; width: number; height: number } | null>(null)
  const aspect = aspectLabel(aspectRatio)
  const [profiles, setProfiles] = useState<RasterProfile[] | null>(null)
  const [profileError, setProfileError] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    setProfiles(null); setProfileError('')
    if (project.tenantId && project.projectId) {
      FormalRenderAPI.outputRasters(project.projectId, controller.signal).then(result => {
        if (!controller.signal.aborted) setProfiles(result)
      }).catch(() => { if (!controller.signal.aborted) setProfileError('Output capabilities unavailable.') })
    }
    return () => controller.abort()
  }, [project.tenantId, project.projectId])
  const dimensions = raster?.aspect === aspect ? raster : suggestedOutputRaster(aspectRatio, profiles ?? [])
  const width = dimensions?.width ?? 0
  const height = dimensions?.height ?? 0
  const rasterError = profiles ? outputRasterError(aspectRatio, width, height, profiles)
    : profileError || 'Loading output capabilities.'
  const [jobs, setJobs] = useState<RenderJobSummary[]>([])
  const [job, setJob] = useState<RenderLifecycle | null>(null)
  const [deliveries, setDeliveries] = useState<Delivery[]>([])
  const [delivery, setDelivery] = useState<Delivery | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [actionFailed, setActionFailed] = useState(false)
  const keys = useRef<Record<string, string>>({})
  const generation = useRef(0)
  const key = (value: unknown) => { const serialized = JSON.stringify(value); return (keys.current[serialized] ??= crypto.randomUUID()) }
  async function refresh() {
    if (!project.tenantId || !project.projectId) return
    const owned = ++generation.current
    const abort = new AbortController()
    try {
      const [jobRows, deliveryRows] = await Promise.all([
        renderReadSource.jobs(project.tenantId, project.projectId, abort.signal),
        DeliveryAPI.list(project.projectId, 50, abort.signal),
      ])
      if (owned !== generation.current) return
      setJobs(jobRows); setDeliveries(deliveryRows); setMessage('')
    } catch (error) { if (owned === generation.current) { setActionFailed(false); setMessage(error instanceof Error ? error.message : 'Render history unavailable.') } }
  }
  useEffect(() => { setEndMillis(null); setJob(null); setDelivery(null); setJobs([]); setDeliveries([]); keys.current = {}; void refresh()
    return () => { generation.current += 1 }
  }, [project.tenantId, project.projectId])
  useEffect(() => {
    if (!job || terminal.has(job.status) || !project.tenantId) return
    const id = job.renderJobId
    const pending = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    async function poll() {
      try {
        const result = await FormalRenderAPI.lifecycle(project.tenantId!, project.projectId, id, pending.signal)
        if (pending.signal.aborted) return
        setJob(current => current?.renderJobId === id ? result : current)
        if (terminal.has(result.status)) { await refresh(); return }
      } catch (error) {
        if (!pending.signal.aborted) setMessage(error instanceof Error ? error.message : 'Render status unavailable.')
      }
      if (!pending.signal.aborted) timer = setTimeout(() => void poll(), 1000)
    }
    timer = setTimeout(() => void poll(), 1000)
    return () => { pending.abort(); clearTimeout(timer) }
  }, [job?.renderJobId, job?.status, project.tenantId, project.projectId])
  async function run(action: () => Promise<void>) {
    setBusy(true); setMessage(''); setActionFailed(false)
    try { await action() } catch (error) { setActionFailed(true); setMessage(error instanceof Error ? error.message : 'Render request failed.') }
    finally { setBusy(false) }
  }
  const timingError = !Number.isSafeInteger(startMillis) || !Number.isSafeInteger(endMillis) ||
    endMillis <= startMillis || startMillis < 0 ? 'Choose a positive range in whole milliseconds.'
    : !Number.isSafeInteger(fps) || fps < 1 ? 'Use a positive whole frame rate.' : ''
  function submit() {
    if (!head || !project.tenantId || rasterError || timingError) return
    const intent = { revisionId: head.revisionId, extent: { startMillis, endMillis,
      frameRateNumerator: fps, frameRateDenominator: 1, width, height }, outputFormat: 'MP4' as const, profile: outputProfile }
    void run(async () => {
      const admission = await FormalRenderAPI.feasibility(project.projectId, intent.revisionId, head.contentHash, intent.extent, intent.profile)
      if (!admission.feasible) throw new Error(admission.detail ?? admission.reason)
      const accepted = await FormalRenderAPI.submit(intent, key([project.projectId, intent]))
      const current = await FormalRenderAPI.lifecycle(project.tenantId!, project.projectId, accepted.renderJobId)
      if (current.timelineRevisionId !== intent.revisionId) throw new Error('Submitted render revision did not match the job pin.')
      setJob(current); setDelivery(null); await refresh()
      setMessage(`RenderJob ${accepted.renderJobId} accepted for version ${version}, revision ${intent.revisionId}.`)
    })
  }
  async function selectJob(id: string) {
    if (!project.tenantId) return
    await run(async () => { setJob(await FormalRenderAPI.lifecycle(project.tenantId!, project.projectId, id)); setDelivery(null) })
  }
  return <section aria-label="Render and delivery">
    <h3>Render current revision</h3>
    <p>Export version <strong>{version}</strong>{head ? <> · Revision <code>{head.revisionId}</code></> : ' · Authoritative revision unavailable.'}</p>
    <div className="ff-nle-render-controls">
    <label>Output start (ms) <Input type="number" min={0} value={startMillis} onChange={event => setStartMillis(Number(event.target.value))} /></label>
    <label>Output end (ms) <Input type="number" min={1} value={endMillis} onChange={event => setEndMillis(Number(event.target.value))} /></label>
    <label>SDR output profile <select value={outputProfile} onChange={e => setOutputProfile(e.target.value)}><option value="default">Original delivery profile</option><option value="sdr-601-limited-v1">Limited SDR · BT.601 matrix / BT.709 primaries</option></select></label>
    <label>Export frame rate (fps) <Input type="number" min={1} step={1} value={fps} onChange={event => setFps(Number(event.target.value))} /></label>
    <label>Output width <Input type="number" min={16} max={1920} step={2} value={width || ''}
      onChange={event => setRaster({ aspect, width: Number(event.target.value), height })} /></label>
    <label>Output height <Input type="number" min={16} max={1920} step={2} value={height || ''}
      onChange={event => setRaster({ aspect, width, height: Number(event.target.value) })} /></label>
    <Button type="button" disabled={!head || !project.tenantId || busy || !!timingError || !!rasterError} onClick={submit}>Submit RenderJob</Button>
    </div>
    {head && timingError && <p role="alert">{timingError}</p>}
    {head && rasterError && <p role="alert">{rasterError}</p>}
    <Button type="button" disabled={busy} onClick={() => void refresh()}>Refresh jobs</Button>
    {message && <p role={actionFailed ? 'alert' : 'status'}>{message}</p>}
    <h4>Render jobs</h4>
    {jobs.length === 0 ? <p>No RenderJobs yet.</p> : <ul>{jobs.map(item => <li key={item.id}>
      <Button type="button" onClick={() => void selectJob(item.id)}>{item.id}: {item.status}</Button>
    </li>)}</ul>}
    {job && <div aria-label="Current RenderJob"><p>Job <code>{job.renderJobId}</code> · <span role="status">{job.status}</span></p>
      <p>Submitted revision <code>{job.timelineRevisionId}</code></p>
      {job.failureCode && <p role="alert">{job.failureCode}</p>}
      {!terminal.has(job.status) && project.tenantId && <Button type="button" disabled={busy} onClick={() => void run(async () => {
        await FormalRenderAPI.cancel(project.tenantId!, project.projectId, job.renderJobId)
        setJob(await FormalRenderAPI.lifecycle(project.tenantId!, project.projectId, job.renderJobId))
      })}>Cancel render</Button>}
      {job.status === 'COMPLETED' && job.finalArtifactId && <Button type="button" disabled={busy} onClick={() => void run(async () => {
        const created = await DeliveryAPI.create(project.projectId, { sourceRenderJobId: job.renderJobId, artifactId: job.finalArtifactId! },
          key([project.projectId, job.renderJobId, 'delivery']))
        setDelivery(created); await refresh()
      })}>Create delivery</Button>}
    </div>}
    <h4>Deliveries</h4>
    {deliveries.map(item => <Button type="button" key={item.deliveryId} onClick={() => setDelivery(item)}>{item.deliveryId}: {item.status}</Button>)}
    {delivery && <div><p>Delivery <code>{delivery.deliveryId}</code> · {delivery.status}</p>
      <Button type="button" disabled={busy || delivery.status !== 'READY'} onClick={() => void run(async () => {
        save(await DeliveryAPI.download(project.projectId, delivery.deliveryId))
      })}>Download output video</Button></div>}
  </section>
}
