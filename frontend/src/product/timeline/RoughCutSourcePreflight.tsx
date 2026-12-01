import { useLayoutEffect, useRef, useState } from 'react'
import { gardenExpoRoughCut, type RoughCutRole, type SourcePreflight } from '../../api/garden-expo-rough-cut'
import { Button, Input } from '../../components/design-system'
import { type ShotLabelsPin, videoShotClips } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'
import { compare, formatRational, parseRational } from './trim'

export type PreflightClip = ReturnType<typeof videoShotClips>[number]
type Selection = { clip: PreflightClip; role: RoughCutRole; sourceIn: string; sourceOut: string }
type Inspection = { kind: 'pending' } | { kind: 'ready'; result: SourcePreflight } | { kind: 'error'; reason: string }

const roleNames: Record<RoughCutRole, string> = {
  CHAPTER_OPENING: 'Opening picture',
  INTERVIEW: 'Interview with original audio',
  GARDEN_WIDE: 'Garden-wide picture',
}

const sourceTime = (time: NonNullable<ReturnType<typeof parseRational>>) =>
  time.numerator === 0n ? '0' : formatRational(time)

function savedSelection(clip: PreflightClip, role: RoughCutRole): Selection {
  return { clip, role, sourceIn: clip.sourceStart ? sourceTime(clip.sourceStart) : '',
    sourceOut: clip.sourceEnd ? sourceTime(clip.sourceEnd) : '' }
}

const interval = (range: { sourceIn: string; sourceOut: string }) => '[' + range.sourceIn + ', ' + range.sourceOut + ') s'

export function RoughCutSourcePreflight({ pin, timeline, onLocate }: {
  pin: ShotLabelsPin
  timeline: TimelineProjection
  onLocate: (clip: PreflightClip) => void
}) {
  const [open, setOpen] = useState(false)
  const [selection, setSelection] = useState<Selection | null>(null)
  const [inspection, setInspection] = useState<Inspection | null>(null)
  const current = useRef<AbortController | null>(null)
  const clips = videoShotClips(timeline)

  useLayoutEffect(() => () => current.current?.abort(), [])

  function retire() {
    current.current?.abort()
    current.current = null
    setInspection(null)
  }

  function inspect(next: Selection) {
    retire()
    setSelection(next)
    const from = parseRational(next.sourceIn)
    const to = parseRational(next.sourceOut)
    if (!from || !to || from.numerator < 0n || compare(from, to) >= 0) {
      setInspection({ kind: 'error', reason: 'Enter an exact source range with out after in, such as 6 and 27.' })
      return
    }
    const read = new AbortController()
    current.current = read
    setInspection({ kind: 'pending' })
    void gardenExpoRoughCut.preflight(pin, { trackId: next.clip.trackId, clipId: next.clip.clipId, role: next.role,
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
    else if (clips.length) inspect(savedSelection(clips[0], 'INTERVIEW'))
    setOpen(!open)
  }

  const result = inspection?.kind === 'ready' ? inspection.result : null
  return <section aria-label="Rough-cut source preflight">
    <Button type="button" aria-expanded={open} onClick={toggle}>{open ? 'Close source preflight' : 'Open source preflight'}</Button>
    {open && <>
      <p>Check a saved clip or try an exact source range. This does not trim the clip or change its saved label. Planning uses saved trims and labels.</p>
      {!selection && <p>Place a video clip on the saved source reel to inspect it here.</p>}
      {selection && <>
        <div className="ff-operation-fields">
          <label><span>Preflight clip</span><select className="ff-input" aria-label="Preflight clip" value={selection.clip.key} onChange={event => {
            const clip = clips.find(item => item.key === event.target.value)
            if (clip) inspect(savedSelection(clip, selection.role))
          }}>
            {clips.map(clip => <option key={clip.key} value={clip.key}>{clip.trackId} / {clip.clipId}</option>)}
          </select></label>
          <label><span>Intended use</span><select className="ff-input" aria-label="Intended use" value={selection.role}
            onChange={event => inspect({ ...selection, role: event.target.value as RoughCutRole })}>
            {Object.entries(roleNames).map(([key, name]) => <option key={key} value={key}>{name}</option>)}
          </select></label>
          <label><span>Preflight source in</span><Input value={selection.sourceIn} maxLength={39}
            onChange={event => { retire(); setSelection({ ...selection, sourceIn: event.target.value }) }} /></label>
          <label><span>Preflight source out</span><Input value={selection.sourceOut} maxLength={39}
            onChange={event => { retire(); setSelection({ ...selection, sourceOut: event.target.value }) }} /></label>
        </div>
        <div className="ff-operation-actions">
          <Button type="button" onClick={() => inspect(selection)}>Inspect range</Button>
          <Button type="button" onClick={() => inspect(savedSelection(selection.clip, selection.role))}>Use saved range</Button>
          <Button type="button" onClick={() => onLocate(selection.clip)}>Locate clip</Button>
        </div>
      </>}
      {inspection?.kind === 'pending' && <p role="status">Checking the pinned source range…</p>}
      {inspection?.kind === 'error' && <p role="alert">{inspection.reason}</p>}
      {result && <div aria-label="Source preflight result">
        <p>{result.trackId} / {result.clipId} · {roleNames[result.role]} · Revision {result.baseRevisionId}</p>
        <p>Saved source range {result.savedRange ? interval(result.savedRange) : 'unavailable'}</p>
        <p aria-label="Requested source range">Checked source range {interval(result.requestedRange)}</p>
        <p>Selected video stream {result.videoStreamId ?? 'unavailable'}</p>
        <p>Selected audio stream {result.role === 'INTERVIEW' ? result.audioStreamId ?? 'unavailable' : 'not required'}</p>
        {result.eligible ? <p role="status">Eligible for this use.</p> : <p role="alert">
          {result.issue?.streamKind === 'VIDEO' ? 'Picture · ' : result.issue?.streamKind === 'AUDIO' ? 'Audio · ' : ''}
          {result.issue?.reason}</p>}
        {result.usableIntervals.length > 0 && <ul aria-label="Verified usable source intervals">
          {result.usableIntervals.map(range => <li key={interval(range)}>
            <Button type="button" onClick={() => selection && inspect({ ...selection, ...range })}>
              Inspect {interval(range)}
            </Button>
          </li>)}
        </ul>}
      </div>}
    </>}
  </section>
}
