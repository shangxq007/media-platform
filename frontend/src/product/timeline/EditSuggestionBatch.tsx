import { useLayoutEffect, useRef, useState } from 'react'
import { Button } from '../../components/design-system'
import { readCutFramePair, sourceCutFailure, type CutFramePair } from '../../api/source-cut-candidates'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { CutDecisionEvidence } from './CutDecisionEvidence'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { SplitFrameEvidence } from './IntraClipCutReview'
import { assertSplitEvidence, splitDetails } from './split-suggestion'
import { batchConflicts, batchPlan, incompletePreview, rowTitle, savedLabelVersions, type EditSuggestion, type EditSuggestionDraft } from './edit-suggestion-batch'

const staleLabels = 'Saved shot labels changed. Regenerate or re-plan the affected proposals and Preview again.'
const stale = 'This Preview is stale. Reload HEAD and preview the current revision.'
type Split = Extract<EditSuggestion, { kind: 'split' }>

async function verifyDisplayedPair(pair: CutFramePair) {
  await Promise.all([pair.before, pair.after].map(frame => {
    const image = new Image()
    image.src = 'data:image/png;base64,' + frame.png
    return image.decode()
  }))
}

export function EditSuggestionBatch({ review, ...edit }: ConfirmedEditProps & { review: EditSuggestionDraft }) {
  const [inspecting, setInspecting] = useState('')
  const reads = useRef(new Map<string, AbortController>())
  useLayoutEffect(() => () => {
    for (const read of reads.current.values()) read.abort()
    reads.current.clear()
  }, [])
  const selected = review.included.flatMap(id => review.rows.find(row => row.id === id) ?? [])
  const inspected = review.rows.find(row => row.id === inspecting)
  const conflicts = batchConflicts(selected)
  const versions = savedLabelVersions(selected)
  const problem = selected.find(row => row.kind === 'transition' && row.issue)
  const pending = selected.some(row => row.kind === 'split' && row.pendingNudge !== undefined)
  const plan = batchPlan(selected)
  const [first, ...rest] = plan.steps

  async function nudge(row: Split, pts: string) {
    if (edit.disabled || !edit.access.canStart() || reads.current.has(row.id)) return
    const read = new AbortController()
    reads.current.set(row.id, read)
    review.nudgeStarted(row.id, pts, read.signal)
    try {
      const pair = await readCutFramePair(row.pair.evidence.pin, pts, read.signal)
      if (read.signal.aborted) return
      assertSplitEvidence(pair.evidence, row.pair.evidence.pin, row.clip)
      splitDetails(pair, row.clip)
      await verifyDisplayedPair(pair)
      if (!read.signal.aborted) review.nudgeFinished(row.id, pts, pair, undefined, read.signal)
    } catch (error) {
      if (!read.signal.aborted) review.nudgeFinished(row.id, pts, undefined, sourceCutFailure(error), read.signal)
    } finally {
      reads.current.delete(row.id)
    }
  }

  function previewFailure(error: unknown) {
    const response = (error as { response?: { status: number; data?: { detail?: string; stepIndex?: number; errorCode?: string } } } | null)?.response
    if (response?.status === 409 && response.data?.errorCode === 'SHOT_LABEL_VERSION_CHANGED') return staleLabels
    if (response?.status === 409 || response?.status === 412) return stale
    const index = response?.data?.stepIndex
    const owner = typeof index === 'number' && plan.owners[index]
    if (owner) return rowTitle(owner) + ' could not be previewed. ' + (response?.data?.detail ?? 'Revise the selection.')
    if (response?.status === 422) return 'The selected batch could not be previewed. ' + (response.data?.detail ?? 'Revise the selection.')
  }

  const canPreview = !!first && !pending && !problem && !conflicts.length && versions.size <= 1
  return <section aria-label="Edit suggestion batch">
    <ConfirmedClipEdit {...edit} edit="suggestion batch" inputIdentity={String(review.version)}
      draft={canPreview ? () => ({ steps: [first, ...rest] as [SemanticStep, ...SemanticStep[]], ranges: plan.ranges }) : null}
      validatePreview={(body, result) => incompletePreview(body, result, plan.owners)}
      previewFailure={previewFailure} staleMessage={stale} staleShotLabelMessage={staleLabels}
      expectedShotLabelVersion={versions.values().next().value}>
      <p>Inspect the evidence, then include only the suggestions you want to preview together.</p>
      {!review.rows.length && <p>Generate cut suggestions, stage template transitions, or review a split in this batch.</p>}
      <p>{selected.length ? selected.length + ' suggestions included.' : 'No suggestions included.'}</p>
      <ul className="space-y-2">
        {review.rows.map(row => <li key={row.id} className="ff-nle-cut-detail">
          <p>{rowTitle(row)}{row.kind === 'proposed-cut' && ' · ' + row.proposal.evidenceSource}</p>
          <Button type="button" aria-pressed={inspecting === row.id} aria-label={'Inspect ' + rowTitle(row)}
            onClick={() => setInspecting(previous => previous === row.id ? '' : row.id)}>Inspect evidence</Button>
          <label><input type="checkbox" aria-label={'Include ' + rowTitle(row)}
            disabled={row.kind === 'transition' && !!row.issue}
            checked={review.included.includes(row.id)} onChange={event => review.include(row.id, event.target.checked)} /> Include in batch</label>
          {row.kind === 'transition' && row.issue && <p role="alert">{row.issue}</p>}
        </li>)}
      </ul>
      {!!conflicts.length && <ul aria-label="Suggestion conflicts">
        {conflicts.map(({ rows: [a, b], clip }) => <li key={JSON.stringify([a.id, b.id])} role="alert">
          {rowTitle(a)} conflicts with {rowTitle(b)}. {clip ? 'Both need clip ' + clip + '.' : 'Both propose a transition at the same cut.'} Exclude one before previewing.
        </li>)}
      </ul>}
      {versions.size > 1 && <p role="alert">The selected suggestions use different saved shot label versions. Re-plan them against one version.</p>}
      {pending && <p role="status">Waiting for the adjusted split evidence.</p>}
      {inspected?.kind === 'transition' && <CutDecisionEvidence key={inspected.id} decision={inspected.decision}
        pin={inspected.suggestion} timeline={inspected.timeline} labels={inspected.labelInput} />}
      {inspected?.kind === 'proposed-cut' && <section aria-label="Staged transition evidence">
        <h4>{rowTitle(inspected)}</h4>
        <p>{inspected.proposal.evidenceSource}</p>
        <p>{inspected.proposal.savedLabelVersion === null ? 'Explicit clip bindings' : 'Saved shot labels · version ' + inspected.proposal.savedLabelVersion}</p>
        <p>{inspected.proposal.transition.definitionId} · {inspected.proposal.transition.duration} s</p>
        <p>{inspected.proposal.reason}</p>
      </section>}
      {inspected?.kind === 'split' && <section aria-label="Batch split evidence" key={inspected.id}>
        <h4>{rowTitle(inspected)}</h4>
        {!inspected.pendingNudge && <SplitFrameEvidence pair={inspected.pair} clip={inspected.clip} />}
        {inspected.issue && <p role="alert">{inspected.issue}</p>}
        <Button type="button" disabled={!!inspected.pendingNudge || inspected.pair.earlierBoundaryPts === null}
          onClick={() => inspected.pair.earlierBoundaryPts && void nudge(inspected, inspected.pair.earlierBoundaryPts)}>One frame earlier</Button>
        <Button type="button" disabled={!!inspected.pendingNudge || inspected.pair.laterBoundaryPts === null}
          onClick={() => inspected.pair.laterBoundaryPts && void nudge(inspected, inspected.pair.laterBoundaryPts)}>One frame later</Button>
      </section>}
    </ConfirmedClipEdit>
  </section>
}
