import { useEffect, useMemo, useRef, useState } from 'react'
import { createProxy, discoverProxy, inspectSource, type Inspection, type Representation, type SourcePin } from '../../api/source-representations'

export function SourceQuality({ pin: source }: { pin: SourcePin }) {
  const { tenant, project, artifactId, contentDigest, streamId } = source
  const pin = useMemo(() => ({ tenant, project, artifactId, contentDigest, streamId }),
    [tenant, project, artifactId, contentDigest, streamId])
  const [inspection, setInspection] = useState<Inspection>()
  const [view, setView] = useState<Representation>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const active = useRef<AbortController | null>(null)
  useEffect(() => {
    const c = new AbortController()
    active.current = c
    inspectSource(pin, c.signal).then(v => { if (!c.signal.aborted) setInspection(v) })
      .catch(() => { if (!c.signal.aborted) setError('Source inspection unavailable.') })
    discoverProxy(pin, c.signal).then(v => { if (!c.signal.aborted) setView(v) })
      .catch(() => { if (!c.signal.aborted) setError('Editing proxy discovery unavailable.') })
    return () => c.abort()
  }, [pin])
  useEffect(() => {
    if (!view || !['ADMITTED', 'RUNNING', 'RETRYING'].includes(view.state)) return
    const c = active.current
    if (!c) return
    const timer = setTimeout(() => {
      discoverProxy(pin, c.signal).then(v => { if (!c.signal.aborted) setView(v) })
        .catch(() => { if (!c.signal.aborted) setError('Could not refresh editing proxy status.') })
    }, 800)
    return () => clearTimeout(timer)
  }, [pin, view])
  async function generate() {
    const c = active.current
    if (!view || !c || busy) return
    setBusy(true)
    setError('')
    try {
      const next = await createProxy(pin, view.generation + 1, c.signal)
      if (!c.signal.aborted) setView(next)
    } catch { if (!c.signal.aborted) setError('Could not generate the editing proxy. Original playback is available.') }
    finally { if (!c.signal.aborted) setBusy(false) }
  }
  const obs = inspection?.observation
  return <section aria-label="Source quality">
    {inspection && <><p>Inspection {inspection.inspectable ? 'available' : 'unavailable'} · Spatial editing {inspection.spatialEditing ? 'available' : 'unavailable'} ·
      {' '}Export [{inspection.from}, {inspection.to}) {inspection.deliverable ? 'available' : inspection.reason}</p>
      {inspection.codedRaster && <p>Coded {inspection.codedRaster.width}×{inspection.codedRaster.height} · Display {obs?.displayWidth ?? '?'}×{obs?.displayHeight ?? '?'} ·
        {' '}Rotation {obs?.displayRotationDegrees ?? '?'}° · SAR {obs?.sampleAspectRatio ?? 'unknown'} · Native tick {obs?.nativeTimeBase ?? 'unknown'} ·
        {' '}Color {obs?.matrix ?? 'unknown'} / {obs?.colorRange ?? 'unknown'}</p>}</>}
    {view && <p>Editing proxy {view.state.toLowerCase()}{view.width && ` · ${view.width}×${view.height}`}{view.generation > 0 && ` · generation ${view.generation}`}{view.reason && ` · ${view.reason}`}</p>}
    {view && view.state !== 'UNAVAILABLE' && <button type="button" disabled={busy || ['ADMITTED','RUNNING','RETRYING'].includes(view.state)}
      onClick={() => void generate()}>{view.generation ? 'Regenerate editing proxy' : 'Create editing proxy'}</button>}
    {error && <p role="alert">{error}</p>}
  </section>
}
