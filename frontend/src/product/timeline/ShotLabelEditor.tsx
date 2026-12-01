import { useLayoutEffect, useState } from 'react'
import { Button } from '../../components/design-system'
import { isShotLabel, SHOT_LABELS, videoShotClips, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'
import { formatRational, type Rational } from './trim'
import { readShotRepresentativeFrame, shotFrameFailure, type ShotRepresentativeFrame } from '../../api/shot-representative-frame'

export function ShotLabelEditor({ pin, timeline, labels, disabled, readOnly = false, onChange, onDownload }: {
  pin: ShotLabelsPin
  timeline: TimelineProjection
  labels: ReadonlyMap<string, ShotLabel>
  disabled: boolean
  readOnly?: boolean
  onChange: (key: string, label: ShotLabel | null) => void
  onDownload: () => void
}) {
  const [selection, setSelection] = useState('')
  const clips = videoShotClips(timeline)
  const selected = clips.find(clip => clip.key === selection)
  const current = selected ? labels.get(selected.key) : undefined

  return <section aria-label="Shot label draft">
    <h3>Shot label draft</h3>
    <p>Local label changes are not saved until you save to this project revision.</p>
    {clips.length === 0 && <p>No video clips on this saved revision.</p>}
    <div className="ff-nle-clip-controls">
      <label>Video clip <select aria-label="Shot label clip" value={selected?.key ?? ''} disabled={disabled || clips.length === 0}
        onChange={e => setSelection(e.target.value)}>
        <option value="">Choose a video clip</option>
        {clips.map(clip => <option key={clip.key} value={clip.key}>
          {clip.trackId} · {clip.clipId} at {formatRational(clip.time)} s{labels.has(clip.key) ? ' · ' + labels.get(clip.key) : ''}
        </option>)}
      </select></label>
      <label>Shot label <select aria-label="Shot label" value={current ?? ''} disabled={disabled || readOnly || !selected}
        onChange={e => {
          if (selected && isShotLabel(e.target.value)) onChange(selected.key, e.target.value)
        }}>
        <option value="" disabled>Unlabeled</option>
        {SHOT_LABELS.map(label => <option key={label}>{label}</option>)}
      </select></label>
      <Button type="button" disabled={disabled || readOnly || !selected || current === undefined}
        onClick={() => { if (selected) onChange(selected.key, null) }}>Clear shot label</Button>
      <Button type="button" disabled={disabled} onClick={onDownload}>Download shot labels</Button>
    </div>
    {selected && <ShotFrameInspection key={selected.key} pin={pin} trackId={selected.trackId} clipId={selected.clipId}
      start={selected.sourceStart} end={selected.sourceEnd} />}
    <p role="status">{labels.size} {labels.size === 1 ? 'shot labeled' : 'shots labeled'}</p>
  </section>
}

type Read = { frame: ShotRepresentativeFrame } | { error: string } | null

function ShotFrameInspection({ pin, trackId, clipId, start, end }: {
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
