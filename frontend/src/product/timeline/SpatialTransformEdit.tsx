import { useLayoutEffect, useMemo, useState, type RefObject } from 'react'
import { createPortal } from 'react-dom'
import { Button } from '../../components/design-system'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { SpatialHandles } from './SpatialHandles'
import { centerPivot, lockedScale, micro, reanchor, type Point } from './spatial-geometry'
import { positionAt, scaleAt } from './timeline-preview'
import { baseScaleBounds, IDENTITY_VIDEO_TRANSFORM, videoTransformParameters, type PositionKey, type ProjectedClip,
  type ProjectedVideoTransform as Transform } from './timeline-projection'
import { formatRational, type Rational } from './trim'
import './spatial-edit.css'

export interface SpatialDraft {
  revision: string; clipId: string; transform: Transform; positions?: readonly PositionKey[]
}

type Scalar = Exclude<keyof Transform, 'pivot'>
const fields: [Scalar, string][] = [
  ['positionX', 'position X'], ['positionY', 'position Y'], ['scaleX', 'scale X'], ['scaleY', 'scale Y'],
  ['rotationDegrees', 'rotation'], ['cropLeft', 'crop left'], ['cropRight', 'crop right'],
  ['cropTop', 'crop top'], ['cropBottom', 'crop bottom'], ['opacity', 'opacity'],
]
const presets: [string, number, number][] = [
  ['Center', 0.5, 0.5], ['Top left', 0, 0], ['Top right', 1, 0], ['Bottom left', 0, 1], ['Bottom right', 1, 1],
]

