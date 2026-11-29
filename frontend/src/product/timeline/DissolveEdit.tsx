import { useLayoutEffect, useState } from 'react'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import { Button } from '../../components/design-system'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { cutTrackLabel, sharedTransitionCuts, isVerticalPushDirection, isVerticalWipeDirection, type ProjectedTrack, type ProjectedTransition, type WipeDirection, type PushDirection, type SharedTransitionCut, type WipeCurve } from './timeline-projection'
import { add, compare, formatRational as exact, parseRational } from './trim'
import type { TransitionDurationEdit } from './TransitionDurationHandle'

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

const transitionNames: Readonly<Record<string, string>> = {
  'video.cross-dissolve': 'Cross-dissolve',
  'video.wipe-left-to-right': 'Left-to-right wipe',
  'video.horizontal-wipe': 'Horizontal wipe',
  'video.vertical-wipe': 'Vertical wipe',
  'video.wipe-easing': 'Wipe with easing',
  'video.horizontal-push': 'Horizontal push',
  'video.vertical-push': 'Vertical push',
}

const videoKinds = {
  dissolve: 'Cross-dissolve', wipe: 'Horizontal wipe', 'vertical-wipe': 'Vertical wipe',
  push: 'Horizontal push', 'vertical-push': 'Vertical push',
} as const
type VideoKind = keyof typeof videoKinds

function deleteSavedTransition(saved: ProjectedTransition): SemanticStep {
  const target = { transitionId: saved.transitionId }
  if (saved.audioCrossfade) return { definitionId: 'timeline.transition.audio-crossfade.delete', target }
  switch (saved.definitionId) {
    case 'video.wipe-left-to-right': return { definitionId: 'timeline.transition.wipe-left-to-right.delete', target }
    case 'video.horizontal-wipe': return { definitionId: 'timeline.transition.horizontal-wipe.delete', target }
    case 'video.vertical-wipe': return { definitionId: 'timeline.transition.vertical-wipe.delete', target }
    case 'video.wipe-easing': return { definitionId: 'timeline.transition.wipe-easing.delete', target }
    case 'video.horizontal-push': return { definitionId: 'timeline.transition.horizontal-push.delete', target }
    case 'video.vertical-push': return { definitionId: 'timeline.transition.vertical-push.delete', target }
    default: return { definitionId: 'timeline.transition.cross-dissolve.delete', target }
  }
}

const directionLabels: Record<WipeDirection, string> = {
  LEFT_TO_RIGHT: 'Left to right',
  RIGHT_TO_LEFT: 'Right to left',
  TOP_TO_BOTTOM: 'Top to bottom',
  BOTTOM_TO_TOP: 'Bottom to top',
}
const directionSummary: Record<WipeDirection, string> = {
  LEFT_TO_RIGHT: 'Left-to-right wipe', RIGHT_TO_LEFT: 'Right-to-left wipe',
  TOP_TO_BOTTOM: 'Top-to-bottom wipe', BOTTOM_TO_TOP: 'Bottom-to-top wipe',
}
const pushLabels: Record<PushDirection, string> = { LEFT: 'Push left', RIGHT: 'Push right', UP: 'Push up', DOWN: 'Push down' }

// Keep the saved definition, even for legacy linear wipes and for easing wipes
// whose saved curve is LINEAR. The new participants come only from the selected cut.
function createCopiedTransition(saved: ProjectedTransition, cut: SharedTransitionCut, transitionId: string): SemanticStep | null {
  const target = { clipId: cut.left.clipId }
  const timing = { transitionId, incomingClipId: cut.right.clipId, duration: exact(saved.duration) }
  const wipe = saved.wipeDirection
  const push = saved.pushDirection
  const curve = saved.wipeCurve
  switch (saved.definitionId) {
    case 'video.cross-dissolve':
      return { definitionId: 'timeline.transition.cross-dissolve.create', target, parameters: timing }
    case 'video.wipe-left-to-right':
      return { definitionId: 'timeline.transition.wipe-left-to-right.create', target, parameters: timing }
    case 'video.horizontal-wipe':
      return wipe === 'LEFT_TO_RIGHT' || wipe === 'RIGHT_TO_LEFT'
        ? { definitionId: 'timeline.transition.horizontal-wipe.create', target, parameters: { ...timing, direction: wipe } } : null
    case 'video.vertical-wipe':
      return isVerticalWipeDirection(wipe)
        ? { definitionId: 'timeline.transition.vertical-wipe.create', target, parameters: { ...timing, direction: wipe } } : null
    case 'video.wipe-easing':
      return wipe && curve
        ? { definitionId: 'timeline.transition.wipe-easing.create', target, parameters: { ...timing, direction: wipe, curve } } : null
    case 'video.horizontal-push':
      return (push === 'LEFT' || push === 'RIGHT') && curve
        ? { definitionId: 'timeline.transition.horizontal-push.create', target, parameters: { ...timing, direction: push, curve } } : null
    case 'video.vertical-push':
      return isVerticalPushDirection(push) && curve
        ? { definitionId: 'timeline.transition.vertical-push.create', target, parameters: { ...timing, direction: push, curve } } : null
    default: return null
  }
}

