import { useLayoutEffect, useRef, useState } from 'react'
import { Button } from '../../components/design-system'
import { isShotLabel, SHOT_LABELS, videoShotClips, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'
import { formatRational, type Rational } from './trim'
import { readShotRepresentativeFrame, shotFrameFailure, shotModelFailure, suggestForFrame, type ShotRepresentativeFrame, type ShotModelObservation } from '../../api/shot-representative-frame'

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
      start={selected.sourceStart} end={selected.sourceEnd} editable={!disabled && !readOnly}
      onApply={label => onChange(selected.key, label)} />}
    <p role="status">{labels.size} {labels.size === 1 ? 'shot labeled' : 'shots labeled'}</p>
  </section>
}

type Read = { frame: ShotRepresentativeFrame } | { error: string } | null

function ShotFrameInspection({ pin, trackId, clipId, start, end, editable, onApply }: {
  pin: ShotLabelsPin
  trackId: string
  clipId: string
  start: Rational
  end: Rational
  editable: boolean
  onApply: (label: ShotLabel) => void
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
    {frame?.evidence && displayed && frame.evidence.projectId === projectId && frame.evidence.revisionId === baseRevisionId
      && frame.evidence.contentHash === baseContentHash && frame.evidence.trackId === trackId && frame.evidence.clipId === clipId
      && frame.evidence.sourceStart === formatRational(start) && frame.evidence.sourceEnd === formatRational(end)
      && frame.evidence.presentationTimestamp === frame.presentationTimestamp
      && frame.evidence.requestedSampleTime === frame.requestedSampleTime
      && <ModelSuggestion key={attempt + ':' + frame.evidence.pngSha256} pin={pin} evidence={frame.evidence}
        editable={editable} onApply={onApply} />}
    {error && <><p role="alert">{error}</p><Button type="button" onClick={() => setAttempt(value => value + 1)}>Retry frame</Button></>}
  </section>
}


function ModelSuggestion({ pin, evidence, editable, onApply }: {
  pin: ShotLabelsPin
  evidence: NonNullable<ShotRepresentativeFrame['evidence']>
  editable: boolean
  onApply: (label: ShotLabel) => void
}) {
  const active = useRef<AbortController | null>(null)
  const [review, setReview] = useState<ShotModelObservation | null>(null)
  const [error, setError] = useState('')
  const [pending, setPending] = useState(false)
  const [choice, setChoice] = useState<ShotLabel | ''>('')
  const [status, setStatus] = useState('')

  useLayoutEffect(() => () => {
    active.current?.abort()
    active.current = null
  }, [])
  useLayoutEffect(() => {
    if (!editable) {
      active.current?.abort()
      active.current = null
      setPending(false)
      setReview(null)
      setChoice('')
      setError('')
    }
  }, [editable])

  async function analyze() {
    if (!editable || active.current) return
    const request = new AbortController()
    active.current = request
    setPending(true); setError(''); setReview(null); setChoice(''); setStatus('')
    try {
      const result = await suggestForFrame(pin, evidence, crypto.randomUUID(), request.signal)
      if (active.current === request && !request.signal.aborted) setReview(result)
    } catch (error) {
      if (active.current === request && !request.signal.aborted) setError(shotModelFailure(error))
    } finally {
      if (active.current === request) {
        active.current = null
        setPending(false)
      }
    }
  }

  function apply(label: ShotLabel) {
    if (!editable || !review) return
    onApply(label)
    setReview(null); setChoice(''); setStatus('Updated the draft. Save shot labels to persist.')
  }

  if (!editable) return null
  return <section aria-label="Local model suggestion">
    <Button type="button" disabled={pending} onClick={() => void analyze()}>Analyze displayed frame</Button>
    {pending && <p role="status">Analyzing the displayed frame…</p>}
    {error && <p role="alert">{error}</p>}
    {status && <p role="status">{status}</p>}
    {review && <>
      <p>{review.label ? 'Model suggestion · ' + review.label : 'Insufficient evidence'}</p>
      <p>{review.reason}</p>
      <small title={review.modelDigest}>{review.model} · frame {review.evidence.nativePts} ticks × {review.evidence.timeBase} s</small>
      {review.label && <Button type="button" onClick={() => apply(review.label!)}>Accept suggestion</Button>}
      <label>Correct model suggestion <select aria-label="Correct model suggestion" value={choice}
        onChange={event => { const next = event.target.value; setChoice(isShotLabel(next) ? next : '') }}>
        <option value="">Choose a label</option>
        {SHOT_LABELS.map(label => <option key={label}>{label}</option>)}
      </select></label>
      <Button type="button" disabled={!choice} onClick={() => { if (choice) apply(choice) }}>Apply correction</Button>
      <Button type="button" onClick={() => {
        setReview(null); setChoice(''); setStatus('Skipped. The draft was not changed.')
      }}>Skip suggestion</Button>
    </>}
  </section>
}