export function SpatialTransformEdit({ clip, aspect, cursor, canvas, show, inspect, push, ...gate }: ConfirmedEditProps & {
  clip: ProjectedClip; aspect: number; cursor: Rational; canvas: RefObject<HTMLDivElement | null>
  show: (draft: SpatialDraft | null) => void; inspect: () => void; push?: Point
}) {
  const [draft, setDraft] = useState<Transform | null>(null)
  const [locked, setLocked] = useState(true)
  const [approved, setApproved] = useState(false)
  const [emptyFields, setEmptyFields] = useState<string[]>([])
  const [generation, setGeneration] = useState(0)
  const original = clip.transform
  const zoom = scaleAt(clip.scaleKeys, cursor)
  const limits = baseScaleBounds(clip.scaleKeys)
  const t = draft ?? original
  const p = t.pivot ?? centerPivot
  const dx = Math.round((t.positionX - original.positionX) * 1e6)
  const dy = Math.round((t.positionY - original.positionY) * 1e6)
  const positions = useMemo(() => dx || dy ? clip.positionKeys?.map(k => ({ ...k,
    xMicros: k.xMicros + dx, yMicros: k.yMicros + dy })) : clip.positionKeys, [clip.positionKeys, dx, dy])
  const movedKeys = !!positions && (!!dx || !!dy)
  const changedScaleOrigin = !!clip.scaleKeys?.some(k => k.multiplierMicros !== clip.scaleKeys?.[0].multiplierMicros)
    && JSON.stringify(t.pivot) !== JSON.stringify(original.pivot)
  const needsDecision = movedKeys || changedScaleOrigin
  let issue = ''
  try {
    if (emptyFields.length) throw new Error('Enter a number for ' + emptyFields.join(', ') + '.')
    videoTransformParameters(t)
    if (positions?.some(k => Math.max(Math.abs(k.xMicros), Math.abs(k.yMicros)) > 16e6))
      throw new Error('The translated position keys exceed 16 composition dimensions.')
    if (Math.round(Math.min(t.scaleX, t.scaleY) * 1e6) < limits.min ||
        Math.round(Math.max(t.scaleX, t.scaleY) * 1e6) > limits.max) throw new Error('The existing scale keys exceed the supported range with these base scales.')
  } catch (error) { issue = error instanceof Error ? error.message : 'Invalid spatial transform.' }

  useLayoutEffect(() => {
    if (draft && gate.head && !gate.disabled && !issue) show({ revision: gate.head.revisionId, clipId: clip.clipId, transform: draft, positions })
    return () => show(null)
  }, [draft, gate.head?.revisionId, clip.clipId, gate.disabled, issue, positions, show])

  function update(next: Transform) {
    setApproved(false)
    setGeneration(g => g + 1)
    setDraft(next)
  }
  function cancel() { setEmptyFields([]); setGeneration(g => g + 1); setDraft(null); setApproved(false) }
  function input(label: string, value: number, apply: (value: number) => void) {
    setEmptyFields(fields => [...fields.filter(field => field !== label), ...(Number.isFinite(value) ? [] : [label])])
    if (Number.isFinite(value)) apply(value)
    else { setApproved(false); setGeneration(g => g + 1) }
  }
  function number(field: Scalar, value: number) {
    if (locked && (field === 'scaleX' || field === 'scaleY') && t[field] > 0) {
      update(lockedScale(t, value / t[field], limits))
    } else {
      update({ ...t, [field]: value })
    }
  }
  const position = positionAt(positions, cursor, t)
  const pose = { ...t, positionX: position.positionX + (push?.x ?? 0) / aspect,
    positionY: position.positionY + (push?.y ?? 0) }
  const animatedX = pose.positionX - t.positionX, animatedY = pose.positionY - t.positionY
  function changePose(next: Transform) {
    update({ ...next, positionX: micro(next.positionX - animatedX), positionY: micro(next.positionY - animatedY) })
  }
  function pivot(point: Point) { changePose(reanchor(pose, point, aspect, 1, zoom)) }
  const step = (): [SemanticStep, ...SemanticStep[]] => {
    const target = { clipId: clip.clipId }
    const ops: [SemanticStep, ...SemanticStep[]] = [{ definitionId: 'timeline.clip.transform.set',
      target, parameters: videoTransformParameters(t) }]
    if (movedKeys && positions) ops.push({ definitionId: 'timeline.clip.position.keyframes.set', target, parameters: {
      keys: positions.map(({ time, ...key }) => ({ time: formatRational(time), ...key })) } })
    return ops
  }
  return <section className="spatial-inspector" aria-label="Video transform controls">
    <Button type="button" disabled={gate.disabled || gate.access.blocked} onClick={() => {
      if (draft) cancel()
      else { inspect(); update(original.pivot ? original : reanchor(original, centerPivot, aspect, 1, zoom)) }
    }}>{draft ? 'Discard spatial draft' : 'Edit spatial transform'}</Button>
    {draft && <ConfirmedClipEdit {...gate} useServerCandidate keepRejectedDraft edit="spatial transform" inputIdentity={String(generation) + String(approved)}
      previewDisabled={!!issue || needsDecision && !approved} onDiscardDraft={cancel}
      draft={() => ({ steps: step(), ranges: [clip.clipId + ' · pivot position ' + t.positionX + ', ' + t.positionY
        + ' · scale ' + t.scaleX + ', ' + t.scaleY + ' · rotation ' + t.rotationDegrees + '°',
        ...(movedKeys ? ['Translate all ' + positions!.length + ' position keys by ' + dx + ', ' + dy + ' millionths.'] : [])] })}>
      <div className="spatial-fields">
        {fields.map(([field, label]) => <label key={field}>{label[0].toUpperCase() + label.slice(1)}
          <input aria-label={'Video ' + label}
            type="number" step="any" disabled={field === 'opacity' && !!clip.opacityKeys}
            value={emptyFields.includes(label) ? '' : t[field]} onChange={e => input(label, e.target.valueAsNumber, v => number(field, v))} />
        </label>)}
        <label>Lock aspect ratio <input type="checkbox" checked={locked} onChange={e => setLocked(e.target.checked)} /></label>
        {(['x', 'y'] as const).map(axis => {
          const flip = axis === 'x' ? 'mirrorX' : 'mirrorY'
          return <label key={axis}>Mirror {axis === 'x' ? 'horizontally' : 'vertically'}
            <input type="checkbox" checked={p[flip]} onChange={e => update({ ...t, pivot: { ...p, [flip]: e.target.checked } })} /></label>
        })}
        {(['x', 'y'] as const).map(axis => <label key={axis}>Pivot {axis.toUpperCase()}
          <input type="number" min={0} max={1} step="any" value={emptyFields.includes('pivot ' + axis) ? '' : p[axis]}
            onChange={e => input('pivot ' + axis, e.target.valueAsNumber, value => pivot({ ...p, [axis]: value }))} /></label>)}
      </div>
      <div className="spatial-presets" role="group" aria-label="Pivot alignment">
        {presets.map(([label, x, y]) => <Button type="button" key={label} onClick={() => {
          setEmptyFields(fields => fields.filter(field => !field.startsWith('pivot ')))
          pivot({ x, y })
        }}>Pivot {label.toLowerCase()}</Button>)}
      </div>
      <Button type="button" onClick={() => { setEmptyFields([]); update({ ...IDENTITY_VIDEO_TRANSFORM, pivot: centerPivot, positionX: 0.5, positionY: 0.5,
        opacity: clip.opacityKeys ? original.opacity : 1 }) }}>Reset static transform</Button>
      <p>Position is the pivot in composition fractions. Crop and pivot use source fractions. Corner handles resize, blue edges crop, purple rotates, and yellow moves the pivot.</p>
      {clip.opacityKeys && <p>Opacity follows its authored keys. Edit opacity in the keyframe inspector.</p>}
      {needsDecision && <label><input type="checkbox" checked={approved} onChange={e => setApproved(e.target.checked)} />
        {movedKeys && 'Translate ' + positions!.length + ' authored position keys by (' + dx + ', ' + dy + ') millionths. '}
        {changedScaleOrigin && 'Keep framing at the current playhead and scale around this pivot at other times.'}</label>}
      {issue && <p role="alert">{issue}</p>}
      {!gate.disabled && !gate.access.blocked && !issue && canvas.current && createPortal(
        <SpatialHandles pose={pose} aspect={aspect} zoom={zoom} lock={locked} limits={limits} change={changePose} />, canvas.current)}
    </ConfirmedClipEdit>}
  </section>
}
