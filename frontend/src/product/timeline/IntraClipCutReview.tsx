import { useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { Button } from '../../components/design-system'
import { readCutFramePair, scanSourceCuts, sourceCutFailure, type CutEvidence, type CutFramePair, type CutPin, type DetectedCut } from '../../api/source-cut-candidates'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { add, compare, formatRational as f, multiply, parseRational, subtract } from './trim'
import type { ProjectedClip } from './timeline-projection'

function assertEvidence(evidence: CutEvidence, pin: CutPin, clip: ProjectedClip) {
  const exactPin = (Object.keys(pin) as (keyof CutPin)[]).every(key => pin[key] === evidence.pin[key])
  if (!exactPin || evidence.mediaAssetId !== clip.mediaAssetId || evidence.artifactId !== clip.artifactId
      || evidence.sourceDigest !== clip.contentDigest || evidence.streamId !== clip.mediaStreamId
      || evidence.sourceStart !== f(clip.sourceStart) || evidence.sourceEnd !== f(clip.sourceEnd)) {
    throw new Error('Cut evidence does not match the current saved clip.')
  }
}

function splitDetails(pair: CutFramePair, clip: ProjectedClip) {
  const split = parseRational(pair.splitTimelineTime)!
  const sourceDelta = multiply(subtract(split, clip.start), clip.rate)
  const reversed = clip.direction === 'REVERSE'
  const boundary = reversed ? subtract(clip.sourceEnd, sourceDelta) : add(clip.sourceStart, sourceDelta)
  const pts = reversed ? pair.before.nativePts : pair.after.nativePts
  const tick = parseRational(pair.evidence.timeBase)!
  const playback = subtract(multiply(parseRational(pts)!, tick), parseRational(pair.evidence.playbackOrigin)!)
  const before = parseRational(pair.before.presentationTimestamp)!
  const after = parseRational(pair.after.presentationTimestamp)!
  if (compare(split, clip.start) <= 0 || compare(split, clip.end) >= 0
      || compare(boundary, clip.sourceStart) <= 0 || compare(boundary, clip.sourceEnd) >= 0
      || compare(playback, boundary) !== 0 || pair.boundaryPts !== pts
      || compare(before, multiply(parseRational(pair.before.nativePts)!, tick)) !== 0
      || compare(after, multiply(parseRational(pair.after.nativePts)!, tick)) !== 0
      || (reversed ? compare(before, after) <= 0 : compare(before, after) >= 0)) {
    throw new Error('The frame pair does not describe an interior split for this clip.')
  }
  return { boundary: f(boundary), split: f(split),
    leftSource: reversed ? [f(boundary), f(clip.sourceEnd)] : [f(clip.sourceStart), f(boundary)],
    rightSource: reversed ? [f(clip.sourceStart), f(boundary)] : [f(boundary), f(clip.sourceEnd)] }
}

function FramePairReview({ pair, clip, rightClipId, onNudge, children, ...edit }: ConfirmedEditProps & {
  pair: CutFramePair
  clip: ProjectedClip
  rightClipId: string
  onNudge: (pts: string) => void
  children: ReactNode
}) {
  const [beforeLoaded, setBeforeLoaded] = useState(false)
  const [afterLoaded, setAfterLoaded] = useState(false)
  const [imageFailed, setImageFailed] = useState(false)
  const { split, boundary, leftSource, rightSource } = splitDetails(pair, clip)
  const ready = beforeLoaded && afterLoaded && !imageFailed
  return <ConfirmedClipEdit {...edit} edit="split" inputIdentity={pair.boundaryPts}
    draft={ready ? () => ({
      step: { definitionId: 'timeline.clip.split', target: { clipId: clip.clipId },
        parameters: { splitTimelineTime: split, rightClipId } },
      ranges: [
        'Left timeline [' + f(clip.start) + ', ' + split + ') s · source [' + leftSource.join(', ') + ') s',
        'Right timeline [' + split + ', ' + f(clip.end) + ') s · source [' + rightSource.join(', ') + ') s',
      ],
    }) : null}>
    {children}
    <p>Proposed timeline split <output>{split} s</output> · Source boundary {boundary} s</p>
    <div className="ff-nle-decision-shots">
      {([['Last frame before split', pair.before, setBeforeLoaded], ['First frame after split', pair.after, setAfterLoaded]] as const)
        .map(([label, image, setLoaded]) => <figure key={label}>
          <img alt={label} width={200} src={'data:image/png;base64,' + image.png}
            onLoad={() => setLoaded(true)} onError={() => setImageFailed(true)} />
          <figcaption>{label} · Source PTS {image.presentationTimestamp} s ({image.nativePts} ticks × {pair.evidence.timeBase} s)</figcaption>
        </figure>)}
    </div>
    {imageFailed && <>
      <p role="alert">The evidence frames could not be displayed.</p>
      <Button onClick={() => onNudge(pair.boundaryPts)}>Retry frame pair</Button>
    </>}
    <Button disabled={pair.earlierBoundaryPts === null}
      onClick={() => pair.earlierBoundaryPts && onNudge(pair.earlierBoundaryPts)}>One frame earlier</Button>
    <Button disabled={pair.laterBoundaryPts === null}
      onClick={() => pair.laterBoundaryPts && onNudge(pair.laterBoundaryPts)}>One frame later</Button>
  </ConfirmedClipEdit>
}

/** The parent keys this component by revision, track and clip, so A → B → A starts a new visit. */
export function IntraClipCutReview({ clip, ...edit }: ConfirmedEditProps & { clip: ProjectedClip }) {
  const [candidates, setCandidates] = useState<DetectedCut[] | null>(null)
  const [chosen, setChosen] = useState('')
  const [targetPts, setTargetPts] = useState('')
  const [pair, setPair] = useState<CutFramePair | null>(null)
  const [loading, setLoading] = useState(false)
  const [failure, setFailure] = useState('')
  const request = useRef<AbortController | null>(null)
  const rightId = useRef<string | null>(null)
  const { head, disabled, access } = edit
  const pin = head && { projectId: head.projectId, revisionId: head.revisionId, contentHash: head.contentHash,
    trackId: clip.trackId, clipId: clip.clipId }

  useLayoutEffect(() => () => request.current?.abort(), [])

  async function inspect(boundaryPts?: string, detect = false) {
    if (!pin || disabled || !access.canStart()) return
    request.current?.abort()
    const active = new AbortController()
    request.current = active
    setFailure('')
    setPair(null)
    setLoading(true)
    setTargetPts(boundaryPts ?? '')
    try {
      let expectedTime = candidates?.find(cut => cut.boundaryPts === boundaryPts)?.splitTimelineTime
      if (detect) {
        setCandidates(null)
        setChosen('')
        const scan = await scanSourceCuts(pin, active.signal)
        if (active.signal.aborted) return
        assertEvidence(scan.evidence, pin, clip)
        setCandidates(scan.candidates)
        if (!scan.candidates.length) return
        boundaryPts = scan.candidates[0].boundaryPts
        expectedTime = scan.candidates[0].splitTimelineTime
        setChosen(boundaryPts)
        setTargetPts(boundaryPts)
      }
      if (boundaryPts === undefined) return
      const frames = await readCutFramePair(pin, boundaryPts, active.signal)
      if (active.signal.aborted) return
      assertEvidence(frames.evidence, pin, clip)
      if (expectedTime !== undefined && frames.splitTimelineTime !== expectedTime) {
        throw new Error('The detected cut does not match the returned frame pair.')
      }
      splitDetails(frames, clip)
      rightId.current ??= crypto.randomUUID()
      setPair(frames)
    } catch (error) {
      if (!active.signal.aborted) setFailure(sourceCutFailure(error))
    } finally {
      if (request.current === active && !active.signal.aborted) {
        request.current = null
        setLoading(false)
      }
    }
  }

  const controlsDisabled = disabled || access.blocked || !pin
  const candidatePicker = candidates && candidates.length > 1 && <label>Detected cut <select value={chosen}
    disabled={controlsDisabled || loading} onChange={event => { setChosen(event.target.value); void inspect(event.target.value) }}>
    {candidates.map(cut => <option key={cut.boundaryPts} value={cut.boundaryPts}>{cut.splitTimelineTime} s</option>)}
  </select></label>
  return <section aria-label="Cuts inside selected clip">
    <p>Find visual cuts inside {clip.clipId} on {clip.trackId} · Source [{f(clip.sourceStart)}, {f(clip.sourceEnd)}) s</p>
    {!pair && <Button disabled={controlsDisabled || loading} onClick={() => void inspect(undefined, true)}>Find possible cuts</Button>}
    {loading && <p role="status">Reading the current source interval…</p>}
    {failure && <p role="alert">{failure}</p>}
    {candidates?.length === 0 && <p role="status">No qualifying cuts inside the used source interval.</p>}
    {!pair && candidatePicker}
    {!pair && failure && targetPts && <Button disabled={controlsDisabled || loading} onClick={() => void inspect(targetPts)}>Retry frame pair</Button>}
    {pair && <FramePairReview key={pair.boundaryPts} {...edit} pair={pair} clip={clip} rightClipId={rightId.current!}
      onNudge={pts => void inspect(pts)}>{candidatePicker}</FramePairReview>}
  </section>
}
