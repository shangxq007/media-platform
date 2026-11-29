import { useState } from 'react'
import type { SemanticBatch, SemanticStep } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { cutTrackLabel, sharedTransitionCuts, isVerticalPushDirection, isVerticalWipeDirection, type ProjectedTrack, type ProjectedTransition, type WipeDirection, type PushDirection, type SharedTransitionCut, type WipeCurve } from './timeline-projection'
import { add, compare, formatRational as exact, parseRational } from './trim'

export interface TransitionCutSelection {
  inspectorId: string
  cuts: readonly SharedTransitionCut[]
  selected: string
  locked: boolean
  select: (key: string) => void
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

export function DissolveEdit({ tracks, transitions, onPreview, cutSelection, audio = false, ...props }: ConfirmedEditProps & {
  audio?: boolean
  tracks: readonly ProjectedTrack[]
  cutSelection?: TransitionCutSelection
  transitions: readonly ProjectedTransition[]
  onPreview: (batch: SemanticBatch | null) => void
}) {
  const cuts = cutSelection?.cuts ?? sharedTransitionCuts(tracks, audio ? 'AUDIO' : 'VIDEO')
  const [localSelection, selectLocal] = useState('')
  const selection = cutSelection?.selected ?? localSelection
  const cut = cuts.find(c => c.key === selection)
  const saved = cut && transitions.find(t => t.outgoingClipId === cut.left.clipId && t.incomingClipId === cut.right.clipId && t.outgoingHandle && Boolean(t.audioCrossfade) === audio)
  const scope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, selection])
  const [kind, setKind] = useState<'dissolve' | 'wipe' | 'vertical-wipe' | 'push' | 'vertical-push'>('dissolve')
  const editKind = saved ? isVerticalPushDirection(saved.pushDirection) ? 'vertical-push' : saved.pushDirection ? 'push' : isVerticalWipeDirection(saved.wipeDirection) ? 'vertical-wipe'
    : saved.wipeDirection ? 'wipe' : 'dissolve' : kind
  const vertical = !audio && editKind === 'vertical-wipe'
  const verticalPush = !audio && editKind === 'vertical-push'
  const push = !audio && (editKind === 'push' || verticalPush)
  const wipe = !audio && (editKind === 'wipe' || vertical)
  const [input, setInput] = useState<{scope: string; duration: string; remove: boolean; direction: WipeDirection; pushDirection: PushDirection; curve: WipeCurve} | null>(null)
  const value = input?.scope === scope ? input.duration : saved ? exact(saved.duration) : '1/1'
  const direction = input?.scope === scope ? input.direction : saved?.wipeDirection ?? (vertical ? 'TOP_TO_BOTTOM' : 'LEFT_TO_RIGHT')
  const pushDirection = input?.scope === scope ? input.pushDirection : saved?.pushDirection ?? (verticalPush ? 'UP' : 'LEFT')
  const curve = input?.scope === scope ? input.curve : saved?.wipeCurve ?? 'LINEAR'
  const easing = wipe && (curve !== 'LINEAR' || saved?.wipeCurve !== undefined)
  const remove = !!saved && input?.scope === scope && input.remove
  const duration = remove && saved ? saved.duration : parseRational(value)
  return <ConfirmedClipEdit {...props} edit={audio ? 'audio crossfade' : push ? 'push' : wipe ? 'wipe' : 'dissolve'} onPreview={onPreview}
    inputIdentity={JSON.stringify([scope, saved?.transitionId, value, remove, editKind, direction, pushDirection, curve])}
    draft={cut && duration && duration.numerator > 0n ? () => {
      const id = saved?.transitionId ?? crypto.randomUUID()
      const step: SemanticStep = remove
        ? { definitionId: audio ? 'timeline.transition.audio-crossfade.delete'
          : verticalPush ? 'timeline.transition.vertical-push.delete'
          : push ? 'timeline.transition.horizontal-push.delete'
          : easing ? 'timeline.transition.wipe-easing.delete'
          : vertical ? 'timeline.transition.vertical-wipe.delete'
          : wipe ? 'timeline.transition.horizontal-wipe.delete' : 'timeline.transition.cross-dissolve.delete', target: { transitionId: id } }
        : push && isVerticalPushDirection(pushDirection) ? saved
          ? { definitionId: 'timeline.transition.vertical-push.update', target: { transitionId: id },
            parameters: { curve, direction: pushDirection, duration: exact(duration) } }
          : { definitionId: 'timeline.transition.vertical-push.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction: pushDirection, duration: exact(duration), transitionId: id, incomingClipId: cut.right.clipId } }
        : push && !isVerticalPushDirection(pushDirection) ? saved
          ? { definitionId: 'timeline.transition.horizontal-push.update', target: { transitionId: id },
            parameters: { curve, direction: pushDirection, duration: exact(duration) } }
          : { definitionId: 'timeline.transition.horizontal-push.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction: pushDirection, duration: exact(duration), transitionId: id, incomingClipId: cut.right.clipId } }
        : easing ? saved
          ? { definitionId: 'timeline.transition.wipe-easing.update', target: { transitionId: id },
            parameters: { curve, ...(direction === saved.wipeDirection ? {} : { direction }),
              ...(compare(saved.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.wipe-easing.create', target: { clipId: cut.left.clipId },
            parameters: { curve, direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : wipe && isVerticalWipeDirection(direction) ? saved
          ? { definitionId: 'timeline.transition.vertical-wipe.update', target: { transitionId: id },
            parameters: { direction, ...(compare(saved.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.vertical-wipe.create', target: { clipId: cut.left.clipId },
            parameters: { direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : wipe && !isVerticalWipeDirection(direction) ? saved
          ? { definitionId: 'timeline.transition.horizontal-wipe.update', target: { transitionId: id },
            parameters: { direction, ...(compare(saved.duration, duration) === 0 ? {} : { duration: exact(duration) }) } }
          : { definitionId: 'timeline.transition.horizontal-wipe.create', target: { clipId: cut.left.clipId },
            parameters: { direction, transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
        : saved ? { definitionId: audio ? 'timeline.transition.audio-crossfade.update' : 'timeline.transition.cross-dissolve.update', target: { transitionId: id }, parameters: { duration: exact(duration) } }
        : { definitionId: audio ? 'timeline.transition.audio-crossfade.create' : 'timeline.transition.cross-dissolve.create', target: { clipId: cut.left.clipId },
          parameters: { transitionId: id, incomingClipId: cut.right.clipId, duration: exact(duration) } }
      return { step, ranges: [cut.left.clipId + ' → ' + cut.right.clipId + ' · cut ' + exact(cut.left.end) + ' s',
        (remove ? 'Remove ' : '') + (push ? pushLabels[pushDirection] : wipe ? directionSummary[direction] : 'Blend') + ' [' + exact(cut.left.end) + ', ' + exact(add(cut.left.end, duration)) + ') s · duration ' + exact(duration) + ' s' + ((wipe || push) && curve === 'SMOOTHSTEP' ? ' · Ease in/out' : '')] }
    } : null}>
    <label>{audio ? 'Shared audio cut' : 'Shared video cut'} <select aria-label={audio ? 'Shared audio cut' : 'Shared video cut'}
      value={cut?.key ?? ''} disabled={cutSelection?.locked}
      onChange={e => {
        if (cutSelection) cutSelection.select(e.target.value)
        else { selectLocal(e.target.value); setInput(null) }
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
    {!audio && cut && <label>Video transition <select aria-label="Video transition" value={editKind}
      disabled={!!saved} onChange={e => { setKind(e.target.value === 'vertical-push' ? 'vertical-push' : e.target.value === 'push' ? 'push' : e.target.value === 'vertical-wipe' ? 'vertical-wipe' : e.target.value === 'wipe' ? 'wipe' : 'dissolve'); setInput(null) }}>
      <option value="dissolve">Cross-dissolve</option><option value="wipe">Horizontal wipe</option><option value="vertical-wipe">Vertical wipe</option><option value="push">Horizontal push</option><option value="vertical-push">Vertical push</option>
    </select></label>}
    {cut && wipe && <label>Wipe direction <select aria-label="Wipe direction" value={direction} disabled={remove}
      style={{ colorScheme: 'dark' }}
      onChange={e => {
        const selected = e.target.value
        if (isVerticalWipeDirection(selected) || selected === 'LEFT_TO_RIGHT' || selected === 'RIGHT_TO_LEFT') {
          setInput({ scope, duration: value, remove: false, direction: selected, pushDirection, curve })
        }
      }}>
      {(vertical ? ['TOP_TO_BOTTOM', 'BOTTOM_TO_TOP'] as const : ['LEFT_TO_RIGHT', 'RIGHT_TO_LEFT'] as const)
        .map(key => <option key={key} value={key}>{directionLabels[key]}</option>)}
    </select></label>}
    {cut && push && <label>Push direction <select aria-label="Push direction" value={pushDirection} disabled={remove} style={{ colorScheme: 'dark' }}
      onChange={e => {
        const next = e.target.value
        if ((verticalPush && isVerticalPushDirection(next)) || (!verticalPush && (next === 'LEFT' || next === 'RIGHT'))) {
          setInput({ scope, duration: value, remove: false, direction, curve, pushDirection: next })
        }
      }}>
      {(verticalPush ? ['UP', 'DOWN'] as const : ['LEFT', 'RIGHT'] as const).map(key => <option key={key} value={key}>{pushLabels[key]}</option>)}
    </select></label>}
    {cut && (wipe || push) && <label>{push ? 'Push curve' : 'Wipe curve'} <select aria-label={push ? 'Push curve' : 'Wipe curve'} value={curve} disabled={remove}
      style={{ colorScheme: 'dark' }}
      onChange={e => setInput({ scope, duration: value, remove: false, direction, pushDirection,
        curve: e.target.value === 'SMOOTHSTEP' ? 'SMOOTHSTEP' : 'LINEAR' })}>
      <option value="LINEAR">Linear</option><option value="SMOOTHSTEP">Ease in/out</option>
    </select></label>}
    {cut && <label>{audio ? 'Crossfade duration (seconds)' : push ? 'Push duration (seconds)' : wipe ? 'Wipe duration (seconds)' : 'Dissolve duration (seconds)'} <input value={value} disabled={remove}
      onChange={e => setInput({ scope, duration: e.target.value, remove: false, direction, pushDirection, curve })} /></label>}
    {saved && <label><input type="checkbox" checked={remove}
      onChange={e => setInput({ scope, duration: value, remove: e.target.checked, direction, pushDirection, curve })} />{audio ? 'Remove saved crossfade' : push ? 'Remove saved push' : wipe ? 'Remove saved wipe' : 'Remove saved dissolve'}</label>}
  </ConfirmedClipEdit>
}
