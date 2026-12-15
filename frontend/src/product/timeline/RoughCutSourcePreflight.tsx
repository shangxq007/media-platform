import { useLayoutEffect, useRef, useState } from 'react'
import { inspectTimelineSource, type MediaRequirement, type SourcePreflight } from '../../api/timeline-source-preflight'
import { Button, Input } from '../../components/design-system'
import { type TimelineRevisionPin, videoTimelineClips } from './timeline-video-clips'
import type { TimelineProjection } from './timeline-projection'
import { compare, formatRational, parseRational } from './trim'

export type PreflightClip = ReturnType<typeof videoTimelineClips>[number]
type RangeDraft = { clip: PreflightClip; requirement: MediaRequirement; sourceIn: string; sourceOut: string }
type Inspection = { kind: 'pending' } | { kind: 'ready'; result: SourcePreflight } | { kind: 'error'; reason: string }

const requirementNames: Record<MediaRequirement, string> = {
  PICTURE_ONLY: 'Picture only',
  PICTURE_AND_EMBEDDED_AUDIO: 'Picture and embedded source audio',
}

const sourceTime = (time: NonNullable<ReturnType<typeof parseRational>>) =>
  time.numerator === 0n ? '0' : formatRational(time)

function savedSelection(clip: PreflightClip, requirement: MediaRequirement): RangeDraft {
  return { clip, requirement, sourceIn: clip.sourceStart ? sourceTime(clip.sourceStart) : '',
    sourceOut: clip.sourceEnd ? sourceTime(clip.sourceEnd) : '' }
}

const interval = (range: { sourceIn: string; sourceOut: string }) => '[' + range.sourceIn + ', ' + range.sourceOut + ') s'

export function RoughCutSourcePreflight({ pin, timeline, onLocate }: {
  pin: TimelineRevisionPin
  timeline: TimelineProjection
  onLocate: (clip: PreflightClip) => void
}) {
  const [open, setOpen] = useState(false)
  const [rangeDraft, setRangeDraft] = useState<RangeDraft | null>(null)
  const [inspection, setInspection] = useState<Inspection | null>(null)
  const current = useRef<AbortController | null>(null)
  const clips = videoTimelineClips(timeline)

  useLayoutEffect(() => () => current.current?.abort(), [])

  function retire() {
    current.current?.abort()
    current.current = null
    setInspection(null)
  }

  function inspect(next: RangeDraft) {
    retire()
    setRangeDraft(next)
    const from = parseRational(next.sourceIn)
    const to = parseRational(next.sourceOut)
    if (!from || !to || from.numerator < 0n || compare(from, to) >= 0) {
      setInspection({ kind: 'error', reason: 'Enter an exact source range with out after in, such as 6 and 27.' })
      return
    }
    const read = new AbortController()
    current.current = read
    setInspection({ kind: 'pending' })
    void inspectTimelineSource(pin, { trackId: next.clip.trackId, clipId: next.clip.clipId, requirement: next.requirement,
      sourceIn: sourceTime(from), sourceOut: sourceTime(to) }, read.signal).then(result => {
      if (current.current === read && !read.signal.aborted) setInspection({ kind: 'ready', result })
    }, (error: unknown) => {
      if (current.current !== read || read.signal.aborted) return
      const reason = (error as { response?: { data?: { detail?: string } } }).response?.data?.detail
        ?? (error instanceof Error ? error.message : 'Source preflight is unavailable.')
      setInspection({ kind: 'error', reason })
    })
  }

  function toggle() {
    if (open) retire()
    else if (clips.length) inspect(savedSelection(clips[0], 'PICTURE_ONLY'))
    setOpen(!open)
  }

  const result = inspection?.kind === 'ready' ? inspection.result : null
  return <section aria-label="Source media preflight">
    <Button type="button" aria-expanded={open} onClick={toggle}>{open ? 'Close source preflight' : 'Open source preflight'}</Button>
    {open && <>
      <p>Check a saved clip or try an exact source range. This does not trim the clip or change its saved label.</p>
      {!rangeDraft && <p>Place a video clip on the saved source reel to inspect it here.</p>}
      {rangeDraft && <>
        <div className="ff-operation-fields">
          <label><span>Preflight clip</span><select className="ff-input" aria-label="Preflight clip" value={rangeDraft.clip.key} onChange={event => {
            const clip = clips.find(item => item.key === event.target.value)
            if (clip) inspect(savedSelection(clip, rangeDraft.requirement))
          }}>
            {clips.map(clip => <option key={clip.key} value={clip.key}>{clip.trackId} / {clip.clipId}</option>)}
          </select></label>
          <label><span>Required media</span><select className="ff-input" aria-label="Required media" value={rangeDraft.requirement}
            onChange={event => inspect({ ...rangeDraft, requirement: event.target.value as MediaRequirement })}>
            {Object.entries(requirementNames).map(([key, name]) => <option key={key} value={key}>{name}</option>)}
          </select></label>
          <label><span>Preflight source in</span><Input value={rangeDraft.sourceIn} maxLength={39}
            onChange={event => { retire(); setRangeDraft({ ...rangeDraft, sourceIn: event.target.value }) }} /></label>
          <label><span>Preflight source out</span><Input value={rangeDraft.sourceOut} maxLength={39}
            onChange={event => { retire(); setRangeDraft({ ...rangeDraft, sourceOut: event.target.value }) }} /></label>
        </div>
        <div className="ff-operation-actions">
          <Button type="button" onClick={() => inspect(rangeDraft)}>Inspect range</Button>
          <Button type="button" onClick={() => inspect(savedSelection(rangeDraft.clip, rangeDraft.requirement))}>Use saved range</Button>
          <Button type="button" onClick={() => onLocate(rangeDraft.clip)}>Locate clip</Button>
        </div>
      </>}
      {inspection?.kind === 'pending' && <p role="status">Checking the pinned source range…</p>}
      {inspection?.kind === 'error' && <p role="alert">{inspection.reason}</p>}
      {result && <div aria-label="Source preflight result">
        <p>{result.trackId} / {result.clipId} · {requirementNames[result.requirement]} · Revision {result.baseRevisionId}</p>
        <p>Saved source range {result.savedRange ? interval(result.savedRange) : 'unavailable'}</p>
        <p aria-label="Requested source range">Checked source range {interval(result.requestedRange)}</p>
        <p>Selected video stream {result.videoStreamId ?? 'unavailable'}</p>
        <p>Selected audio stream {result.requirement === 'PICTURE_AND_EMBEDDED_AUDIO' ? result.audioStreamId ?? 'unavailable' : 'not required'}</p>
        {result.eligible ? <p role="status">Eligible for this use.</p> : <p role="alert">
          {result.issue?.streamKind === 'VIDEO' ? 'Picture · ' : result.issue?.streamKind === 'AUDIO' ? 'Audio · ' : ''}
          {result.issue?.reason}</p>}
        {result.usableIntervals.length > 0 && <ul aria-label="Verified usable source intervals">
          {result.usableIntervals.map(range => <li key={interval(range)}>
            <Button type="button" onClick={() => rangeDraft && inspect({ ...rangeDraft, ...range })}>
              Inspect {interval(range)}
            </Button>
          </li>)}
        </ul>}
      </div>}
    </>}
  </section>
}
