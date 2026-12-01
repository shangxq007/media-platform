import { useLayoutEffect, useRef, useState } from 'react'
import { gardenExpoRoughCut, type RoughCutChoices, type RoughCutPlan } from '../../api/garden-expo-rough-cut'
import { projectShotLabels } from '../../api/project-shot-labels'
import { Button, Input } from '../../components/design-system'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { ShotLabelsPin } from './shot-labels'
import { RoughCutSourcePreflight, type PreflightClip } from './RoughCutSourcePreflight'
import type { TimelineProjection } from './timeline-projection'

const defaultBrief = '做一条 60 秒的《方寸花里》园博会回顾，保留采访原声'
const staleLabels = 'Saved shot labels changed. Plan the rough cut again and Preview.'

function shotRange(shot: RoughCutPlan['shots'][number]) {
  return shot.label + ' · ' + shot.source.trackId + ' / ' + shot.source.clipId
    + ' · source [' + shot.sourceIn + ', ' + shot.sourceOut + ') s'
    + ' → timeline [' + shot.timelineIn + ', ' + shot.timelineOut + ') s'
    + ' · ' + shot.entry + ' · ' + shot.audio
}

export function roughCutDraft(plan: RoughCutPlan) {
  if (!plan.stageable || !plan.replaceClipIds.length || !plan.shots.length || !plan.basis.savedLabelVersion) {
    throw new Error('Plan a complete rough cut on the saved source reel first.')
  }
  const remove: SemanticStep = { definitionId: 'timeline.delete', target: { clipIds: plan.replaceClipIds } }
  const steps: [SemanticStep, ...SemanticStep[]] = [remove]
  for (const shot of plan.shots) {
    const { clipId, trackId, mediaAssetId, artifactId, contentDigest, mediaStreamId } = shot.source
    steps.push({ definitionId: 'timeline.media-clip.add',
      parameters: { clipId, trackId, mediaAssetId, artifactId, contentDigest, mediaStreamId, rateNumerator: 1,
        rateDenominator: 1, direction: 'FORWARD', sourceStart: shot.sourceIn, sourceEnd: shot.sourceOut,
        timelineStart: shot.timelineIn, timelineEnd: shot.timelineOut } })
    if (shot.audio === 'SOURCE_AUDIO_AT_UNITY') {
      steps.push({ definitionId: 'audio.gain.set', target: { clipId, audioTrackId: trackId }, parameters: { linear: 1 } })
    }
  }
  return { steps, ranges: ['Replace the source reel with ' + plan.shots.length + ' shots · ' + plan.duration + ' s',
    ...plan.shots.map(shotRange)] }
}

