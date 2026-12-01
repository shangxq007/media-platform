import { useLayoutEffect, useState } from 'react'
import { readShotRepresentativeFrame, shotFrameFailure, type ShotRepresentativeFrame } from '../../api/shot-representative-frame'
import { Button } from '../../components/design-system'
import type { ShotLabelsPin } from './shot-labels'
import { formatRational, type Rational } from './trim'

type Read = { frame: ShotRepresentativeFrame } | { error: string } | null

export function ShotFrameInspection({ pin, trackId, clipId, start, end }: {
  pin: ShotLabelsPin
  trackId: string
  clipId: string
  start: Rational
  end: Rational
}) {
  const { projectId, baseRevisionId, baseContentHash } = pin
  const [attempt, setAttempt] = useState(0)
  const [result, setResult] = useState<Read>(null)
  const [displayed, setDisplayed] = useState(false)

  useLayoutEffect(() => {
    const read = new AbortController()
    setResult(null)
    setDisplayed(false)
    void readShotRepresentativeFrame({ projectId, baseRevisionId, baseContentHash }, trackId, clipId, read.signal)
      .then(frame => { if (!read.signal.aborted) setResult({ frame }) })
      .catch(error => { if (!read.signal.aborted) setResult({ error: shotFrameFailure(error) }) })
    // Each keyed visit has its own controller. Even a late completion for the
    // same clip on an A → B → A round trip belongs to the retired visit.
    return () => read.abort()
  }, [projectId, baseRevisionId, baseContentHash, trackId, clipId, attempt])

  const frame = result && 'frame' in result ? result.frame : null
  const error = result && 'error' in result ? result.error : null
  return <section aria-label="Representative source frame">
    <h4>Representative source frame</h4>
    <dl>
      <dt>Track</dt><dd>{trackId}</dd>
      <dt>Clip</dt><dd>{clipId}</dd>
      <dt>Source interval</dt><dd>[{formatRational(start)}, {formatRational(end)}) s</dd>
      {frame && displayed && <>
        <dt>Requested sample time</dt><dd>{frame.requestedSampleTime} s</dd>
        <dt>Displayed frame presentation timestamp</dt><dd>{frame.presentationTimestamp} s</dd>
      </>}
    </dl>
    {!displayed && !error && <p role="status">Loading representative frame…</p>}
    {frame && <img src={'data:image/png;base64,' + frame.png} alt={'Representative source frame for ' + clipId}
      onLoad={() => setDisplayed(true)} onError={() => {
        setDisplayed(false)
        setResult({ error: 'The representative image could not be displayed.' })
      }} />}
    {error && <><p role="alert">{error}</p><Button type="button" onClick={() => setAttempt(value => value + 1)}>Retry frame</Button></>}
  </section>
}
