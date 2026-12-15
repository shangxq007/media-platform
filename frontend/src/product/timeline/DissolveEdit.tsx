import { useLayoutEffect, useState } from 'react'
import chapterEntryTemplate from '../../../scripts/chapter-entry.template.json'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import { Button } from '../../components/design-system'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { cutTrackLabel, sharedTransitionCuts, type ProjectedTrack, type ProjectedTransition, type SharedTransitionCut } from './timeline-projection'
import type { VideoTransitionDefinition } from '../../api/app/operation.gateway'
import { controlId, describeIncomingHandle, isPush, isWipe, planCatalogTransition, savedVideoDefinition, transitionValueLabel } from './transition-catalog-edit'
import { add, formatRational as exact, parseRational, rational } from './trim'
import type { TransitionDurationEdit } from './TransitionDurationHandle'
import type { LocatedCutSuggestion } from './cut-suggestions'
import { readCutRoleBinding } from './template-cut-binding'
import { bindTransitionCut, deleteSavedTransition, planVideoTransitionBatch, recipeFromSaved, savedVideoTransitionAt } from './transition-paste-plan'

export interface TransitionCutSelection {
  inspectorId: string
  cuts: readonly SharedTransitionCut[]
  selected: string
  locked: boolean
  select: (key: string) => void
}

export interface CopiedVideoTransition {
  readonly sourceCut: string
  readonly transition: ProjectedTransition
}

interface TransitionClipboard {
  copied: CopiedVideoTransition | null
  copy: (value: CopiedVideoTransition) => void
  onPasteAccepted: ConfirmedEditProps['onAccepted']
}

const emptyCatalog: readonly VideoTransitionDefinition[] = []
const label = (key: string) => transitionValueLabel[key] ?? key

function copiedSettings(saved: ProjectedTransition, definitions: readonly VideoTransitionDefinition[]): string {
  const direction = saved.pushDirection ?? saved.wipeDirection
  return [savedVideoDefinition(definitions, saved)?.transition.label ?? saved.definitionId ?? 'Saved transition',
    direction && label(direction),
    saved.wipeCurve && label(saved.wipeCurve), exact(saved.duration) + ' s'].filter(Boolean).join(' · ')
}

function videoDestinationLabel(cut: SharedTransitionCut, saved: ProjectedTransition | undefined) {
  return (saved ? 'Replace transition' : 'Create transition') + ' · ' + cutTrackLabel(cut)
    + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time) + ' s'
}

function videoRemovalLabel(cut: SharedTransitionCut, saved: ProjectedTransition, catalog: readonly VideoTransitionDefinition[]) {
  return cutTrackLabel(cut) + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time)
    + ' s · ' + savedVideoDefinition(catalog, saved)?.transition.label + ' · ' + saved.transitionId
}

