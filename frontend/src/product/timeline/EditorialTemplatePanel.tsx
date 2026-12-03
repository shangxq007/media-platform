import { useLayoutEffect, useRef, useState } from 'react'
import reelExample from '../../../../operation-module/src/main/resources/editorial-templates/garden-reel.v1.json'
import cutExample from '../../../../operation-module/src/main/resources/editorial-templates/garden-cuts.v1.json'
import performanceExample from '../../../../operation-module/src/main/resources/editorial-templates/live-performance.v1.json'
import { planEditorialTemplate, sourceReelRecipe, templateSchema, type ClipRef, type EditorialPlan,
  type EditorialTemplate } from '../../api/editorial-template'
import { projectShotLabels } from '../../api/project-shot-labels'
import { Button, Input } from '../../components/design-system'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { videoTimelineClips, timelineClipKey, type TimelineRevisionPin } from './timeline-video-clips'
import { reviewedPolicy, type ProposalBasis } from './proposal-basis'
import type { StagedCutProposal } from './edit-suggestion-batch'
import { readVideoTransitionRecipe } from './transition-paste-plan'
import type { TimelineProjection } from './timeline-projection'

const examples = [reelExample, cutExample, performanceExample].map(example => templateSchema.parse(example))
const key = (template: EditorialTemplate) => JSON.stringify([template.id, template.version])
const stale = 'Saved shot labels changed. Plan the template again and Preview.'

function shotDescription(shot: EditorialPlan['shots'][number]) {
  return shot.role + ' · ' + shot.trackId + ' / ' + shot.clipId + ' · source [' + shot.sourceIn + ', ' + shot.sourceOut
    + ') s → timeline [' + shot.timelineIn + ', ' + shot.timelineOut + ') s · ' + shot.audio
}
function cutDescription(cut: EditorialPlan['cuts'][number]) {
  return cut.from + ' → ' + cut.to + ' · ' + cut.outcome + (cut.transition ? ' · ' + cut.transition.definitionId
    + ' ' + cut.transition.duration + ' s' : '') + ' · ' + cut.reason
}

function cutProposals(plan: EditorialPlan, basis: ProposalBasis): StagedCutProposal[] {
  const cuts = plan.cuts.filter(cut => cut.outcome === 'SUGGEST')
  if (cuts.length !== plan.operations.length) throw new Error('The plan does not pair each proposed cut with one operation.')
  return cuts.map(({ trackId, cutTime, outgoingClipId, incomingClipId, transition, reason }, i) => {
    const step = plan.operations[i]
    if (!trackId || !cutTime || !outgoingClipId || !incomingClipId || !transition
        || step.definitionId !== 'timeline.transition.' + transition.definitionId.replace(/^video\./, '') + '.create'
        || !('target' in step && step.target && 'clipId' in step.target && step.target.clipId === outgoingClipId)
        || !('parameters' in step && step.parameters && 'incomingClipId' in step.parameters
          && step.parameters.incomingClipId === incomingClipId)) {
      throw new Error('A proposed operation does not match its reviewed cut.')
    }
    const recipe = readVideoTransitionRecipe({ ...step.parameters, definitionId: transition.definitionId })
    return { trackId, cutTime, outgoingClipId, incomingClipId, reason, step, transition: recipe,
      evidenceSource: plan.basis.templateId + ' · v' + plan.basis.templateVersion,
      basis }
  })
}

