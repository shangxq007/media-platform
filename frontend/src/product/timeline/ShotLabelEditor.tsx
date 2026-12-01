import { useLayoutEffect, useRef, useState } from 'react'
import { Button } from '../../components/design-system'
import { isShotLabel, videoShotClips, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import { defaultVocabulary, roleIds, sameVocabulary, type EditorialVocabulary } from './editorial-vocabulary'
import type { TimelineProjection } from './timeline-projection'
import { formatRational, type Rational } from './trim'
import { readShotRepresentativeFrame, shotFrameFailure, shotModelFailure, suggestForFrame, type ShotRepresentativeFrame, type ShotModelObservation } from '../../api/shot-representative-frame'

export function ShotLabelEditor({ pin, timeline, labels, vocabulary = defaultVocabulary, disabled, readOnly = false, onChange, onDownload }: {
  pin: ShotLabelsPin
  timeline: TimelineProjection
  labels: ReadonlyMap<string, ShotLabel>
  vocabulary?: EditorialVocabulary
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
          if (selected && isShotLabel(e.target.value, vocabulary)) onChange(selected.key, e.target.value)
        }}>
        <option value="" disabled>Unlabeled</option>
        {roleIds(vocabulary).map(label => <option key={label}>{label}</option>)}
      </select></label>
      <Button type="button" disabled={disabled || readOnly || !selected || current === undefined}
        onClick={() => { if (selected) onChange(selected.key, null) }}>Clear shot label</Button>
      <Button type="button" disabled={disabled} onClick={onDownload}>Download shot labels</Button>
    </div>
    {selected && <ShotFrameInspection key={selected.key} pin={pin} trackId={selected.trackId} clipId={selected.clipId}
      vocabulary={vocabulary} start={selected.sourceStart} end={selected.sourceEnd} editable={!disabled && !readOnly}
      onApply={label => onChange(selected.key, label)} />}
    <p role="status">{labels.size} {labels.size === 1 ? 'shot labeled' : 'shots labeled'}</p>
  </section>
}

type Read = { frame: ShotRepresentativeFrame } | { error: string } | null
type Verification = { status: 'browse-only' | 'verifying' } | { status: 'verified'; pngSha256: string } | null

const FRAME_MISMATCH = 'The displayed frame does not match the saved frame evidence. Retry frame to read it again.'

type Inspection = {
  pin: ShotLabelsPin
  trackId: string
  clipId: string
  start: Rational
  end: Rational
  vocabulary?: EditorialVocabulary
  editable?: boolean
  onApply?: (label: ShotLabel) => void
}

export function ShotFrameInspection(props: Inspection) {
  const { pin, trackId, clipId, start, end, vocabulary = defaultVocabulary } = props
  const [attempt, setAttempt] = useState(0)
  // A return to the same clip or a retry is a new read, even if the bytes agree.
  const readKey = JSON.stringify([pin.projectId, pin.baseRevisionId, pin.baseContentHash,
    trackId, clipId, formatRational(start), formatRational(end), vocabulary, attempt])
  return <ShotFrameRead key={readKey} {...props} onRetry={() => setAttempt(value => value + 1)} />
}

async function hashPng(base64: string): Promise<string> {
  const bytes = Uint8Array.from(atob(base64), character => character.charCodeAt(0))
  const hash = await crypto.subtle.digest('SHA-256', bytes)
  return Array.from(new Uint8Array(hash), byte => byte.toString(16).padStart(2, '0')).join('')
}