export function DissolveEdit({ tracks, transitions, catalog = emptyCatalog, catalogFailed, reloadCatalog, editingFps = 24, onPreview, cutSelection, durationEdit, clipboard, onBatchRemoveAccepted, onTemplateAccepted, suggestion, onSuggestionAccepted, audio = false, ...props }: ConfirmedEditProps & {
  audio?: boolean
  catalog?: readonly VideoTransitionDefinition[]
  catalogFailed?: boolean
  reloadCatalog?: () => void
  editingFps?: number
  tracks: readonly ProjectedTrack[]
  cutSelection?: TransitionCutSelection
  clipboard?: TransitionClipboard
  onBatchRemoveAccepted?: ConfirmedEditProps['onAccepted']
  onTemplateAccepted?: ConfirmedEditProps['onAccepted']
  suggestion?: LocatedCutSuggestion
  onSuggestionAccepted?: ConfirmedEditProps['onAccepted']
  durationEdit?: TransitionDurationEdit
  transitions: readonly ProjectedTransition[]
  onPreview: (batch: SemanticBatch | null) => void
}) {
  const cuts = cutSelection?.cuts ?? sharedTransitionCuts(tracks, audio ? 'AUDIO' : 'VIDEO')
  const [localSelection, selectLocal] = useState('')
  const selection = cutSelection?.selected ?? localSelection
  const cut = cuts.find(c => c.key === selection)
  const saved = cut && transitions.find(t => t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId && t.outgoingHandle && Boolean(t.audioCrossfade) === audio)
  const scope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, selection, cut && exact(cut.time), saved?.transitionId])
  const [chapterScope, setChapterScope] = useState<string | null>(null)
  const [choice, setChoice] = useState<{ scope: string; definitionId: string } | null>(null)
  const [paste, setPaste] = useState<{ scope: string; recipe: CopiedVideoTransition } | null>(null)
  const clipboardSource = clipboard?.copied
  const pasteScope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, clipboardSource?.sourceCut])
  const removalScope = JSON.stringify([props.head?.revisionId, props.head?.contentHash])
  const [batchSelection, setBatchSelection] = useState<{ kind: 'paste' | 'remove'; scope: string; keys: string[] } | null>(null)
  const pasteBatch = !!clipboardSource && batchSelection?.kind === 'paste' && batchSelection.scope === pasteScope
  const removeBatch = !!onBatchRemoveAccepted && batchSelection?.kind === 'remove' && batchSelection.scope === removalScope
  const batchMode = pasteBatch || removeBatch
  const batchKeys = batchMode ? batchSelection.keys : []
  const removable = onBatchRemoveAccepted ? tracks.filter(t => t.type === 'VIDEO').flatMap(track => {
    const clips = new Map(track.clips.map(clip => [clip.clipId, clip]))
    return transitions.flatMap(saved => {
      if (saved.audioCrossfade || !recipeFromSaved(saved)) return []
      const left = clips.get(saved.outgoingClipId)
      const right = clips.get(saved.incomingClipId)
      if (!left || !right) return []
      const cut: SharedTransitionCut = { left, right, trackId: track.trackId, trackName: track.name,
        time: right.start, key: JSON.stringify([track.trackId, left.clipId, right.clipId]) }
      return [{ cut, saved }]
    })
  }) : []
  const destinations = pasteBatch ? cuts.filter(cut => cut.key !== clipboardSource.sourceCut)
    .map(cut => ({ cut, saved: savedVideoTransitionAt(transitions, cut) })) : []
  const selectedDestinations = destinations.filter(({ cut }) => batchKeys.includes(cut.key))
  const selectedRemovals = removeBatch ? removable.filter(({ saved }) => batchKeys.includes(saved.transitionId)) : []
  const toggleBatchCut = (key: string, checked: boolean) => {
    setBatchSelection(previous => {
      if (!previous || previous.scope !== (previous.kind === 'paste' ? pasteScope : removalScope)) return previous
      const keys = new Set(previous.keys)
      if (checked) keys.add(key)
      else keys.delete(key)
      return { ...previous, keys: [...keys] }
    })
  }
  const dragged = durationEdit?.transitionId === saved?.transitionId ? durationEdit?.draftDuration : null
  const savedDefinition = saved && savedVideoDefinition(catalog, saved)
  const chapter = !dragged && onTemplateAccepted && cut && props.head && props.tenant && chapterScope === scope
    ? readCutRoleBinding(chapterEntryTemplate, {
      tenantId: props.tenant, projectId: props.head.projectId,
      baseRevisionId: props.head.revisionId, baseContentHash: props.head.contentHash,
      bindings: [{ role: chapterEntryTemplate.role, projectId: props.head.projectId, ...bindTransitionCut(cut) }],
    }) : null
  const suggested = suggestion?.cutKey === cut?.key && suggestion && onSuggestionAccepted && !dragged ? suggestion : null
  const boundRecipe = suggested?.claim ?? chapter
  const recipeSettings = boundRecipe && [
    catalog.find(row => row.definitionId === boundRecipe.recipe.definitionId)?.transition.label ?? boundRecipe.recipe.definitionId,
    'direction' in boundRecipe.recipe && boundRecipe.recipe.direction,
    'curve' in boundRecipe.recipe && boundRecipe.recipe.curve,
    boundRecipe.recipe.duration + ' s',
  ].filter(Boolean).join(' · ')
  const pasted = !dragged && paste?.scope === scope ? paste.recipe.transition : undefined
  const canCopy = !!(clipboard && cut && saved && recipeFromSaved(saved))
  const clipboardRecipe = clipboardSource && recipeFromSaved(clipboardSource.transition)
  const canPaste = !!(cut && clipboardSource && clipboardSource.sourceCut !== cut.key
    && clipboardRecipe)
  const selected = !dragged && choice?.scope === scope
    ? catalog.find(row => row.definitionId === choice.definitionId)
    : saved ? savedDefinition : catalog[0]
  const editing = saved && (audio || selected === savedDefinition) ? saved : undefined
  const push = isPush(selected)
  const wipe = isWipe(selected)
  const [input, setInput] = useState<{ scope: string; duration: string; remove: boolean; direction?: string; curve?: string } | null>(null)
  useLayoutEffect(() => { if (dragged) { setInput(null); setChoice(null); setPaste(null); setBatchSelection(null); setChapterScope(null) } }, [dragged])
  const discardDrag = dragged ? () => durationEdit?.propose(null) : undefined
  const manual = (value: NonNullable<typeof input>) => { discardDrag?.(); setInput(value) }
  const activeInput = !dragged && input?.scope === scope ? input : null
  const selectedContract = selected?.transition
  const value = dragged ? exact(dragged) : activeInput?.duration ?? (saved ? exact(saved.duration) : selectedContract?.defaults.duration ?? '1/1')
  const direction = activeInput?.direction ?? editing?.pushDirection ?? editing?.wipeDirection
    ?? selectedContract?.defaults.direction ?? selectedContract?.fixedParameters.direction
  const curve = activeInput?.curve ?? editing?.wipeCurve ?? selectedContract?.defaults.curve ?? selectedContract?.fixedParameters.curve
  // Preserve the existing curve shortcut on directional wipes. Selecting a different curve
  // is an explicit replacement with the registered easing definition, not an incompatible update.
  const easing = wipe && direction && selectedContract?.fixedParameters.curve
    && selectedContract.create.parameters.direction
    ? catalog.find(row => isWipe(row) && row.transition.create.parameters.curve?.allowedValues?.length
      && row.transition.create.parameters.direction?.allowedValues?.includes(direction))
    : undefined
  const destination = easing && curve !== selectedContract?.fixedParameters.curve ? easing : selected
  const replacing = !audio && !!savedDefinition && !!destination && destination !== savedDefinition
  const removing = !!editing && !replacing && !!activeInput?.remove
  const duration = removing && saved ? saved.duration : parseRational(value)
  const frames = duration && duration.numerator * BigInt(editingFps) % duration.denominator === 0n
    ? String(duration.numerator * BigInt(editingFps) / duration.denominator) : ''
  const setDuration = (duration: string) => manual({ scope, duration, remove: false, direction, curve })
  const setParameter = (key: 'direction' | 'curve', next: string) =>
    manual({ scope, duration: value, remove: false, direction, curve, [key]: next })
  const audioTarget = audio && cut ? JSON.stringify([props.tenant, props.head?.projectId, selection,
    ...[cut.left, cut.right].map(c => [c.trackId, c.clipId, c.artifactId, c.contentDigest, c.mediaStreamId]),
    saved?.transitionId]) : null
  const [rejected, reject] = useState<{ target: string; duration: string; remove: boolean; revision: string }>()
  const recovery = rejected && rejected.target === audioTarget ? rejected : null
  const actualSettings = cut && destination && (!saved || savedDefinition) && duration && duration.numerator > 0n
  return <ConfirmedClipEdit {...props} confirmLabel={suggested ? 'Accept cut suggestion' : undefined}
    edit={suggested ? 'cut suggestion' : chapter ? 'chapter-entry transition' : removeBatch ? 'transition removal' : pasteBatch ? 'transition batch' : pasted ? 'pasted transition' : replacing ? 'transition replacement' : audio ? 'audio crossfade' : push ? 'push' : wipe ? 'wipe' : 'dissolve'} onPreview={onPreview}
    onConflict={audio ? () => {
      if (audioTarget && props.head) reject({ target: audioTarget, revision: props.head.revisionId, duration: value, remove: removing })
    } : undefined}
    previewDisabled={!!recovery && recovery.revision === props.head?.revisionId}
    onAccepted={audio ? (...args) => { reject(undefined); props.onAccepted(...args) } : suggested && onSuggestionAccepted ? onSuggestionAccepted : chapter && onTemplateAccepted ? onTemplateAccepted : removeBatch ? onBatchRemoveAccepted : (pasted || pasteBatch) && clipboard ? clipboard.onPasteAccepted : props.onAccepted}
    onDiscardDraft={boundRecipe || batchMode ? undefined : pasted ? () => setPaste(null) : discardDrag}
    inputIdentity={JSON.stringify([scope, saved?.transitionId, value, removing, destination?.definitionId, destination?.format, direction, curve, Boolean(dragged), pasted?.transitionId, pasted?.definitionId, batchMode,
      pasteBatch ? pasteScope : null, selectedDestinations.map(({ cut, saved }) => [cut.key, saved?.transitionId]),
      removeBatch ? removalScope : null, selectedRemovals.map(({ cut, saved }) => [cut.key, saved.transitionId]), chapter, suggested])}
    draft={boundRecipe && cut ? () => {
      const steps = planVideoTransitionBatch(tracks, transitions, boundRecipe.recipe, [boundRecipe.resolvedRole], () => crypto.randomUUID())
      return { steps,
        proposalBasis: suggested ? steps.map((_, stepIndex) => ({ ...suggested.basis, stepIndex })) : undefined,
      ranges: [
        (suggested ? 'Suggestion ' : 'Role ') + boundRecipe.resolvedRole.role + ' · ' + videoDestinationLabel(cut, saved),
        ...(suggested ? ['Reason · ' + suggested.suggestion.reason] : []),
        recipeSettings ?? '',
      ],
      }
    } : removeBatch ? selectedRemovals.length > 0 ? () => {
      const [first, ...rest] = selectedRemovals.map(({ saved }) => deleteSavedTransition(saved))
      return { steps: [first, ...rest], ranges: selectedRemovals.map(({ cut, saved }) => 'Remove · ' + videoRemovalLabel(cut, saved, catalog)) }
    } : null : pasteBatch ? selectedDestinations.length > 0 && clipboardRecipe ? () => ({
      steps: planVideoTransitionBatch(tracks, transitions, clipboardRecipe,
        selectedDestinations.map(({ cut }) => bindTransitionCut(cut)), () => crypto.randomUUID()),
      ranges: selectedDestinations.map(({ cut, saved }) => videoDestinationLabel(cut, saved)),
    }) : null : cut && pasted ? () => {
      const ranges = [
        cutTrackLabel(cut) + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time) + ' s',
        (saved ? 'Replace with ' : 'Create ') + copiedSettings(pasted, catalog),
      ]
      return { steps: planVideoTransitionBatch(tracks, transitions, recipeFromSaved(pasted)!,
        [bindTransitionCut(cut)], () => crypto.randomUUID()), ranges }
    } : cut && duration && duration.numerator > 0n && (audio || actualSettings) ? () => {
      const timing = exact(duration)
      const ranges = [cut.left.clipId + ' → ' + cut.right.clipId + ' · cut ' + exact(cut.time) + ' s',
        (removing ? 'Remove ' : '') + ((push || wipe) ? destination?.transition.label : 'Blend') + ' [' + exact(cut.time)
          + ', ' + exact(add(cut.time, duration)) + ') s · duration ' + timing + ' s'
          + (direction ? ' · ' + label(direction) : '') + ((push || wipe) && curve ? ' · ' + label(curve) : ''),
        ...(!audio ? ['Availability · Validated by Preview for this cut and revision.'] : [])]
      if (!audio && destination) return {
        steps: planCatalogTransition(destination, cut, { duration: timing, direction, curve },
          saved && savedDefinition ? { saved, definition: savedDefinition } : undefined, removing, () => crypto.randomUUID()),
        ranges,
      }
      const id = saved?.transitionId ?? crypto.randomUUID()
      const step: SemanticStep = removing && saved ? deleteSavedTransition(saved)
        : saved ? { definitionId: 'timeline.transition.audio-crossfade.update', target: { transitionId: id }, parameters: { duration: timing } }
        : { definitionId: 'timeline.transition.audio-crossfade.create', target: { clipId: cut.left.clipId },
          parameters: { transitionId: id, incomingClipId: cut.right.clipId, duration: timing } }
      return { step, ranges }
    } : null}>
    {recovery && recovery.revision !== props.head?.revisionId && <div role="status">
      Crossfade draft conflicted. Check the current cut and preview again.
      <Button type="button" onClick={() => {
        manual({ scope, duration: recovery.duration, remove: recovery.remove })
        reject(undefined)
      }}>Restore crossfade draft</Button>
      <Button type="button" onClick={() => reject(undefined)}>Discard crossfade draft</Button>
    </div>}
    <label>{audio ? 'Shared audio cut' : 'Shared video cut'} <select aria-label={audio ? 'Shared audio cut' : 'Shared video cut'}
      value={cut?.key ?? ''} disabled={cutSelection?.locked}
      onChange={e => {
        if (cutSelection) cutSelection.select(e.target.value)
        else { selectLocal(e.target.value); setInput(null); setChoice(null) }
      }}>
      <option value="">Choose a cut</option>{cuts.map(c => <option key={c.key} value={c.key}>
        {cutTrackLabel(c)} · {c.left.clipId} → {c.right.clipId} at {exact(c.time)} s</option>)}
    </select></label>
    {!audio && cut && <p role="status" className="ff-nle-cut-detail">
      {cutTrackLabel(cut)} · {cut.left.clipId} → {cut.right.clipId} at {exact(cut.time)} s
      {saved ? ` · ${savedVideoDefinition(catalog, saved)?.transition.label ?? 'Saved transition'}` : ' · Hard cut'}
    </p>}
    {audio && cut && (cut.left.audioFades?.fadeOut.numerator || cut.right.audioFades?.fadeIn.numerator)
      ? <p role="status">Remove the outgoing fade-out or incoming fade-in before using an audio crossfade.</p> : null}
    {onTemplateAccepted && cut && props.head && props.tenant && !boundRecipe && !batchMode && !pasted &&
      <Button type="button" onClick={() => { discardDrag?.(); setChapterScope(scope) }}>
        Bind selected cut to {chapterEntryTemplate.role}
      </Button>}
    {suggested && cut && <div role="group" aria-label="Located cut suggestion">
      <p>Suggestion · {suggested.suggestion.id}</p>
      <p>Reason · {suggested.suggestion.reason}</p>
      <p>{videoDestinationLabel(cut, saved)}</p>
      <p>{recipeSettings}</p>
    </div>}
    {!suggested && chapter && cut && <div role="group" aria-label="Chapter-entry role binding">
      <p>Role · {chapter.resolvedRole.role}</p>
      <p>{videoDestinationLabel(cut, saved)}</p>
      <p>{recipeSettings}</p>
      <Button type="button" onClick={() => setChapterScope(null)}>Clear role binding</Button>
    </div>}
    {!boundRecipe && clipboardSource && <p role="status">Copied transition · {copiedSettings(clipboardSource.transition, catalog)}</p>}
    {!boundRecipe && !batchMode && canCopy && cut && saved && <Button type="button" onClick={() => clipboard?.copy({ sourceCut: cut.key, transition: saved })}>Copy saved transition</Button>}
    {!boundRecipe && !batchMode && canPaste && clipboardSource && !pasted && <Button type="button" onClick={() => {
      discardDrag?.(); setPaste({ scope, recipe: clipboardSource })
    }}>Paste copied transition</Button>}
    {!boundRecipe && !batchMode && clipboardSource && !pasted && cuts.some(c => c.key !== clipboardSource.sourceCut) && <Button type="button" onClick={() => {
      discardDrag?.(); setBatchSelection({ kind: 'paste', scope: pasteScope, keys: [] })
    }}>Batch paste copied transition</Button>}
    {!boundRecipe && !batchMode && !pasted && removable.length > 0 && <Button type="button" onClick={() => {
      discardDrag?.(); setBatchSelection({ kind: 'remove', scope: removalScope, keys: [] })
    }}>Batch remove saved transitions</Button>}
    {!boundRecipe && removeBatch && <div role="group" aria-label="Saved video transitions to remove">
      <p role="status">{selectedRemovals.length} transition(s) selected for removal.</p>
      <ul>{removable.map(({ cut, saved }) => <li key={saved.transitionId}>
        <label><input type="checkbox" checked={batchKeys.includes(saved.transitionId)}
          onChange={event => toggleBatchCut(saved.transitionId, event.currentTarget.checked)} />
          {videoRemovalLabel(cut, saved, catalog)}</label>
      </li>)}</ul>
      <Button type="button" onClick={() => setBatchSelection(null)}>Exit batch removal</Button>
    </div>}
    {!boundRecipe && pasteBatch && <div role="group" aria-label="Transition batch destinations">
      <p role="status">{selectedDestinations.length} destination(s) selected. The source cut is excluded.</p>
      <ul>
        {destinations.map(({ cut, saved }) => <li key={cut.key}>
          <label><input type="checkbox" checked={batchKeys.includes(cut.key)}
            onChange={event => toggleBatchCut(cut.key, event.currentTarget.checked)} />{videoDestinationLabel(cut, saved)}</label>
        </li>)}
      </ul>
      <Button type="button" onClick={() => setBatchSelection(null)}>Exit batch paste</Button>
    </div>}
    {!boundRecipe && !batchMode && pasted && <div>
      <p>{saved ? 'Replace the selected transition' : 'Create a transition at the selected cut'} · {copiedSettings(pasted, catalog)}. The timeline is unchanged until confirmation.</p>
      <Button type="button" onClick={() => setPaste(null)}>Discard copied settings</Button>
    </div>}
    {!boundRecipe && !batchMode && !pasted && <>
    {!audio && cut && <>
      {catalogFailed ? <p role="alert">Transition catalog unavailable. <Button type="button" onClick={reloadCatalog}>Reload transition catalog</Button></p>
        : !catalog.length ? <p role="status">Loading transition catalog…</p>
        : <label>Video transition <select aria-label="Video transition" value={selected ? controlId(selected.definitionId) : ''}
          disabled={removing || (!!saved && !savedDefinition)} onChange={e => {
            const next = catalog.find(row => controlId(row.definitionId) === e.target.value)
            if (next) { discardDrag?.(); setChoice({ scope, definitionId: next.definitionId }); setInput(null) }
          }}>
          {!selected && <option value="">Saved definition unavailable</option>}
          {catalog.map(row => <option key={row.definitionId} value={controlId(row.definitionId)}>{row.transition.label}</option>)}
        </select></label>}
      {saved && <p>Saved definition · {saved.definitionId} v{saved.definitionVersion} · {exact(saved.duration)} s</p>}
      {replacing && <p>Replace with {destination?.transition.label}. The saved transition is unchanged until confirmation.</p>}
      {selectedContract?.create.parameters.direction && <label>{push ? 'Push direction' : 'Wipe direction'}
        <select aria-label={push ? 'Push direction' : 'Wipe direction'} value={direction} disabled={removing}
          style={{ colorScheme: 'dark' }} onChange={e => setParameter('direction', e.target.value)}>
          {selectedContract.create.parameters.direction.allowedValues?.map(key => <option key={key} value={key}>{label(key)}</option>)}
        </select></label>}
      {(selectedContract?.create.parameters.curve ?? easing?.transition.create.parameters.curve)?.allowedValues && <label>{push ? 'Push curve' : 'Wipe curve'}
        <select aria-label={push ? 'Push curve' : 'Wipe curve'} value={curve} disabled={removing}
          style={{ colorScheme: 'dark' }} onChange={e => setParameter('curve', e.target.value)}>
          {(selectedContract?.create.parameters.curve ?? easing?.transition.create.parameters.curve)?.allowedValues?.map(
            key => <option key={key} value={key}>{label(key)}</option>)}
        </select></label>}
    </>}
    {cut && (audio || selected) && <label>{audio ? 'Crossfade duration (seconds)' : push ? 'Push duration (seconds)' : wipe ? 'Wipe duration (seconds)' : 'Dissolve duration (seconds)'} <input value={value} disabled={removing}
      onChange={e => setDuration(e.target.value)} /></label>}
    {!audio && cut && selected && <label>Transition duration (editing frames) <input
      aria-label="Transition duration (editing frames)" inputMode="numeric" value={frames} disabled={removing} aria-describedby="cut-editing-frame-rate"
      onChange={e => setDuration(/^\d+$/.test(e.target.value) ? exact(rational(BigInt(e.target.value), BigInt(editingFps))) : '')} />
      <small id="cut-editing-frame-rate">At {editingFps} fps. Use seconds to keep a fractional frame exact.</small>
    </label>}
    {editing && !replacing && <label><input type="checkbox" checked={removing}
      onChange={e => manual({ scope, duration: value, remove: e.target.checked, direction, curve })} />{audio ? 'Remove saved crossfade' : push ? 'Remove saved push' : wipe ? 'Remove saved wipe' : 'Remove saved dissolve'}</label>}
    {!audio && cut && destination && <section aria-label="Transition catalog for selected cut">
      <p>Proposed definition · {destination.transition.label} · {destination.definitionId} v{destination.format}</p>
      {!removing && duration && duration.numerator > 0n && <p>Cut availability · {describeIncomingHandle(cut, duration)}. Preview verifies the outgoing source handle and final availability.</p>}
      <details>
        <summary>Transition catalog · {catalog.length} registered video types</summary>
        <ul>{catalog.map(row => <li key={row.definitionId}>
          <strong>{row.transition.label}</strong> · <code>{row.definitionId} v{row.format}</code>
          <ul>{Object.entries(row.transition.create.parameters).filter(([name]) => name !== 'transitionId' && name !== 'incomingClipId').map(([name, field]) =>
            <li key={name}>{name}{field.allowedValues?.length ? ' · ' + field.allowedValues.map(label).join(' / ') : ''}
              {row.transition.defaults[name] && ' · default ' + label(row.transition.defaults[name])}</li>)}
            {Object.entries(row.transition.fixedParameters).map(([name, fixed]) => <li key={name}>{name} · fixed {label(fixed)}</li>)}
          </ul>
        </li>)}</ul>
        <ul>{destination.transition.constraints.map(text => <li key={text}>{text}</li>)}</ul>
      </details>
    </section>}
    </>}
  </ConfirmedClipEdit>
}
