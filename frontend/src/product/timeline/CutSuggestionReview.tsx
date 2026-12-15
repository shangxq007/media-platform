import { useLayoutEffect, useRef, useState } from 'react'
import { Button } from '../../components/design-system'
import { generateCutSuggestions, transitionPolicySchema, type TransitionPolicy, type CutDecision } from './cut-suggestion-generation'
import { readShotLabels, readShotVocabulary, shotLabelsPacket, videoShotClips, SHOT_LABELS_SCHEMA, type ShotLabel } from './shot-labels'
import { defaultVocabulary, sameVocabulary, vocabularySchema, type EditorialVocabulary } from './editorial-vocabulary'
import { ShotLabelEditor } from './ShotLabelEditor'
import { CutDecisionEvidence, decisionKey, type DecisionLabelInput } from './CutDecisionEvidence'
import type { GeneratedBatchCuts } from './edit-suggestion-batch'
import { ShotLabelReuse } from './ShotLabelReuse'
import { useProjectShotLabels } from './useProjectShotLabels'
import type { CanonicalHeadReference } from './gateways'
import { CUT_SUGGESTIONS_SCHEMA, readCutSuggestions, suggestionPinIssue, type CutSuggestion } from './cut-suggestions'
import type { TimelineProjection } from './timeline-projection'
import { generatedProposalBasis, type ProposalBasis } from './proposal-basis'
import type { VideoTransitionRecipe } from './transition-paste-plan'

function recipeLabel(recipe: VideoTransitionRecipe) {
  return [recipe.definitionId, 'direction' in recipe && recipe.direction, 'curve' in recipe && recipe.curve,
    recipe.duration + ' s'].filter(Boolean).join(' · ')
}

const emptyLabels: ReadonlyMap<string, ShotLabel> = new Map()
const emptyClears: ReadonlySet<string> = new Set()

type LabelDraft = {
  scope: string
  labels: ReadonlyMap<string, ShotLabel>
  vocabulary: EditorialVocabulary
  clearedBeforeLoad?: ReadonlySet<string>
  importedAtVersion?: number
}

type ReviewSelection =
  | { kind: 'suggestion'; id: string; inspect: boolean }
  | { kind: 'decision'; key: string }
  | null

function downloadJson(name: string, value: unknown) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(value, null, 2) + '\n'], { type: 'application/json' }))
  try {
    const link = document.createElement('a')
    link.href = url
    link.download = name
    link.click()
  } finally {
    URL.revokeObjectURL(url)
  }
}