function ShotFrameRead({ pin, trackId, clipId, start, end, vocabulary = defaultVocabulary, editable, onApply, onRetry }: Inspection & { onRetry: () => void }) {
  const { projectId, baseRevisionId, baseContentHash } = pin
  const [result, setResult] = useState<Read>(null)
  const [verification, setVerification] = useState<Verification>(null)
  const verifying = useRef<AbortController | null>(null)

  useLayoutEffect(() => {
    const read = new AbortController()
    void readShotRepresentativeFrame({ projectId, baseRevisionId, baseContentHash }, trackId, clipId, read.signal)
      .then(frame => { if (!read.signal.aborted) setResult({ frame }) })
      .catch(error => { if (!read.signal.aborted) setResult({ error: shotFrameFailure(error) }) })
    return () => {
      read.abort()
      verifying.current?.abort()
      verifying.current = null
    }
  }, [projectId, baseRevisionId, baseContentHash, trackId, clipId])

  function fail(reason: string) {
    verifying.current?.abort()
    verifying.current = null
    setVerification(null)
    setResult({ error: reason })
  }

  function verifyImage(image: HTMLImageElement, src: string, frame: ShotRepresentativeFrame) {
    const evidence = frame.evidence
    const isDisplayedSource = () => image.currentSrc === src && image.getAttribute('src') === src
    if (!isDisplayedSource()) {
      fail(FRAME_MISMATCH)
      return
    }
    if (evidence === undefined) {
      // Older frame reads can be inspected after load but can never authorize analysis.
      verifying.current?.abort()
      verifying.current = null
      setVerification({ status: 'browse-only' })
      return
    }
    if (!evidence || evidence.projectId !== projectId || evidence.revisionId !== baseRevisionId
      || evidence.contentHash !== baseContentHash || evidence.trackId !== trackId || evidence.clipId !== clipId
      || evidence.sourceStart !== formatRational(start) || evidence.sourceEnd !== formatRational(end)
      || evidence.presentationTimestamp !== frame.presentationTimestamp
      || evidence.requestedSampleTime !== frame.requestedSampleTime) {
      fail(FRAME_MISMATCH)
      return
    }

    verifying.current?.abort()
    const check = new AbortController()
    verifying.current = check
    setVerification({ status: 'verifying' })
    void hashPng(frame.png).then(pngSha256 => {
      if (check.signal.aborted) return
      if (pngSha256 !== evidence.pngSha256 || !isDisplayedSource()) {
        fail(FRAME_MISMATCH)
        return
      }
      setVerification({ status: 'verified', pngSha256 })
    }, () => {
      if (!check.signal.aborted) fail(FRAME_MISMATCH)
    })
  }

  const frame = result && 'frame' in result ? result.frame : null
  const error = result && 'error' in result ? result.error : null
  const src = frame ? 'data:image/png;base64,' + frame.png : null
  const verified = verification?.status === 'verified' ? verification : null
  const displayed = verified !== null || verification?.status === 'browse-only'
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
    {!displayed && !error && <p role="status">{verification ? 'Verifying representative frame…' : 'Loading representative frame…'}</p>}
    {frame && src && <img src={src} alt={'Representative source frame for ' + clipId}
      onLoad={event => verifyImage(event.currentTarget, src, frame)}
      onError={() => fail('The representative image could not be displayed.')} />}
    {frame?.evidence && verified && editable && onApply && sameVocabulary(vocabulary, defaultVocabulary) && <ModelSuggestion vocabulary={vocabulary} pin={pin} evidence={frame.evidence}
      verifiedPngSha256={verified.pngSha256} editable={editable} onApply={onApply} />}
    {error && <><p role="alert">{error}</p><Button type="button" onClick={onRetry}>Retry frame</Button></>}
  </section>
}

function ModelSuggestion({ pin, evidence, verifiedPngSha256, vocabulary, editable, onApply }: {
  vocabulary: EditorialVocabulary
  pin: ShotLabelsPin
  evidence: NonNullable<ShotRepresentativeFrame['evidence']>
  verifiedPngSha256: string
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
      const result = await suggestForFrame(pin, evidence, verifiedPngSha256, crypto.randomUUID(), request.signal, vocabulary)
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
        onChange={event => { const next = event.target.value; setChoice(isShotLabel(next, vocabulary) ? next : '') }}>
        <option value="">Choose a label</option>
        {roleIds(vocabulary).map(label => <option key={label}>{label}</option>)}
      </select></label>
      <Button type="button" disabled={!choice} onClick={() => { if (choice) apply(choice) }}>Apply correction</Button>
      <Button type="button" onClick={() => {
        setReview(null); setChoice(''); setStatus('Skipped. The draft was not changed.')
      }}>Skip suggestion</Button>
    </>}
  </section>
}
