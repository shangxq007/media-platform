import { useCallback, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { ProjectedAudioRoute, ProjectedClip } from './timeline-projection'
import { add, formatRational, multiply, parseRational, subtract } from './trim'

type Candidate = { revisionId: string; canonicalTimelineJson: string; kind: 'rate' }
type AudioChoice = 'follow' | 'mute'

export function constantRateDraft(clip: ProjectedClip, text: string, audio: AudioChoice | null,
  direction: ProjectedClip['direction'] = clip.direction) {
  const rate = parseRational(text)
  const safe = BigInt(Number.MAX_SAFE_INTEGER)
  if (!rate || rate.numerator * 4n < rate.denominator || rate.numerator > rate.denominator * 4n
      || rate.numerator > safe || rate.denominator > safe || clip.freezePosition) return null
  const steps: [SemanticStep, ...SemanticStep[]] = [{
    definitionId: 'timeline.temporal.set-rate', target: { clipId: clip.clipId },
    parameters: { numerator: Number(rate.numerator), denominator: Number(rate.denominator) },
  }]
  if (direction !== clip.direction) steps.push({
    definitionId: 'timeline.temporal.set-direction', target: { clipId: clip.clipId },
    parameters: { direction },
  })
  if (audio !== null) steps.push({
    definitionId: 'audio.mute.set', target: { audioTrackId: clip.trackId, clipId: clip.clipId },
    parameters: { muted: audio === 'mute' },
  })
  const duration = multiply(subtract(clip.sourceEnd, clip.sourceStart),
    { numerator: rate.denominator, denominator: rate.numerator })
  return { steps, end: add(clip.start, duration) }
}

export type RateConflict = {
  target: string
  revision: string
  rate: string
  direction: ProjectedClip['direction']
  audio: AudioChoice
}

export function rateTarget(scope: string, clip: ProjectedClip) {
  return JSON.stringify([scope, clip.trackId, clip.clipId, clip.artifactId, clip.contentDigest, clip.mediaStreamId])
}

export function ConstantRateEdit({ recovery, clip, route, audioStreamCount, drawCandidate, ...props }: ConfirmedEditProps & {
  recovery?: { scope: string; saved: RateConflict | null; save: (value: RateConflict | null) => void }
  clip: ProjectedClip
  route?: ProjectedAudioRoute
  audioStreamCount: number
  drawCandidate: (candidate: Candidate | null) => void
}) {
  const scope = JSON.stringify([props.head?.projectId, props.head?.revisionId, clip.clipId])
  const [form, setForm] = useState<{ scope: string; rate: string; audio: AudioChoice; direction: ProjectedClip['direction'] } | null>(null)
  const audio = route && !route.mute ? 'follow' : 'mute'
  const current = form?.scope === scope
    ? form : { scope, rate: formatRational(clip.rate), audio, direction: clip.direction } as const
  const proposed = constantRateDraft(clip, current.rate, audioStreamCount === 1 ? current.audio : null, current.direction)
  const onPreview = useCallback((batch: SemanticBatch | null, canonicalTimelineJson?: string) => {
    drawCandidate(batch && canonicalTimelineJson
      ? { revisionId: batch.baseRevisionId, canonicalTimelineJson, kind: 'rate' } : null)
  }, [drawCandidate])
  const target = rateTarget(recovery?.scope ?? '', clip)
  const saved = recovery?.saved?.target === target ? recovery.saved : null
  return <ConfirmedClipEdit {...props} edit="constant rate" useServerCandidate onPreview={onPreview}
    onConflict={() => {
      if (props.head) recovery?.save({ target, revision: props.head.revisionId,
        rate: current.rate, direction: current.direction, audio: current.audio })
    }}
    onAccepted={(...args) => {
      if (saved) recovery?.save(null)
      props.onAccepted(...args)
    }}
    inputIdentity={JSON.stringify(current)} onDiscardDraft={() => setForm(null)}
    draft={proposed && audioStreamCount <= 1 ? () => ({ steps: proposed.steps, ranges: [
      current.direction === 'REVERSE' ? 'Play picture in reverse.' : 'Play picture forward.',
      'Source [' + formatRational(clip.sourceStart) + ', ' + formatRational(clip.sourceEnd) + ') s is unchanged.',
      'Timeline [' + formatRational(clip.start) + ', ' + formatRational(proposed.end) + ') s.',
      audioStreamCount ? (current.audio === 'follow' ? 'Clip audio follows the picture. Its pitch changes with speed.'
        : 'Only this clip’s source audio is muted.') : 'This clip has no embedded audio.',
    ] }) : null}>
    {saved && props.head && saved.revision !== props.head.revisionId && <div role="status">
      Your previous draft ({saved.rate}×, {saved.direction.toLowerCase()}) conflicted with another edit.
      Restore it to preview against the current revision.
      <Button type="button" onClick={() => {
        setForm({ scope, rate: saved.rate, direction: saved.direction, audio: saved.audio })
        recovery?.save(null)
      }}>Restore rate draft</Button>
      <Button type="button" onClick={() => recovery?.save(null)}>Discard rate draft</Button>
    </div>}
    <label>Playback direction <select className="ff-input" aria-label="Playback direction" value={current.direction}
      onChange={event => setForm({ ...current, direction: event.target.value === 'REVERSE' ? 'REVERSE' : 'FORWARD' })}>
      <option value="FORWARD">Forward</option>
      <option value="REVERSE">Reverse</option>
    </select></label>
    <label>Playback rate <Input aria-label="Exact playback rate" value={current.rate}
      onChange={event => setForm({ ...current, rate: event.target.value })} /></label>
    <p>Enter an exact rate from 1/4× to 4×. For example, enter 3/2 for 1.5×. The source trim and timeline start stay fixed.</p>
    {audioStreamCount === 1 && <label>Source audio <select className="ff-input" aria-label="Source audio" value={current.audio}
      onChange={event => setForm({ ...current, audio: event.target.value === 'follow' ? 'follow' : 'mute' })}>
      <option value="follow">Follow picture (pitch changes with speed)</option>
      <option value="mute">Mute this clip’s source audio</option>
    </select></label>}
    {audioStreamCount > 1 && <p>This edit requires a source with at most one audio stream.</p>}
    {!proposed && <p role="status">Enter a positive exact rate from 1/4 through 4.</p>}
  </ConfirmedClipEdit>
}