export function CutSuggestionReview({ head, timeline, disabled, historical = false, snapshotRejected, onReloadSnapshot, onLocate, onClear, onBatchCuts }: {
  head: Pick<CanonicalHeadReference, 'projectId' | 'revisionId' | 'contentHash'> | null
  timeline: TimelineProjection | null
  disabled: boolean
  historical?: boolean
  snapshotRejected: boolean
  onReloadSnapshot: () => void
  onLocate: (suggestion: CutSuggestion, basis: ProposalBasis) => void
  onClear: () => void
  onBatchCuts?: (report: GeneratedBatchCuts | null) => void
}) {
  const [open, setOpen] = useState(false)
  const [input, setInput] = useState('')
  const [observationFile, setObservationFile] = useState<File | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)
  const pin = head ? { projectId: head.projectId, baseRevisionId: head.revisionId, baseContentHash: head.contentHash } : null
  const draftScope = pin ? JSON.stringify([pin.projectId, pin.baseRevisionId, pin.baseContentHash]) : ''
  const [draft, setDraft] = useState<LabelDraft | null>(null)
  const scopedDraft = draft?.scope === draftScope ? draft : null
  const labels = scopedDraft?.labels ?? emptyLabels
  const vocabulary = scopedDraft?.vocabulary ?? defaultVocabulary
  const [policyInput, setPolicyInput] = useState('')
  const [vocabularyInput, setVocabularyInput] = useState('')
  const [policy, setPolicy] = useState<TransitionPolicy | undefined>()
  const clearedBeforeLoad = scopedDraft?.clearedBeforeLoad ?? emptyClears
  const [generated, setGenerated] = useState<{ timeline: TimelineProjection; result: ReturnType<typeof generateCutSuggestions>;
    labelInput: DecisionLabelInput; basis: ProposalBasis | null } | null>(null)
  const [reviewFocus, setReviewFocus] = useState<ReviewSelection>(null)
  const [generating, setGenerating] = useState(false)
  const generation = useRef(0)
  const [imported, setImported] = useState<{ suggestions: CutSuggestion[]; basis: ProposalBasis } | null>(null)
  const [skipped, setSkipped] = useState<ReadonlySet<string>>(new Set())
  const [issue, setIssue] = useState('')
  const visible = generated && generated.timeline === timeline && generated.result.report.projectId === pin?.projectId
    && generated.result.report.baseRevisionId === pin.baseRevisionId
    && generated.result.report.baseContentHash === pin.baseContentHash ? generated : null
  const visibleResult = visible?.result
  const suggestions = generated ? visibleResult?.suggestions.suggestions ?? [] : imported?.suggestions ?? []
  const selected = reviewFocus?.kind === 'suggestion' ? suggestions.find(row => row.id === reviewFocus.id) : undefined
  const pinIssue = selected ? suggestionPinIssue(selected, head) : null
  const isSkipped = !!selected && skipped.has(selected.id)
  // Only a current report can explain a suggestion. Its ID, not its time,
  // distinguishes proposals on different tracks and binds both controls.
  const decision = visibleResult?.report.decisions.find(row => reviewFocus?.kind === 'decision'
    ? decisionKey(row) === reviewFocus.key
    : reviewFocus?.inspect && selected !== undefined && row.suggestionId === selected.id)
  const decisionId = decision ? decisionKey(decision) : ''
  const persistence = useProjectShotLabels(pin, draftScope, timeline, labels, (next, savedVocabulary) => {
    reset()
    clearFile()
    if (!sameVocabulary(vocabulary, savedVocabulary)) setPolicy(undefined)
    setDraft({ scope: draftScope, labels: next, vocabulary: savedVocabulary })
  }, vocabulary)
  const hasDraft = persistence.dirty || (persistence.version === undefined && clearedBeforeLoad.size > 0)

  useLayoutEffect(() => {
    setGenerating(false)
    return () => { generation.current += 1 }
  }, [head?.projectId, head?.revisionId, head?.contentHash, timeline])

  useLayoutEffect(() => {
    setDraft(null)
    setPolicy(undefined); setPolicyInput(''); setVocabularyInput('')
    setObservationFile(null)
    if (fileInput.current) fileInput.current.value = ''
  }, [draftScope])

  function selectFirst(suggestions: CutSuggestion[]) {
    const first = suggestions[0]
    setReviewFocus(first ? { kind: 'suggestion', id: first.id, inspect: false } : null)
    setSkipped(new Set())
  }

  function reset() {
    generation.current += 1
    onClear()
    setGenerating(false)
    setGenerated(null)
    onBatchCuts?.(null)
    setImported(null)
    setIssue('')
    selectFirst([])
  }

  function load() {
    reset()
    try {
      const imported = readCutSuggestions(JSON.parse(input))
      setImported({ suggestions: imported, basis: { source: 'IMPORTED_PACKET', labelOrigin: 'UNKNOWN', observation: input } })
      selectFirst(imported)
    } catch (error) {
      setIssue(error instanceof SyntaxError ? 'The suggestions are not valid JSON.'
        : error instanceof Error ? error.message : 'Could not load suggestions.')
    }
  }

  function clearFile() {
    setObservationFile(null)
    if (fileInput.current) fileInput.current.value = ''
  }

  function setLabel(key: string, label: ShotLabel | null) {
    if (!pin || !timeline || disabled || historical || persistence.draftLocked) return
    persistence.invalidateLoad()
    reset()
    clearFile()
    setDraft(previous => {
      const current = previous?.scope === draftScope ? previous : null
      const next = new Map(current?.labels ?? emptyLabels)
      const clears = new Set(current?.clearedBeforeLoad ?? emptyClears)
      if (label === null) {
        next.delete(key)
        // Without the saved baseline, absence alone cannot distinguish a clear from no edit.
        if (persistence.version === undefined) clears.add(key)
      } else {
        next.set(key, label)
        clears.delete(key)
      }
      return { scope: draftScope, labels: next, vocabulary, clearedBeforeLoad: clears }
    })
  }

  function switchSelection(next: ReviewSelection) {
    onClear()
    setIssue('')
    setReviewFocus(next)
  }

  function selectSuggestion(id: string) {
    switchSelection(suggestions.some(row => row.id === id) ? { kind: 'suggestion', id, inspect: true } : null)
  }

  function inspectDecision(row: CutDecision) {
    if (row.suggestionId) selectSuggestion(row.suggestionId)
    else switchSelection({ kind: 'decision', key: decisionKey(row) })
  }

  function showSuggestions(base: NonNullable<typeof pin>, snapshot: TimelineProjection, current: ReadonlyMap<string, ShotLabel>,
    labelInput: DecisionLabelInput, inputVocabulary: typeof vocabulary, inputPolicy: TransitionPolicy | undefined) {
    const document = shotLabelsPacket(base, snapshot, current, inputVocabulary)
    const result = generateCutSuggestions(base, snapshot, document, inputPolicy)
    const basis = inputPolicy ? generatedProposalBasis(labelInput, document, inputPolicy) : null
    setGenerated({ timeline: snapshot, result, labelInput, basis })
    onBatchCuts?.(basis ? {
      timeline: snapshot, labelInput, basis, suggestions: result.suggestions.suggestions, decisions: result.report.decisions,
    } : null)
    selectFirst(result.suggestions.suggestions)
  }

  async function readObservations(generateAfter: boolean) {
    if (!pin || !timeline || !observationFile || disabled || persistence.draftLocked) return
    persistence.invalidateLoad()
    reset()
    const visit = generation.current
    setGenerating(true)
    try {
      const raw = await observationFile.text()
      if (visit !== generation.current) return
      const document: unknown = JSON.parse(raw)
      const next = readShotLabels(document, pin, timeline)
      const incoming = readShotVocabulary(document)
      const same = sameVocabulary(incoming, vocabulary)
      persistence.invalidateLoad()
      setDraft({ scope: draftScope, labels: next, vocabulary: incoming, importedAtVersion: persistence.version ?? 0 })
      clearFile()
      if (!same) setPolicy(undefined)
      if (generateAfter) showSuggestions(pin, timeline, next, { kind: 'imported' }, incoming, same ? policy : undefined)
    } catch (error) {
      if (visit !== generation.current) return
      setIssue(error instanceof SyntaxError ? 'The shot labels are not valid JSON.'
        : error instanceof Error ? error.message : 'Could not import shot labels.')
    } finally {
      if (visit === generation.current) setGenerating(false)
    }
  }

  function generate() {
    if (!pin || !timeline || disabled || persistence.draftLocked) return
    if (observationFile) { void readObservations(true); return }
    reset()
    const labelInput: DecisionLabelInput = scopedDraft?.importedAtVersion === (persistence.version ?? 0)
      ? { kind: 'imported' }
      : !hasDraft && persistence.version ? { kind: 'saved', version: persistence.version } : { kind: 'draft' }
    try { showSuggestions(pin, timeline, labels, labelInput, vocabulary, policy) }
    catch (error) { setIssue(error instanceof Error ? error.message : 'Could not generate suggestions.') }
  }

  return <section aria-label="Cut suggestion review">
    <Button type="button" aria-expanded={open} disabled={disabled} onClick={() => {
      if (open) {
        onClear()
        persistence.invalidateLoad()
        generation.current += 1
        setGenerating(false)
        clearFile()
      }
      setOpen(!open)
    }}>{open ? 'Close cut suggestions' : 'Review cut suggestions'}</Button>
    {open && <>
      <p>Vocabulary {vocabulary.id} · version {vocabulary.version}</p>
      {!historical && pin && timeline && <details>
        <summary>Editorial vocabulary and transition rules</summary>
        <label>Vocabulary definition JSON <textarea rows={3} value={vocabularyInput}
          onChange={event => setVocabularyInput(event.target.value)} /></label>
        <Button type="button" disabled={disabled || persistence.draftLocked || labels.size > 0 || !vocabularyInput.trim()}
          onClick={() => {
            reset()
            try {
              const next = vocabularySchema.parse(JSON.parse(vocabularyInput))
              setDraft({ scope: draftScope, labels: emptyLabels, vocabulary: next })
              setPolicy(undefined); setPolicyInput('')
            } catch { setIssue('The vocabulary definition is invalid.') }
          }}>Use vocabulary</Button>
        {labels.size > 0 && <p>Finish the current label draft or import a complete pinned label document to replace its vocabulary.</p>}
        <label>Transition policy JSON <textarea aria-label="Transition policy JSON" rows={3} value={policyInput}
          onChange={event => setPolicyInput(event.target.value)} /></label>
        <Button type="button" disabled={disabled || persistence.draftLocked} onClick={() => {
          reset()
          try { setPolicy(policyInput.trim() ? transitionPolicySchema.parse(JSON.parse(policyInput)) : undefined) }
          catch { setIssue('The transition policy is invalid.') }
        }}>Use transition policy</Button>
        <Button type="button" disabled={disabled || persistence.draftLocked || !policy} onClick={() => {
          reset(); setPolicy(undefined); setPolicyInput('')
        }}>Clear transition policy</Button>
        <p role="status">{policy ? 'Transition policy ' + policy.id + ' · version ' + policy.version : 'No transition policy selected.'}</p>
      </details>}
      <p>Author shot labels or import a {SHOT_LABELS_SCHEMA} file for the current saved revision.</p>
      {pin && timeline && <ShotLabelEditor key={draftScope} pin={pin} timeline={timeline} labels={labels} vocabulary={vocabulary} disabled={disabled} readOnly={historical || persistence.draftLocked}
        onChange={setLabel} onDownload={() => downloadJson('shot-labels.json', shotLabelsPacket(pin, timeline, labels, vocabulary))} />}
      {pin && timeline && <section aria-label="Saved project shot labels">
        <p role="status">{hasDraft ? 'Unsaved shot label changes'
          : persistence.version ? 'Saved shot labels · version ' + persistence.version
            : 'No unsaved shot label changes'}</p>
        <Button type="button" disabled={disabled || generating || persistence.loading || persistence.saving || persistence.retry || persistence.conflict}
          onClick={() => void persistence.load()}>Load saved shot labels</Button>
        {!historical && <Button type="button" disabled={disabled || generating || persistence.loading || persistence.saving
          || (!persistence.retry && (persistence.conflict ? !persistence.ready : !persistence.dirty))} onClick={() => void persistence.save()}>
          {persistence.retry ? 'Retry shot label save' : 'Save shot labels'}
        </Button>}
        <Button type="button" disabled={disabled || persistence.saving || persistence.retry || (!hasDraft && !persistence.conflict)}
          onClick={persistence.discard}>Discard shot label draft</Button>
        {persistence.resolution && <section aria-label="Shot label conflicts">
          {persistence.resolution.conflicts.length === 0
            ? <p>Independent label changes combined. Save to confirm.</p>
            : <p>Choose a value for each conflicting shot. Independent changes are kept.</p>}
          {persistence.resolution.conflicts.map(row => {
            const shot = videoShotClips(timeline).find(clip => clip.key === row.key)
            if (!shot) return null
            const current = persistence.resolution?.choices.get(row.key)
            const locked = disabled || persistence.saving || persistence.retry
            return <fieldset key={row.key}>
              <legend>{shot.trackId} · {shot.clipId}</legend>
              <p>Server value · {row.server ?? 'Unlabeled'}</p>
              <p>Your draft value · {row.local ?? 'Unlabeled'}</p>
              <Button type="button" disabled={locked} aria-pressed={current === 'server'}
                onClick={() => persistence.choose(row.key, 'server')}>Keep server</Button>
              <Button type="button" disabled={locked} aria-pressed={current === 'local'}
                onClick={() => persistence.choose(row.key, 'local')}>Keep my draft</Button>
            </fieldset>
          })}
        </section>}
        {persistence.loading && <p role="status">Loading saved shot labels…</p>}
        {persistence.message && <p role={persistence.message.error ? 'alert' : 'status'}>{persistence.message.text}</p>}
      </section>}
      {!historical && pin && timeline && <ShotLabelReuse key={'reuse:' + draftScope} pin={pin} timeline={timeline}
        labels={labels} vocabulary={vocabulary} saved={persistence.original} version={persistence.version} loadingBase={persistence.loading}
        disabled={disabled || generating || persistence.draftLocked}
        onLoadBase={() => { void persistence.load({ cleared: clearedBeforeLoad }) }}
        onStage={next => {
          persistence.invalidateLoad()
          reset()
          clearFile()
          setDraft({ scope: draftScope, labels: next, vocabulary })
        }} />}
      <div className="ff-nle-clip-controls">
        <label>Shot labels file <input ref={fileInput} type="file" accept=".json,application/json" disabled={disabled || persistence.draftLocked || !pin || !timeline}
          onChange={e => { persistence.invalidateLoad(); reset(); setObservationFile(e.currentTarget.files?.[0] ?? null) }} /></label>
        <Button type="button" disabled={disabled || persistence.draftLocked || generating || !pin || !timeline || !observationFile}
          onClick={() => void readObservations(false)}>Import shot labels</Button>
        <Button type="button" disabled={disabled || persistence.draftLocked || generating || !pin || !timeline}
          onClick={generate}>Generate cut suggestions</Button>
      </div>
      {generating && <p role="status">Reading shot labels…</p>}
      {snapshotRejected ? <div>
        <p role="alert">Saved timeline snapshot failed verification. Reload the saved snapshot before using cut suggestions.</p>
        <Button type="button" disabled={disabled} onClick={onReloadSnapshot}>Reload saved snapshot</Button>
      </div> : !timeline && <p>Load the saved timeline snapshot to generate suggestions.</p>}
      <p>You can also import a {CUT_SUGGESTIONS_SCHEMA} packet. Review and skip choices stay in this editor.</p>
      <label>Cut suggestions JSON <textarea value={input} disabled={disabled} rows={3} onChange={e => setInput(e.target.value)} /></label>
      <Button type="button" disabled={disabled || !input.trim()} onClick={load}>Load suggestions</Button>
      {visibleResult && <section aria-label="Generated cut decisions">
        <h3>Generated cut decisions</h3>
        {!visibleResult.report.policy && <p>No transition policy selected. No transitions were proposed.</p>}
        {visibleResult.report.decisions.length === 0 && <p>No eligible video cuts in the saved revision.</p>}
        <ol className="space-y-2">
          {visibleResult.report.decisions.map(row => <li key={decisionKey(row)} className="ff-nle-cut-detail">
            <p>{row.trackId} · {row.outgoingClipId} → {row.incomingClipId} at {row.cutTime} s</p>
            <p>{row.outcome === 'KEEP_HARD_CUT' ? 'Keep hard cut' : row.outcome === 'KEEP_TRANSITION'
              ? 'Keep saved transition' : row.transition && recipeLabel(row.transition)}</p>
            <p>{row.reason}</p>
            <Button type="button" disabled={disabled} aria-pressed={decisionId === decisionKey(row)}
              aria-label={'Inspect decision · ' + row.trackId + ' · ' + row.outgoingClipId + ' → ' + row.incomingClipId + ' at ' + row.cutTime + ' s'}
              onClick={() => inspectDecision(row)}>Inspect decision</Button>
          </li>)}
        </ol>
        {decision && pin && timeline && visible && <CutDecisionEvidence key={JSON.stringify([draftScope, decisionId])}
          decision={decision} pin={pin} timeline={timeline} labels={visible.labelInput} />}
        <div className="ff-nle-buttons">
          <Button type="button" onClick={() => downloadJson('suggestions.json', visibleResult.suggestions)}>Download suggestion packet</Button>
          <Button type="button" onClick={() => downloadJson('report.json', visibleResult.report)}>Download decision report</Button>
        </div>
      </section>}
      <label>Suggestion <select value={selected?.id ?? ''} disabled={disabled || !suggestions.length}
        onChange={e => selectSuggestion(e.target.value)}>
        <option value="">Choose a suggestion</option>
        {suggestions.map(row => <option key={row.id} value={row.id}>{row.id}{skipped.has(row.id) ? ' · Skipped' : ''}</option>)}
      </select></label>
      {selected && <div aria-label="Selected suggestion">
        <p>Reason · {selected.reason}</p>
        <p>{selected.trackId} · {selected.outgoingClipId} → {selected.incomingClipId} at {selected.cutTime} s</p>
        <p>{recipeLabel(selected.transition)}</p>
        {pinIssue && <p role="status">{pinIssue}</p>}
        {isSkipped && <p role="status">Skipped in this editor.</p>}
        <Button type="button" disabled={disabled || historical || !timeline || isSkipped || !!pinIssue} onClick={() => {
          setIssue('')
          try {
            const basis = visible?.basis ?? imported?.basis
            if (!basis) throw new Error('The reviewed proposal basis is unavailable.')
            onLocate(selected, basis)
          }
          catch (error) { setIssue(error instanceof Error ? error.message : 'Cut unavailable.') }
        }}>Locate cut</Button>
        <Button type="button" disabled={disabled} onClick={() => {
          onClear(); setIssue('')
          setSkipped(previous => {
            const next = new Set(previous)
            if (next.has(selected.id)) next.delete(selected.id)
            else next.add(selected.id)
            return next
          })
        }}>{isSkipped ? 'Review skipped suggestion' : 'Skip suggestion'}</Button>
      </div>}
      {issue && <p role="alert">{issue}</p>}
    </>}
  </section>
}