export function EditorialTemplatePanel({ pin, timeline, onStageCuts, ...edit }: ConfirmedEditProps & {
  pin: TimelineRevisionPin; timeline: TimelineProjection; onStageCuts: (proposals: readonly StagedCutProposal[]) => void
}) {
  const [open, setOpen] = useState(false)
  const [custom, setCustom] = useState<EditorialTemplate | null>(null)
  const [definition, setDefinition] = useState('')
  const [template, setTemplate] = useState<EditorialTemplate | null>(null)
  const [duration, setDuration] = useState('')
  const [useSaved, setUseSaved] = useState(true)
  const [bindings, setBindings] = useState<Record<string, string>>({})
  const [choices, setChoices] = useState<Record<string, ClipRef>>({})
  const [review, setReview] = useState<{ plan: EditorialPlan; basis: ProposalBasis; visit: number }>()
  const [pending, setPending] = useState(false)
  const [staged, setStaged] = useState(false)
  const [error, setError] = useState('')
  const reading = useRef<AbortController | null>(null)
  const sequence = useRef(0)
  const clips = videoTimelineClips(timeline)
  const plans = custom ? [...examples.filter(item => key(item) !== key(custom)), custom] : examples

  useLayoutEffect(() => () => reading.current?.abort(), [])

  function retire() {
    reading.current?.abort()
    reading.current = null
    setPending(false); setReview(undefined); setStaged(false); setError('')
  }

  function chooseTemplate(next: EditorialTemplate) {
    retire()
    setTemplate(next); setDuration(next.reel?.defaultDuration ?? '')
    setChoices({}); setBindings({})
  }

  async function plan(nextChoices: Record<string, ClipRef>) {
    if (!template || edit.disabled || !edit.access.canStart()) return
    retire()
    const request = new AbortController()
    reading.current = request
    const visit = ++sequence.current
    setPending(true); setChoices(nextChoices)
    try {
      const result = await planEditorialTemplate(pin, {
        template, choices: nextChoices, ...(duration.trim() ? { targetDuration: duration.trim() } : {}),
        ...(useSaved ? {} : { bindings: clips.flatMap(c => bindings[c.key]
          ? [{ role: bindings[c.key], trackId: c.trackId, clipId: c.clipId }] : []) }),
      }, request.signal)
      if (!request.signal.aborted && reading.current === request) {
        const { templateId, templateVersion, templateDigest, savedLabelVersion } = result.basis
        setReview({ plan: result, visit, basis: {
          source: 'TEMPLATE', labelOrigin: savedLabelVersion === null ? 'EXPLICIT' : 'SAVED',
          template: { id: templateId, version: templateVersion, digest: templateDigest },
          ...(savedLabelVersion === null ? {} : { savedLabelVersion }),
          policy: reviewedPolicy(template.transitionPolicy),
        } })
      }
    } catch (problem) {
      if (!request.signal.aborted && reading.current === request) setError(
        (problem as { response?: { data?: { detail?: string } } }).response?.data?.detail
        ?? (problem instanceof Error ? problem.message : 'Could not plan the editorial template.'))
    } finally {
      if (reading.current === request) { reading.current = null; setPending(false) }
    }
  }

  const result = review?.plan
  const basis = review?.basis
  const reel = template?.recipe === sourceReelRecipe
  const operations = result?.operations ?? []
  const packet = reel && staged && operations.length ? result : null
  const expected = packet?.basis.savedLabelVersion ?? undefined
  const descriptions = result ? [...result.shots.map(shotDescription), ...result.cuts.map(cutDescription)] : []
  const fields = <fieldset disabled={pending} className="space-y-2">
    <label>Editorial template <select aria-label="Editorial template" value={template ? key(template) : ''} onChange={event => {
      const next = plans.find(item => key(item) === event.target.value)
      if (next) chooseTemplate(next)
    }}>
      <option value="" disabled>Choose a template or load a definition</option>
      {plans.map(item => <option key={key(item)} value={key(item)}>{item.title} · v{item.version}</option>)}
    </select></label>
    <details>
      <summary>Load a template definition</summary>
      <label>Template definition JSON <textarea rows={4} value={definition} onChange={event => setDefinition(event.target.value)} /></label>
      <Button type="button" disabled={!definition.trim()} onClick={() => {
        try {
          const loaded = templateSchema.parse(JSON.parse(definition))
          setCustom(loaded); chooseTemplate(loaded)
        } catch { setError('The template definition is invalid.') }
      }}>Use template definition</Button>
    </details>
    {template && <><p>Vocabulary {template.vocabulary.id} · version {template.vocabulary.version}</p>
    {template.recipe === sourceReelRecipe && <label>Target duration (seconds) <Input value={duration} maxLength={25}
      onChange={event => { retire(); setDuration(event.target.value) }} /></label>}
    <label>Role binding source <select aria-label="Role binding source" value={useSaved ? 'saved' : 'explicit'} onChange={event => {
      retire(); setChoices({}); setUseSaved(event.target.value === 'saved')
    }}><option value="saved">Saved shot labels</option><option value="explicit">Explicit clip bindings</option></select></label>
    {!useSaved && <ul aria-label="Explicit clip bindings">{clips.map(clip => <li key={clip.key}>
      <label>Bind {clip.trackId} / {clip.clipId} <select aria-label={'Bind ' + clip.trackId + ' / ' + clip.clipId} value={bindings[clip.key] ?? ''} onChange={event => {
        retire(); setChoices({}); setBindings(old => ({ ...old, [clip.key]: event.target.value }))
      }}><option value="">Unbound</option>{template.slots.map(slot => <option key={slot.role}>{slot.role}</option>)}</select></label>
    </li>)}</ul>}
    <Button type="button" onClick={() => void plan(choices)}>Plan editorial template</Button></>}
  </fieldset>

  const content = <>
    <p>Plan changes to the saved revision. Only Confirm writes the Timeline.</p>
    {fields}
    {pending && <p role="status">Planning the pinned editorial template…</p>}
    {error && <p role="alert">{error}</p>}
    {result && <>
      <p>Template {result.basis.templateId} · version {result.basis.templateVersion}
        {result.basis.savedLabelVersion !== null && ' · Saved label-set version ' + result.basis.savedLabelVersion}</p>
      {result.duration !== null && <p aria-label="Template duration">Planned {result.duration} s · Shortfall {result.shortfall} s</p>}
      <ul aria-label="Reviewed role bindings">{result.roles.map(role => {
        const selected = role.selected ? timelineClipKey(role.selected.trackId, role.selected.clipId) : ''
        const unavailable = role.candidates.some(c => timelineClipKey(c.trackId, c.clipId) === selected) ? null : role.selected
        return <li key={role.id}>
          <label>Choose {role.id} shot <select aria-label={'Choose ' + role.id + ' shot'} value={selected}
            disabled={pending || !role.candidates.length} onChange={event => {
              const next = role.candidates.find(c => timelineClipKey(c.trackId, c.clipId) === event.target.value)
              if (next) void plan({ ...choices, [role.id]: { trackId: next.trackId, clipId: next.clipId } })
            }}>
            <option value="" disabled>Choose an eligible shot</option>
            {unavailable && <option value={selected} disabled>{unavailable.trackId} / {unavailable.clipId} · Unavailable in this plan</option>}
            {role.candidates.map(c => <option key={timelineClipKey(c.trackId, c.clipId)} value={timelineClipKey(c.trackId, c.clipId)}>
              {c.trackId} / {c.clipId} · [{c.sourceIn}, {c.sourceOut}) s
            </option>)}
          </select></label>
        </li>
      })}</ul>
      {result.issues.map((problem, i) => <p key={i} role="alert">{problem}</p>)}
      {!!result.exclusions.length && <ul aria-label="Excluded sources">{result.exclusions.map((reason, i) => <li key={i}>{reason}</li>)}</ul>}
      <ol aria-label="Template decisions">{descriptions.map((text, i) => <li key={i}>{text}</li>)}</ol>
      <Button type="button" disabled={!operations.length || (reel && staged)} onClick={() => {
        if (reel) setStaged(true)
        else if (basis) {
          try {
            onStageCuts(cutProposals(result, basis))
            setError(''); setStaged(true)
          } catch (problem) { setError(problem instanceof Error ? problem.message : 'Could not stage the cut proposals.') }
        }
      }}>{reel && staged ? 'Template operations staged' : 'Stage template operations'}</Button>
      {!reel && staged && <p role="status">Template transitions staged. Select, Preview and Confirm them in Edit suggestion batch.</p>}
    </>}
  </>
  return <section aria-label="Editorial templates" className="ff-nle-cut-detail">
    <Button type="button" aria-expanded={open} onClick={() => { retire(); setOpen(old => !old) }}>
      {open ? 'Close editorial templates' : 'Open editorial templates'}
    </Button>
    {open && (reel ? <ConfirmedClipEdit {...edit} edit="editorial template" inputIdentity={String(review?.visit ?? '')}
      draft={packet && basis ? () => ({ steps: [operations[0], ...operations.slice(1)], ranges: descriptions,
        proposalBasis: operations.map((_, stepIndex) => ({ ...basis, stepIndex })) }) : null}
      staleShotLabelMessage={stale}
      verifyBasis={expected === undefined ? undefined : async signal => {
        try { return (await projectShotLabels.load(pin, signal)).version === expected ? undefined : stale }
        catch { return 'Could not verify the saved shot label version.' }
      }}
      validatePreview={(body, preview) => preview.batchId === body.batchId && preview.baseRevisionId === body.baseRevisionId
        && preview.baseContentHash === body.baseContentHash && !preview.noOp
        && preview.steps.length === body.operations.length && preview.outcomes?.length === body.operations.length
        && preview.outcomes.every((outcome, i) => outcome.index === i && outcome.status === 'APPLIED')
        ? undefined : 'Server Preview does not cover the reviewed template operations.'}>
      {content}
    </ConfirmedClipEdit> : <fieldset disabled={edit.disabled || edit.access.blocked}>{content}</fieldset>)}
  </section>
}
