import { useEffect, useState } from 'react'
import { Button } from '../../components/design-system'
import { assetGateway, shotRenditionPass } from '../../api/app/asset.gateway'
import { listDeliveries, startProduction, type EnhancementInterval, type ShotDelivery, type ShotProductionReceipt } from '../../api/app/shot-delivery.gateway'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { ProjectedClip, ProjectedTrack } from './timeline-projection'
import { formatRational } from './trim'
import { EnhancementComparison } from './EnhancementComparison'

export function ShotDeliveryPanel({ project, placement, enhancementPlacement, tracks, ...props }: ConfirmedEditProps & {
  project: string; refId?: string; placement?: string; enhancementPlacement?: ProjectedClip; tracks: readonly ProjectedTrack[]
}) {
  const { tenant, head } = props
  const [pass, setPass] = useState('')
  const [generation, refresh] = useState(0)
  const [catalog, setCatalog] = useState<{ scope: string; rows: ShotDelivery[]; passes: string[] }>()
  const [selected, select] = useState('')
  const [accepted, setAccepted] = useState<{ scope: string; receipt: ShotProductionReceipt }>()
  const [message, setMessage] = useState('')
  const [pending, setPending] = useState(false)
  const [range, setRange] = useState<{ selection: string; interval: EnhancementInterval }>()
  const [attempt, setAttempt] = useState<{ input: string; key: string }>()
  const scope = JSON.stringify([tenant, project])
  useEffect(() => {
    if (!tenant) return
    const controller = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    const read = async () => {
      try {
        const { deliveries: rows, passes } = await listDeliveries(tenant, project, controller.signal)
        if (controller.signal.aborted) return
        setCatalog({ scope, rows, passes })
        if (rows.some(r => r.status === 'ACCEPTED' || r.status === 'RUNNING')) timer = setTimeout(read, 2000)
      } catch { if (!controller.signal.aborted) setMessage('Could not load project deliveries.') }
    }
    void read()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [tenant, project, scope, generation])
  const rows = catalog?.scope === scope ? catalog.rows : []
  const item = rows.find(r => r.runId === selected)
  const enhancement = item?.request.enhancement
  const next = item?.proposed
  const old = item?.request.previous
  const target = tracks.flatMap(t => t.clips).find(c => c.clipId === item?.request.placementId)
  const matches = target && old && target.artifactId === old.artifactId && target.contentDigest === old.contentDigest
    && target.mediaStreamId === old.mediaStreamId
  const [picture, showPicture] = useState<{ pin: string; url: string }>()
  useEffect(() => {
    if (!tenant || !next || enhancement) return
    const controller = new AbortController()
    let url: string | undefined
    void assetGateway.readSourceContent(tenant, project, next.artifactId, controller.signal).then(result => {
      if (controller.signal.aborted) return
      if (!result.ok) { setMessage('Could not read the proposed picture.'); return }
      url = URL.createObjectURL(result.value)
      showPicture({ pin: next.artifactId, url })
    })
    return () => { controller.abort(); if (url) URL.revokeObjectURL(url) }
  }, [tenant, project, next?.artifactId, next?.contentDigest, enhancement])
  const selection = JSON.stringify([scope, head?.revisionId, enhancementPlacement?.clipId])
  const sourceInterval = range?.selection === selection ? range.interval : enhancementPlacement && {
    start: formatRational(enhancementPlacement.sourceStart), end: formatRational(enhancementPlacement.sourceEnd),
  }
  const canEnhance = enhancementPlacement?.direction === 'FORWARD'
    && enhancementPlacement.rate.numerator === enhancementPlacement.rate.denominator
  async function produce(targetId: string | undefined, requestedPass: string, interval?: EnhancementInterval) {
    if (!tenant || !head || !targetId || !requestedPass || pending) return
    const body = { baseRevisionId: head.revisionId, baseContentHash: head.contentHash,
      placementId: targetId, pass: requestedPass, ...(interval ? { enhancement: interval } : {}) }
    const input = JSON.stringify([scope, body])
    const key = attempt?.input === input ? attempt.key : crypto.randomUUID()
    setPending(true); setAttempt({ input, key })
    try {
      const run = await startProduction(tenant, project, key, body)
      setAccepted({ scope, receipt: run })
      select(run.runId); setAttempt(undefined); refresh(g => g + 1); setMessage('')
    } catch { setMessage('Production request could not be verified. Retry to check the same request.') }
    finally { setPending(false) }
  }
  return <section aria-label="Project shot deliveries">
    <h4>Shot deliveries</h4>
    {placement && <><label>Production pass <select value={pass} onChange={e => setPass(e.target.value)}>
      <option value="">Choose a pass</option>
      {(catalog?.scope === scope ? catalog.passes : shotRenditionPass.options).map(value => <option key={value}>{value}</option>)}</select></label>
      <Button disabled={props.disabled || pending || !head || !pass} onClick={() => void produce(placement, pass)}>Produce picture for {placement}</Button></>}
    {canEnhance && sourceInterval && <fieldset>
      <legend>2× super-resolution</legend>
      <label>Source in (seconds) <input value={sourceInterval.start}
        onChange={e => setRange({ selection, interval: { ...sourceInterval, start: e.target.value } })} /></label>
      <label>Source out (seconds) <input value={sourceInterval.end}
        onChange={e => setRange({ selection, interval: { ...sourceInterval, end: e.target.value } })} /></label>
      <p>Use frame-aligned times as fractions, e.g. 3/8. The range must cover this placement.
        Sound stays on a separate audio route.</p>
      <Button disabled={props.disabled || pending || !head}
        onClick={() => void produce(enhancementPlacement.clipId, 'SUPER_RESOLUTION_2X', sourceInterval)}>Enhance picture 2×</Button>
    </fieldset>}
    <label>Project delivery <select value={item?.runId ?? ''} onChange={e => select(e.target.value)}>
      <option value="">Choose a delivery</option>
      {rows.map(d => <option key={d.runId} value={d.runId}>{d.request.placementId} · {d.request.enhancement ? '2× super-resolution' : d.request.pass} · {d.status} · {d.runId}</option>)}
    </select></label>
    <Button onClick={() => refresh(g => g + 1)}>Refresh deliveries</Button>
    {accepted?.scope === scope && <p role="status">Production request accepted. Run {accepted.receipt.runId}.</p>}
    {message && <p role="status">{message}</p>}
    {item && <ConfirmedClipEdit {...props} edit="delivered picture" inputIdentity={JSON.stringify([scope, item])}
      draft={old && next && matches ? () => ({
        step: { definitionId: 'timeline.clip.shot-rendition.replace', target: { clipId: item.request.placementId },
          parameters: { shotVersion: item.request.shotVersion, deliveryRunId: item.runId,
            fromArtifactId: old.artifactId, fromContentDigest: old.contentDigest, fromStreamId: old.mediaStreamId, ...next,
            ...(enhancement ? { sourceOrigin: enhancement.start } : {}) } },
        ranges: [`Replace ${item.request.placementId} in revision ${head?.revisionId}`, `Reviewed delivery ${item.deliveryId}`],
      }) : null}>
      <p>Delivery {item.deliveryId} · Run {item.runId} · {item.status}</p>
      <p>Placement {item.request.placementId} · Requested revision {item.request.baseRevisionId} · {item.request.baseContentHash}</p>
      <p>Shot version {item.request.shotVersion}</p>
      {old && <p>Previous picture {old.artifactId} · {old.contentDigest} · {old.mediaStreamId}</p>}
      {next && <p>Proposed picture {next.artifactId} · {next.contentDigest} · {next.mediaStreamId}</p>}
      {enhancement && tenant && old && next && <EnhancementComparison key={item.runId} tenant={tenant} project={project}
        original={old.artifactId} enhanced={next.artifactId} interval={enhancement} />}
      {!enhancement && next && picture?.pin === next.artifactId && <video aria-label="Proposed picture" src={picture.url} controls preload="auto" width="320" />}
      {next && !matches && <p>This placement no longer has the reviewed source.</p>}
      {matches && head?.revisionId !== item.request.baseRevisionId && <p>Review this replacement against current revision {head?.revisionId}.</p>}
    </ConfirmedClipEdit>}
  </section>
}