function copiedSettings(saved: ProjectedTransition): string {
  const name = transitionNames[saved.definitionId ?? ''] ?? 'Saved transition'
  return [name, saved.pushDirection && pushLabels[saved.pushDirection],
    saved.wipeDirection && directionLabels[saved.wipeDirection],
    saved.wipeCurve && (saved.wipeCurve === 'SMOOTHSTEP' ? 'Ease in/out' : 'Linear'),
    exact(saved.duration) + ' s'].filter(Boolean).join(' · ')
}

function videoDestinationLabel(cut: SharedTransitionCut, saved: ProjectedTransition | undefined) {
  return (saved ? 'Replace transition' : 'Create transition') + ' · ' + cutTrackLabel(cut)
    + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time) + ' s'
}

function savedVideoTransitionAt(transitions: readonly ProjectedTransition[], cut: SharedTransitionCut) {
  return transitions.find(t => t.outgoingHandle && !t.audioCrossfade
    && t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId)
}

function videoRemovalLabel(cut: SharedTransitionCut, saved: ProjectedTransition) {
  return cutTrackLabel(cut) + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time)
    + ' s · ' + transitionNames[saved.definitionId ?? ''] + ' · ' + saved.transitionId
}

export function DissolveEdit({ tracks, transitions, onPreview, cutSelection, durationEdit, clipboard, onBatchRemoveAccepted, audio = false, ...props }: ConfirmedEditProps & {
  audio?: boolean
  tracks: readonly ProjectedTrack[]
  cutSelection?: TransitionCutSelection
  clipboard?: TransitionClipboard
  onBatchRemoveAccepted?: ConfirmedEditProps['onAccepted']
  durationEdit?: TransitionDurationEdit
  transitions: readonly ProjectedTransition[]
  onPreview: (batch: SemanticBatch | null) => void
}) {
  const cuts = cutSelection?.cuts ?? sharedTransitionCuts(tracks, audio ? 'AUDIO' : 'VIDEO')
  const [localSelection, selectLocal] = useState('')
  const selection = cutSelection?.selected ?? localSelection
  const cut = cuts.find(c => c.key === selection)
  const saved = cut && transitions.find(t => t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId && t.outgoingHandle && Boolean(t.audioCrossfade) === audio)
  const scope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, selection, saved?.transitionId])
  const [choice, setChoice] = useState<{ scope: string; kind: VideoKind } | null>(null)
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
      if (saved.audioCrossfade || !Object.prototype.hasOwnProperty.call(transitionNames, saved.definitionId ?? '')) return []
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
  const savedKind: VideoKind = isVerticalPushDirection(saved?.pushDirection) ? 'vertical-push' : saved?.pushDirection ? 'push'
    : isVerticalWipeDirection(saved?.wipeDirection) ? 'vertical-wipe' : saved?.wipeDirection ? 'wipe' : 'dissolve'
  const pasted = !dragged && paste?.scope === scope ? paste.recipe.transition : undefined
  const canCopy = !!(clipboard && cut && saved && createCopiedTransition(saved, cut, saved.transitionId))
  const canPaste = !!(cut && clipboardSource && clipboardSource.sourceCut !== cut.key
    && createCopiedTransition(clipboardSource.transition, cut, clipboardSource.transition.transitionId))
  const editKind = !dragged && choice?.scope === scope ? choice.kind : savedKind
  const replacing = !audio && !!saved && editKind !== savedKind
  const editing = replacing ? undefined : saved
  const vertical = !audio && editKind === 'vertical-wipe'
  const verticalPush = !audio && editKind === 'vertical-push'
  const push = !audio && (editKind === 'push' || verticalPush)
  const wipe = !audio && (editKind === 'wipe' || vertical)
  const [input, setInput] = useState<{scope: string; duration: string; remove: boolean; direction: WipeDirection; pushDirection: PushDirection; curve: WipeCurve} | null>(null)
  useLayoutEffect(() => { if (dragged) { setInput(null); setChoice(null); setPaste(null); setBatchSelection(null) } }, [dragged])
  const discardDrag = dragged ? () => durationEdit?.propose(null) : undefined
  const manual = (value: NonNullable<typeof input>) => { discardDrag?.(); setInput(value) }
  const value = dragged ? exact(dragged) : input?.scope === scope ? input.duration : saved ? exact(saved.duration) : '1/1'
  const direction = input?.scope === scope ? input.direction : editing?.wipeDirection ?? (vertical ? 'TOP_TO_BOTTOM' : 'LEFT_TO_RIGHT')
  const pushDirection = input?.scope === scope ? input.pushDirection : editing?.pushDirection ?? (verticalPush ? 'UP' : 'LEFT')
  const curve = input?.scope === scope ? input.curve : editing?.wipeCurve ?? 'LINEAR'
  const easing = wipe && (curve !== 'LINEAR' || editing?.wipeCurve !== undefined)
  const remove = !!editing && input?.scope === scope && input.remove
  const duration = remove && saved ? saved.duration : parseRational(value)
  return <ConfirmedClipEdit {...props} edit={removeBatch ? 'transition removal' : pasteBatch ? 'transition batch' : pasted ? 'pasted transition' : replacing ? 'transition replacement' : audio ? 'audio crossfade' : push ? 'push' : wipe ? 'wipe' : 'dissolve'} onPreview={onPreview}
    onAccepted={removeBatch ? onBatchRemoveAccepted : (pasted || pasteBatch) && clipboard ? clipboard.onPasteAccepted : props.onAccepted}
    onDiscardDraft={batchMode ? undefined : pasted ? () => setPaste(null) : discardDrag}
    inputIdentity={JSON.stringify([scope, saved?.transitionId, value, remove, editKind, direction, pushDirection, curve, Boolean(dragged), pasted?.transitionId, pasted?.definitionId, batchMode,
      pasteBatch ? pasteScope : null, selectedDestinations.map(({ cut, saved }) => [cut.key, saved?.transitionId]),
      removeBatch ? removalScope : null, selectedRemovals.map(({ cut, saved }) => [cut.key, saved.transitionId])])}
    draft={removeBatch ? selectedRemovals.length > 0 ? () => {
      const [first, ...rest] = selectedRemovals.map(({ saved }) => deleteSavedTransition(saved))
      return { steps: [first, ...rest], ranges: selectedRemovals.map(({ cut, saved }) => 'Remove · ' + videoRemovalLabel(cut, saved)) }
    } : null : pasteBatch ? selectedDestinations.length > 0 ? () => {
      const steps: SemanticStep[] = []
      const ranges: string[] = []
      for (const { cut, saved } of selectedDestinations) {
        if (saved) steps.push(deleteSavedTransition(saved))
        // Allocate only while constructing this Preview. Confirm and retry own the frozen body.
        steps.push(createCopiedTransition(clipboardSource.transition, cut, saved?.transitionId ?? crypto.randomUUID())!)
        ranges.push(videoDestinationLabel(cut, saved))
      }
      return { steps: steps as [SemanticStep, ...SemanticStep[]], ranges }
    } : null : cut && pasted ? () => {
      const step = createCopiedTransition(pasted, cut, saved?.transitionId ?? crypto.randomUUID())!
      const ranges = [
        cutTrackLabel(cut) + ' · ' + cut.left.clipId + ' → ' + cut.right.clipId + ' at ' + exact(cut.time) + ' s',
        (saved ? 'Replace with ' : 'Create ') + copiedSettings(pasted),
      ]
      return saved ? { steps: [deleteSavedTransition(saved), step], ranges } : { step, ranges }
    } : cut && duration && duration.numerator > 0n ? () => {
      const id = saved?.transitionId ?? crypto.randomUUID()
      const step: SemanticStep = remove
        ? deleteSavedTransition(saved!)
        : push && isVerticalPushDirection(pushDirection) ? editing
          ? { definitionId: 'timeline.transition.vertical-push.update', target: { transitionId: id },
            parameters: { curve, direction: pushDirection, duration: exact(duration) } }
          : { definitionId: 'timeline.transition.vertical-push.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction: pushDirection, duration: exact(duration), transitionId: id, incomingClipId: cut.right.clipId } }
        : push && !isVerticalPushDirection(pushDirection) ? editing
          ? { definitionId: 'timeline.transition.horizontal-push.update', target: { transitionId: id },
            parameters: { curve, direction: pushDirection, duration: exact(duration) } }
          : { definitionId: 'timeline.transition.horizontal-push.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction: pushDirection, duration: exact(duration), transitionId: id, incomingClipId: cut.right.clipId } }
        : easing ? editing
          ? { definitionId: 'timeline.transition.wipe-easing.update', target: { transitionId: id },
            parameters: { curve, ...(direction === editing.wipeDirection ? {} : { direction }),
              ...(compare(editing.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.wipe-easing.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : wipe && isVerticalWipeDirection(direction) ? editing
          ? { definitionId: 'timeline.transition.vertical-wipe.update', target: { transitionId: id },
            parameters: { direction, ...(compare(editing.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.vertical-wipe.create', target: { clipId: cut.left.clipId },
            parameters: { direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : wipe && editing?.definitionId === 'video.wipe-left-to-right' && direction === 'LEFT_TO_RIGHT'
          ? { definitionId: 'timeline.transition.wipe-left-to-right.update', target: { transitionId: id }, parameters: { duration: exact(duration) } }
        : wipe && !isVerticalWipeDirection(direction) ? editing
          ? { definitionId: 'timeline.transition.horizontal-wipe.update', target: { transitionId: id },
            parameters: { direction, ...(compare(editing.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.horizontal-wipe.create', target: { clipId: cut.left.clipId },
            parameters: { direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : editing ? { definitionId: audio ? 'timeline.transition.audio-crossfade.update' : 'timeline.transition.cross-dissolve.update', target: { transitionId: id }, parameters: { duration: exact(duration) } }
        : { definitionId: audio ? 'timeline.transition.audio-crossfade.create' : 'timeline.transition.cross-dissolve.create', target: { clipId: cut.left.clipId },
          parameters: { transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
      const ranges = [cut.left.clipId + ' → ' + cut.right.clipId + ' · cut ' + exact(cut.left.end) + ' s',
        (remove ? 'Remove ' : '') + (push ? pushLabels[pushDirection] : wipe ? directionSummary[direction] : 'Blend') + ' [' + exact(cut.left.end) + ', ' + exact(add(cut.left.end, duration)) + ') s · duration ' + exact(duration) + ' s' + ((wipe || push) && curve === 'SMOOTHSTEP' ? ' · Ease in/out' : '')]
      return replacing && saved ? { steps: [deleteSavedTransition(saved), step], ranges } : { step, ranges }
    } : null}>
    <label>{audio ? 'Shared audio cut' : 'Shared video cut'} <select aria-label={audio ? 'Shared audio cut' : 'Shared video cut'}
      value={cut?.key ?? ''} disabled={cutSelection?.locked}
      onChange={e => {
        if (cutSelection) cutSelection.select(e.target.value)
        else { selectLocal(e.target.value); setInput(null); setChoice(null) }
      }}>
      <option value="">Choose a cut</option>{cuts.map(c => <option key={c.key} value={c.key}>
        {c.left.clipId} → {c.right.clipId} at {exact(c.time)} s</option>)}
    </select></label>
    {!audio && cut && <p role="status" className="ff-nle-cut-detail">
      {cutTrackLabel(cut)} · {cut.left.clipId} → {cut.right.clipId} at {exact(cut.time)} s
      {saved ? ` · ${transitionNames[saved.definitionId ?? ''] ?? 'Saved transition'}` : ' · Hard cut'}
    </p>}
    {audio && cut && (cut.left.audioFades?.fadeOut.numerator || cut.right.audioFades?.fadeIn.numerator)
      ? <p role="status">Remove the outgoing fade-out or incoming fade-in before using an audio crossfade.</p> : null}
    {clipboardSource && <p role="status">Copied transition · {copiedSettings(clipboardSource.transition)}</p>}
    {!batchMode && canCopy && cut && saved && <Button type="button" onClick={() => clipboard?.copy({ sourceCut: cut.key, transition: saved })}>Copy saved transition</Button>}
    {!batchMode && canPaste && clipboardSource && !pasted && <Button type="button" onClick={() => {
      discardDrag?.(); setPaste({ scope, recipe: clipboardSource })
    }}>Paste copied transition</Button>}
    {!batchMode && clipboardSource && !pasted && cuts.some(c => c.key !== clipboardSource.sourceCut) && <Button type="button" onClick={() => {
      discardDrag?.(); setBatchSelection({ kind: 'paste', scope: pasteScope, keys: [] })
    }}>Batch paste copied transition</Button>}
    {!batchMode && !pasted && removable.length > 0 && <Button type="button" onClick={() => {
      discardDrag?.(); setBatchSelection({ kind: 'remove', scope: removalScope, keys: [] })
    }}>Batch remove saved transitions</Button>}
    {removeBatch && <div role="group" aria-label="Saved video transitions to remove">
      <p role="status">{selectedRemovals.length} transition(s) selected for removal.</p>
      <ul>{removable.map(({ cut, saved }) => <li key={saved.transitionId}>
        <label><input type="checkbox" checked={batchKeys.includes(saved.transitionId)}
          onChange={event => toggleBatchCut(saved.transitionId, event.currentTarget.checked)} />
          {videoRemovalLabel(cut, saved)}</label>
      </li>)}</ul>
      <Button type="button" onClick={() => setBatchSelection(null)}>Exit batch removal</Button>
    </div>}
    {pasteBatch && <div role="group" aria-label="Transition batch destinations">
      <p role="status">{selectedDestinations.length} destination(s) selected. The source cut is excluded.</p>
      <ul>
        {destinations.map(({ cut, saved }) => <li key={cut.key}>
          <label><input type="checkbox" checked={batchKeys.includes(cut.key)}
            onChange={event => toggleBatchCut(cut.key, event.currentTarget.checked)} />{videoDestinationLabel(cut, saved)}</label>
        </li>)}
      </ul>
      <Button type="button" onClick={() => setBatchSelection(null)}>Exit batch paste</Button>
    </div>}
    {!batchMode && pasted && <div>
      <p>{saved ? 'Replace the selected transition' : 'Create a transition at the selected cut'} · {copiedSettings(pasted)}. The timeline is unchanged until confirmation.</p>
      <Button type="button" onClick={() => setPaste(null)}>Discard copied settings</Button>
    </div>}
    {!batchMode && !pasted && <>
    {!audio && cut && <label>Video transition <select aria-label="Video transition" value={editKind}
      disabled={remove} onChange={e => {
        const next = e.target.value
        if (!Object.prototype.hasOwnProperty.call(videoKinds, next)) return
        discardDrag?.(); setChoice({ scope, kind: next as VideoKind }); setInput(null)
      }}>
      {Object.entries(videoKinds).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
    </select></label>}
    {replacing && <p>Replace with {videoKinds[editKind]}. The saved transition is unchanged until confirmation.</p>}
    {cut && wipe && <label>Wipe direction <select aria-label="Wipe direction" value={direction} disabled={remove}
      style={{ colorScheme: 'dark' }}
      onChange={e => {
        const selected = e.target.value
        if (isVerticalWipeDirection(selected) || selected === 'LEFT_TO_RIGHT' || selected === 'RIGHT_TO_LEFT') {
          manual({ scope, duration: value, remove: false, direction: selected, pushDirection, curve })
        }
      }}>
      {(vertical ? ['TOP_TO_BOTTOM', 'BOTTOM_TO_TOP'] as const : ['LEFT_TO_RIGHT', 'RIGHT_TO_LEFT'] as const)
        .map(key => <option key={key} value={key}>{directionLabels[key]}</option>)}
    </select></label>}
    {cut && push && <label>Push direction <select aria-label="Push direction" value={pushDirection} disabled={remove} style={{ colorScheme: 'dark' }}
      onChange={e => {
        const next = e.target.value
        if ((verticalPush && isVerticalPushDirection(next)) || (!verticalPush && (next === 'LEFT' || next === 'RIGHT'))) {
          manual({ scope, duration: value, remove: false, direction, curve, pushDirection: next })
        }
      }}>
      {(verticalPush ? ['UP', 'DOWN'] as const : ['LEFT', 'RIGHT'] as const).map(key => <option key={key} value={key}>{pushLabels[key]}</option>)}
    </select></label>}
    {cut && (wipe || push) && <label>{push ? 'Push curve' : 'Wipe curve'} <select aria-label={push ? 'Push curve' : 'Wipe curve'} value={curve} disabled={remove}
      style={{ colorScheme: 'dark' }}
      onChange={e => manual({ scope, duration: value, remove: false, direction, pushDirection,
        curve: e.target.value === 'SMOOTHSTEP' ? 'SMOOTHSTEP' : 'LINEAR' })}>
      <option value="LINEAR">Linear</option><option value="SMOOTHSTEP">Ease in/out</option>
    </select></label>}
    {cut && <label>{audio ? 'Crossfade duration (seconds)' : push ? 'Push duration (seconds)' : wipe ? 'Wipe duration (seconds)' : 'Dissolve duration (seconds)'} <input value={value} disabled={remove}
      onChange={e => manual({ scope, duration: e.target.value, remove: false, direction, pushDirection, curve })} /></label>}
    {editing && <label><input type="checkbox" checked={remove}
      onChange={e => manual({ scope, duration: value, remove: e.target.checked, direction, pushDirection, curve })} />{audio ? 'Remove saved crossfade' : push ? 'Remove saved push' : wipe ? 'Remove saved wipe' : 'Remove saved dissolve'}</label>}
    </>}
  </ConfirmedClipEdit>
}
