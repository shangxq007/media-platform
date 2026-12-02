import { useEffect, useRef, useState } from 'react'
import { assetGateway } from '../../api/app/asset.gateway'
import type { EnhancementInterval } from '../../api/app/shot-delivery.gateway'
import { parseRational, subtract, toSeconds } from './trim'

export function EnhancementComparison({ tenant, project, original, enhanced, interval }: {
  tenant: string; project: string; original: string; enhanced: string; interval: EnhancementInterval
}) {
  const [urls, setUrls] = useState<[string, string]>()
  const [failed, setFailed] = useState(false)
  const [offset, setOffset] = useState(0)
  const originalFrame = useRef<HTMLVideoElement>(null)
  const enhancedFrame = useRef<HTMLVideoElement>(null)
  useEffect(() => {
    const controller = new AbortController()
    const owned: string[] = []
    void Promise.all([original, enhanced].map(id => assetGateway.readSourceContent(tenant, project, id, controller.signal)))
      .then(([left, right]) => {
        if (controller.signal.aborted) return
        if (!left.ok || !right.ok) { setFailed(true); return }
        const pair: [string, string] = [URL.createObjectURL(left.value), URL.createObjectURL(right.value)]
        owned.push(...pair)
        setUrls(pair)
      })
    return () => { controller.abort(); owned.forEach(url => URL.revokeObjectURL(url)) }
  }, [tenant, project, original, enhanced])

  const from = parseRational(interval.start)
  const to = parseRational(interval.end)
  if (!from || !to) return null
  const origin = toSeconds(from)
  const duration = toSeconds(subtract(to, from))
  const seek = (time: number) => {
    if (originalFrame.current?.readyState) originalFrame.current.currentTime = origin + time
    if (enhancedFrame.current?.readyState) enhancedFrame.current.currentTime = time
  }
  return <section aria-label="Compare original and enhanced at the same source instant">
    <p>Source [{interval.start}, {interval.end}) s</p>
    {failed && <p role="status">Could not load both pictures for comparison.</p>}
    {urls && <>
      <div className="flex flex-wrap gap-3">
        <figure><video aria-label="Original picture" ref={originalFrame} src={urls[0]} preload="auto" muted width="320"
          onLoadedMetadata={() => seek(offset)} /><figcaption>Original</figcaption></figure>
        <figure><video aria-label="Enhanced picture" ref={enhancedFrame} src={urls[1]} preload="auto" muted width="320"
          onLoadedMetadata={() => seek(offset)} /><figcaption>Enhanced 2×</figcaption></figure>
      </div>
      <label>Compare source instant <input type="range" min="0" max={Math.max(0, duration - 0.001)} step="0.001"
        value={offset} aria-valuetext={`${(origin + offset).toFixed(3)} seconds of original source`}
        onChange={event => { const time = Number(event.target.value); setOffset(time); seek(time) }} /></label>
      <output>{(origin + offset).toFixed(3)} s in original</output>
    </>}
  </section>
}