export function GardenExpoRoughCut({ pin, timeline, onLocate, ...edit }: ConfirmedEditProps & {
  pin: ShotLabelsPin; timeline: TimelineProjection; onLocate: (clip: PreflightClip) => void
}) {
  const [brief, setBrief] = useState(defaultBrief)
  const [choices, setChoices] = useState<RoughCutChoices>({})
  const [review, setReview] = useState<{ plan: RoughCutPlan; visit: number } | null>(null)
  const [staged, setStaged] = useState(false)
  const [pending, setPending] = useState(false)
  const [problem, setProblem] = useState('')
  const reading = useRef<AbortController | null>(null)
  const sequence = useRef(0)
  useLayoutEffect(() => () => reading.current?.abort(), [])

  function retire() {
    reading.current?.abort()
    reading.current = null
    setReview(null); setStaged(false); setPending(false); setProblem('')
  }

  async function run(next: RoughCutChoices) {
    if (edit.disabled || !edit.access.canStart()) return
    retire()
    const request = new AbortController()
    const visit = ++sequence.current
    reading.current = request
    setChoices(next); setPending(true)
    try {
      const plan = await gardenExpoRoughCut.plan(pin, brief, next, request.signal)
      if (!request.signal.aborted && reading.current === request) setReview({ plan, visit })
    } catch (error) {
      if (!request.signal.aborted && reading.current === request) {
        setProblem((error as { response?: { data?: { detail?: string } } }).response?.data?.detail
          ?? (error instanceof Error ? error.message : 'Rough-cut planning is unavailable.'))
      }
    } finally {
      if (reading.current === request) { reading.current = null; setPending(false) }
    }
  }
  const plan = review?.plan
  const packet = plan?.stageable && staged ? plan : null
  return <section aria-label="Garden Expo rough cut" className="ff-nle-cut-detail">
    <h3>Garden Expo rough cut</h3>
    <RoughCutSourcePreflight key={JSON.stringify([pin.projectId, pin.baseRevisionId, pin.baseContentHash])}
      pin={pin} timeline={timeline} onLocate={onLocate} />
    <ConfirmedClipEdit {...edit} edit="rough cut" inputIdentity={String(review?.visit ?? '')}
      draft={packet ? () => roughCutDraft(packet) : null}
      expectedShotLabelVersion={packet?.basis.savedLabelVersion} staleShotLabelMessage={staleLabels}
      validatePreview={(body, result) => result.batchId === body.batchId && result.baseRevisionId === body.baseRevisionId
        && result.baseContentHash === body.baseContentHash && result.noOp === false && result.steps.length === body.operations.length
        && result.outcomes?.length === body.operations.length
        && result.outcomes.every((outcome, index) => outcome.index === index && outcome.status === 'APPLIED')
        ? undefined : 'Server Preview does not cover every reviewed rough-cut operation.'}
      verifyBasis={packet ? async signal => {
        try {
          const current = await projectShotLabels.load(pin, signal)
          return current.version === packet.basis.savedLabelVersion ? undefined : staleLabels
        } catch { return 'Could not verify the saved shot label version.' }
      } : undefined}>
      <p>Assemble a single saved video source reel. Planning does not change the timeline.</p>
      <label>Editorial brief <Input value={brief} maxLength={180} onChange={event => {
        setBrief(event.target.value); setChoices({}); retire()
      }} /></label>
      <Button type="button" disabled={pending} onClick={() => void run(choices)}>Plan rough cut</Button>
      {pending && <p role="status">Planning from the saved source reel…</p>}
      {problem && <p role="alert">{problem}</p>}
      {plan && <>
        <p>Planner {plan.planner} · Saved label-set version {plan.basis.savedLabelVersion}</p>
        <p>Project {plan.basis.projectId} · Revision {plan.basis.baseRevisionId} · Snapshot {plan.basis.baseContentHash}</p>
        {plan.constraints && <p aria-label="Interpreted brief">{plan.constraints.title} · Target {plan.constraints.targetDuration} s
          · {plan.constraints.timelineFps} fps · Keep the full interview in sync with its source audio</p>}
        <p aria-label="Rough-cut duration">Planned {plan.duration} s · Shortfall {plan.shortfall} s</p>
        {plan.unresolved.map(issue => <p key={issue} role="alert">{issue}</p>)}
        {plan.exclusions.length > 0 && <ul aria-label="Excluded rough-cut shots">
          {plan.exclusions.map(reason => <li key={reason}>{reason}</li>)}
        </ul>}
        <ul aria-label="Eligible shots">
          {plan.roles.map(role => <li key={role.label}>
            <label>Choose {role.label} shot <select className="ff-input" aria-label={'Choose ' + role.label + ' shot'}
              value={role.selectedClipId ?? ''} disabled={pending || !role.candidates.length}
              onChange={event => void run({ ...choices, [role.label]: event.target.value })}>
              {!role.selectedClipId && <option value="" disabled>Choose an eligible shot</option>}
              {role.candidates.map(source => <option key={source.clipId} value={source.clipId}>
                {source.trackId} / {source.clipId} · usable [{source.usableIn}, {source.usableOut}) s
              </option>)}
            </select></label>
          </li>)}
        </ul>
        <ol aria-label="Ordered rough-cut shots">
          {plan.shots.map(shot => <li key={shot.label}><p>{shotRange(shot)}</p><p>{shot.reason}</p>
            <p>Asset {shot.source.mediaAssetId} · Stream {shot.source.mediaStreamId}</p></li>)}
        </ol>
        {plan.stageable && <p>Confirm replaces {plan.replaceClipIds.length} source-reel clips on this saved revision. Undo restores the reel.</p>}
        <Button type="button" disabled={!plan.stageable || staged} onClick={() => setStaged(true)}>
          {staged ? 'Rough cut staged' : 'Stage rough cut'}
        </Button>
      </>}
    </ConfirmedClipEdit>
  </section>
}
