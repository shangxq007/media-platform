import type { CutDecision } from './cut-suggestion-generation'
import { ShotFrameInspection } from './ShotLabelEditor'
import { videoShotClips, type ShotLabelsPin } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'

export type DecisionLabelInput = { kind: 'saved'; version: number } | { kind: 'draft' | 'imported' }

export const decisionKey = (row: CutDecision) =>
  JSON.stringify([row.trackId, row.outgoingClipId, row.incomingClipId, row.cutTime])

export function CutDecisionEvidence({ decision, pin, timeline, labels }: {
  decision: CutDecision
  pin: ShotLabelsPin
  timeline: TimelineProjection
  labels: DecisionLabelInput
}) {
  const clips = videoShotClips(timeline)
  const source = labels.kind === 'saved' ? 'Saved shot labels · version ' + labels.version
    : labels.kind === 'imported' ? 'Imported shot labels' : 'Unsaved shot label draft'
  return <section aria-label="Cut decision evidence" className="ff-nle-cut-detail">
    <h4>Cut decision evidence</h4>
    <dl>
      <dt>Track</dt><dd>{decision.trackId}</dd>
      <dt>Clip pair</dt><dd>{decision.outgoingClipId} → {decision.incomingClipId}</dd>
      <dt>Exact cut time</dt><dd>{decision.cutTime} s</dd>
      <dt>Label input</dt><dd>{source}</dd>
      <dt>Decision</dt><dd>{decision.outcome === 'KEEP_HARD_CUT' ? 'Keep hard cut'
        : decision.outcome === 'KEEP_TRANSITION' ? 'Keep saved transition'
          : decision.transition && <>{decision.transition.definitionId} · {decision.transition.duration} s</>}</dd>
    </dl>
    <p>{decision.reason} <code>{decision.code}</code></p>
    {decision.crossingCues && <section aria-label="Subtitles crossing the cut">
      <h5>Subtitles crossing the cut</h5>
      <ul>{decision.crossingCues.map(cue => {
        const subtitle = timeline.subtitles?.find(row => row.cueId === cue.cueId && row.start === cue.start && row.end === cue.end)
        return <li key={cue.cueId}>
          {subtitle && <q>{subtitle.text}</q>}
          <p>{cue.cueId} · [{cue.start}, {cue.end}) s</p>
        </li>
      })}</ul>
    </section>}
    <div className="ff-nle-decision-shots">
      {(['outgoing', 'incoming'] as const).map(side => {
        const id = side === 'outgoing' ? decision.outgoingClipId : decision.incomingClipId
        const shot = clips.find(row => row.trackId === decision.trackId && row.clipId === id)
        const name = side === 'outgoing' ? 'Outgoing shot' : 'Incoming shot'
        return <section key={side} aria-label={name}>
          <h5>{name} · {id}</h5>
          <p>Label used · {decision.labels[side] ?? 'Unlabeled'}</p>
          {shot ? <ShotFrameInspection pin={pin} trackId={shot.trackId} clipId={shot.clipId}
            start={shot.sourceStart} end={shot.sourceEnd} /> : <p>Representative frame unavailable.</p>}
        </section>
      })}
    </div>
  </section>
}
