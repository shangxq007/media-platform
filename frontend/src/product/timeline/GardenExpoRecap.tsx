import { useLayoutEffect, useRef, useState } from 'react'
import { projectShotLabels } from '../../api/project-shot-labels'
import { Button } from '../../components/design-system'
import { gardenExpoRecap, planGardenExpoRecap, type GardenExpoRecapPlan, type RecapChoices, type RecapRole,
  type SavedRecapLabels } from './garden-expo-recap'
import type { ShotLabelsPin } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'

export function GardenExpoRecap({ tenant, pin, timeline, disabled, onPlan, onStage }: {
  tenant: string
  pin: ShotLabelsPin
  timeline: TimelineProjection
  disabled: boolean
  onPlan: (plan: GardenExpoRecapPlan) => void
  onStage: (plan: GardenExpoRecapPlan, timeline: TimelineProjection) => void
}) {
  const [basis, setBasis] = useState<{ saved: SavedRecapLabels; choices: RecapChoices; plan: GardenExpoRecapPlan } | null>(null)
  const [pending, setPending] = useState(false)
  const [problem, setProblem] = useState('')
  const reading = useRef<AbortController | null>(null)
  useLayoutEffect(() => () => reading.current?.abort(), [])

  function compute(saved: SavedRecapLabels, choices: RecapChoices) {
    const plan = planGardenExpoRecap(tenant, pin, timeline, saved, choices)
    setBasis({ saved, choices, plan })
    onPlan(plan)
  }

  async function run() {
    if (disabled || reading.current) return
    const request = new AbortController()
    reading.current = request
    setPending(true); setProblem('')
    try {
      const saved = await projectShotLabels.load(pin, request.signal)
      if (request.signal.aborted) return
      compute(saved, basis?.saved.version === saved.version ? basis.choices : {})
    } catch (error) {
      if (!request.signal.aborted) setProblem(error instanceof Error ? error.message : 'Could not read the saved shot labels.')
    } finally {
      if (reading.current === request) { reading.current = null; setPending(false) }
    }
  }

  function choose(id: RecapRole, key: string) {
    if (!basis || pending || disabled) return
    const choices = { ...basis.choices }
    if (key) choices[id] = key
    else delete choices[id]
    compute(basis.saved, choices)
  }

  function download() {
    if (!basis) return
    const url = URL.createObjectURL(new Blob([JSON.stringify(basis.plan, null, 2) + '\n'], { type: 'application/json' }))
    try {
      const anchor = document.createElement('a')
      anchor.href = url
      anchor.download = 'garden-expo-recap-plan.json'
      anchor.click()
    } finally { URL.revokeObjectURL(url) }
  }

  return <section aria-label="Garden Expo recap" className="ff-nle-cut-detail">
    <h3>{gardenExpoRecap.title}</h3>
    <p>Match the template’s roles on this saved timeline using saved shot labels. Unsaved labels and model predictions are not inputs.</p>
    <Button type="button" disabled={disabled || pending} onClick={() => void run()}>Run Garden Expo recap</Button>
    {pending && <p role="status">Reading the saved shot-label version…</p>}
    {problem && <p role="alert">{problem}</p>}
    {basis && <>
      <p>Template version {basis.plan.basis.templateVersion} · Saved label-set version {basis.plan.basis.labelVersion}</p>
      <p>Project {pin.projectId} · Revision {pin.baseRevisionId} · Snapshot {pin.baseContentHash}</p>
      <ol aria-label="Recap roles" className="space-y-2">
        {basis.plan.roles.map(row => <li key={row.id}>
          <p>{row.id} · {row.label}</p>
          {row.status === 'MISSING' && <p>No saved shot matches this role.</p>}
          {row.status === 'AMBIGUOUS' && <p>Multiple saved shots match. Choose one for this role.</p>}
          {row.status === 'INVALID_CHOICE' && <p>The chosen shot no longer matches this role.</p>}
          {row.selected && <p>Matched {row.selected.trackId} · {row.selected.clipId} at {row.selected.timelineStart} s from saved label {row.label}.</p>}
          {row.candidates.length > 1 && <label>Choose {row.id} shot <select aria-label={'Choose ' + row.id + ' shot'} disabled={pending || disabled}
            value={basis.choices[row.id] ?? ''} onChange={event => choose(row.id, event.target.value)}>
            <option value="">Choose a saved shot</option>
            {row.candidates.map(clip => <option key={clip.key} value={clip.key}>
              {clip.trackId} · {clip.clipId} at {clip.timelineStart} s
            </option>)}
          </select></label>}
        </li>)}
      </ol>
      <ol aria-label="Recap cut decisions" className="space-y-2">
        {basis.plan.cuts.map(cut => <li key={cut.from + ':' + cut.to}>
          <p>{cut.from} → {cut.to}</p>
          {cut.decision && <p>{cut.decision.trackId} · {cut.decision.outgoingClipId} → {cut.decision.incomingClipId} at {cut.decision.cutTime} s</p>}
          {cut.decision?.outcome === 'KEEP_HARD_CUT' && <p>Keep hard cut</p>}
          {cut.decision?.transition && <p>{cut.decision.transition.definitionId} · {cut.decision.transition.duration} s</p>}
          <p>{cut.reason}</p>
          {cut.decision?.crossingCues?.map(cue => <p key={cue.cueId}>{cue.cueId} · [{cue.start}, {cue.end}) s</p>)}
        </li>)}
      </ol>
      <Button type="button" disabled={disabled || pending} onClick={() => onStage(basis.plan, timeline)}>
        Stage recap proposals ({basis.plan.suggestions.length})
      </Button>
      <Button type="button" onClick={download}>Download recap plan</Button>
    </>}
  </section>
}
