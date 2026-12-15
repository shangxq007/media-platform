import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { useLayoutEffect, useMemo, useRef, useState } from 'react'
import { hashPng, readShotRepresentativeFrame, shotFrameFailure } from '../../api/shot-representative-frame'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { alignedPose, drawMatchFrame, matchPlan, matchTimes, poseAt, type Point } from './match-cut'
import type { SharedTransitionCut } from './timeline-projection'
import { formatRational } from './trim'

type Side = 'left' | 'right'
type Pair = Record<Side, { image: HTMLImageElement; pts: string }>
type Props = ConfirmedEditProps & { onPreview: (plan: SemanticBatch | null) => void; cut: SharedTransitionCut; fps: number; raster: { width: number; height: number } }

export function MatchCutEdit(props: Props) {
  const [open, setOpen] = useState(false)
  return <details onToggle={event => setOpen(event.currentTarget.open)}>
    <summary>Align match cut</summary>
    {open && <FrameAlignment key={props.fps} {...props} />}
  </details>
}

function FrameAlignment({ cut, fps, raster, ...props }: Props) {
  const [frameRequest, select] = useState({ frames: 0, visit: 0 })
  const requested = frameRequest.frames
  const [consent, setConsent] = useState('')
  const sample = useMemo(() => {
    try { return { times: matchTimes(cut, requested, fps) } }
    catch (error) { return { issue: (error as Error).message } }
  }, [cut, requested, fps])
  const { times } = sample
  const [pair, setPair] = useState<Pair | null>(null)
  const [failure, setFailure] = useState('')
  const [points, setPoints] = useState<Partial<Record<Side, Point>>>({})
  const [scale, setScale] = useState(''), [dx, moveX] = useState('0'), [dy, moveY] = useState('0')
  const [mix, setMix] = useState(0.5), [withDip, enableDip] = useState(false), [dip, setDip] = useState('0.4')
  const canvases = useRef<Partial<Record<Side | 'overlay', HTMLCanvasElement | null>>>({})
  const { head } = props
  const project = head?.projectId, revision = head?.revisionId, hash = head?.contentHash
  useLayoutEffect(() => {
    setPair(null); setPoints({}); setFailure('')
    if (!project || !revision || !hash || !times) return
    const abort = new AbortController()
    const activeTimes = times
    async function load() {
      const pin = { projectId: project!, baseRevisionId: revision!, baseContentHash: hash! }
      async function frame(side: Side) {
        const clip = cut[side], source = formatRational(side === 'left' ? activeTimes.leftSource : activeTimes.rightSource)
        const name = side === 'left' ? 'Outgoing' : 'Incoming'
        const result = await readShotRepresentativeFrame(pin, cut.trackId, clip.clipId, abort.signal, source)
          .catch(error => { throw new Error(name + ' frame: ' + shotFrameFailure(error)) })
        const e = result.evidence
        if (!e || e.revisionId !== revision || e.contentHash !== hash || e.projectId !== project || e.trackId !== cut.trackId
          || e.clipId !== clip.clipId || (clip.mediaAssetId !== undefined && e.mediaAssetId !== clip.mediaAssetId)
          || e.artifactId !== clip.artifactId || e.streamId !== clip.mediaStreamId
          || e.sourceDigest !== clip.contentDigest || e.sourceStart !== formatRational(clip.sourceStart)
          || e.sourceEnd !== formatRational(clip.sourceEnd) || result.requestedSampleTime !== source
          || e.requestedSampleTime !== source || e.presentationTimestamp !== result.presentationTimestamp)
          throw new Error(name + ' frame evidence does not match the requested source.')
        const png = result.png
        const digest = await hashPng(png).catch(() => { throw new Error(name + ' frame PNG digest could not be verified.') })
        if (digest !== e.pngSha256)
          throw new Error(name + ' frame PNG digest does not match its evidence.')
        if (abort.signal.aborted) throw new DOMException('Aborted', 'AbortError')
        const image = new Image()
        image.src = 'data:image/png;base64,' + png
        await image.decode().catch(() => { throw new Error(name + ' frame PNG could not be decoded.') })
        return { image, pts: e.nativePts + ' × ' + e.timeBase + ' s' }
      }
      const [left, right] = await Promise.all([frame('left'), frame('right')])
      if (abort.signal.aborted) return
      setPair({ left, right })
      setScale(String(poseAt(cut.right, activeTimes.incoming).scale)); moveX('0'); moveY('0')
    }
    void load().catch(error => { if (!abort.signal.aborted) setFailure(error instanceof Error ? error.message : 'Could not verify the cut frames.') })
    return () => abort.abort()
  }, [cut, frameRequest, times, project, revision, hash])

  const incoming = times && poseAt(cut.right, times.incoming)
  const numbersValid = [scale, dx, dy].every(v => v.trim() && Number.isFinite(Number(v))) && Number(scale) > 0
  const pose = incoming && numbersValid && points.right && points.left
    ? alignedPose(incoming, points.right, points.left, Number(scale), { x: Number(dx) / 100, y: Number(dy) / 100 }) : null
  useLayoutEffect(() => {
    if (!pair || !times || !incoming) return
    for (const side of ['left', 'right', 'overlay'] as const) {
      const canvas = canvases.current[side], ctx = canvas?.getContext('2d')
      if (!canvas || !ctx) continue
      const { width, height } = canvas
      ctx.fillStyle = '#000'; ctx.fillRect(0, 0, width, height)
      if (side !== 'right') drawMatchFrame(ctx, pair.left.image, cut.left, poseAt(cut.left, times.outgoing), width, height)
      if (side !== 'left') {
        ctx.globalAlpha = side === 'overlay' ? mix : 1
        drawMatchFrame(ctx, pair.right.image, cut.right, side === 'overlay' && pose ? pose : incoming, width, height)
        ctx.globalAlpha = 1
      }
      const point = side === 'overlay' ? undefined : points[side]
      if (point) {
        ctx.beginPath(); ctx.arc(point.x * width, point.y * height, 4, 0, 2 * Math.PI)
        ctx.lineWidth = 2; ctx.strokeStyle = 'white'; ctx.stroke()
      }
    }
  })
  let draft: ReturnType<typeof matchPlan> | undefined, issue = ''
  if (pair && pose) {
    try {
      if (withDip && !dip.trim()) throw new Error('Enter a middle-key opacity.')
      draft = matchPlan(cut, requested, fps, pose, withDip ? Number(dip) : null)
    } catch (error) { issue = (error as Error).message }
  }
  const identity = JSON.stringify([frameRequest.visit, points, scale, dx, dy, withDip, dip, !!pair, draft?.replacements])
  const needsConsent = !!draft?.replacements.length
  const reviewable = !!draft && (!needsConsent || consent === identity)
  useLayoutEffect(() => setConsent(''), [identity])
  function request(frames: number) {
    select(previous => ({ frames, visit: previous.visit + 1 }))
  }
  function canNudge(by: number) {
    try { matchTimes(cut, requested + by, fps); return true } catch { return false }
  }
  return <ConfirmedClipEdit {...props} edit="match cut" inputIdentity={identity + String(reviewable)} draft={reviewable ? () => draft! : null}
    previewDisabled={!reviewable} onDiscardDraft={() => setConsent('')}>
    <p>{cut.left.clipId} → {cut.right.clipId} · Cut {formatRational(times?.boundary ?? cut.time)} s · {fps} fps</p>
    <button type="button" disabled={!canNudge(-1)} onClick={() => request(requested - 1)}>Cut one frame earlier</button>
    <button type="button" disabled={!canNudge(1)} onClick={() => request(requested + 1)}>Cut one frame later</button>
    {failure && <p role="alert">{failure} <button type="button" onClick={() => request(requested)}>Retry cut frames</button></p>}
    {sample.issue && <p role="status">{sample.issue}</p>}
    {!pair && !failure && !sample.issue && <p role="status">Loading cut frames…</p>}
    {pair && <div style={{ display: 'flex', flexWrap: 'wrap', gap: '0.75rem' }}>
      {(['left', 'right', 'overlay'] as const).map(side => {
        const label = side === 'left' ? 'Outgoing last frame' : side === 'right' ? 'Incoming first frame' : 'Alignment overlay'
        return <figure key={side} style={{ flex: '1 1 180px', margin: 0 }}>
          <figcaption>{label}{side !== 'overlay' && ' · PTS ' + pair[side].pts}</figcaption>
          <canvas aria-label={label} ref={node => { canvases.current[side] = node }} width={raster.width} height={raster.height}
            style={{ width: '100%', cursor: side === 'overlay' ? 'default' : 'crosshair' }}
            onClick={event => {
              if (side === 'overlay') return
              const rect = event.currentTarget.getBoundingClientRect()
              setPoints({ ...points, [side]: { x: (event.clientX - rect.left) / rect.width, y: (event.clientY - rect.top) / rect.height } })
            }} />
        </figure>
      })}
    </div>}
    <p>Select the corresponding point in each frame.</p>
    <label>Overlay opacity <input type="range" min="0" max="1" step=".01" value={mix} onChange={e => setMix(e.target.valueAsNumber)} /></label>
    <label>Incoming scale multiplier <input type="number" step=".01" value={scale} onChange={e => setScale(e.target.value)} /></label>
    <label>Alignment X adjustment (%) <input type="number" step=".1" value={dx} onChange={e => moveX(e.target.value)} /></label>
    <label>Alignment Y adjustment (%) <input type="number" step=".1" value={dy} onChange={e => moveY(e.target.value)} /></label>
    <label><input type="checkbox" checked={withDip} onChange={e => enableDip(e.target.checked)} /> Animate incoming opacity</label>
    {withDip && <label>Middle-key opacity <input type="number" min="0" max="1" step=".01" value={dip} onChange={e => setDip(e.target.value)} /></label>}
    {issue && <p role="status">{issue}</p>}
    {draft?.ranges.map(line => <p key={line}>{line}</p>)}
    {needsConsent && <div>
      {draft!.replacements.map(line => <p key={line}>{line}</p>)}
      <label><input type="checkbox" checked={consent === identity} onChange={e => setConsent(e.target.checked ? identity : '')} />
        Replace the authored keys shown above</label>
    </div>}
  </ConfirmedClipEdit>
}
