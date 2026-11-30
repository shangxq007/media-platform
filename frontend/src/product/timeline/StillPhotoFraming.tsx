import { useLayoutEffect, useMemo, useState } from 'react'
import { Button, Input } from '../../components/design-system'
import type { CompositionAspectRatio } from '../../contracts/app/composition-aspect'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import { initialPhotoFrame, photoFrames, photoMotion, type FramingMotion, type PhotoEndpoints, type PhotoFrame } from './still-photo-framing'
import type { ProjectedClip } from './timeline-projection'
import { formatRational, subtract, type Rational } from './trim'

const untouched: PhotoEndpoints = [null, null]

export function StillPhotoFraming({ clip, aspect, fps, inspect, drawDraft, onPreview, ...props }: ConfirmedEditProps & {
  clip: ProjectedClip
  aspect: CompositionAspectRatio
  fps: number
  inspect: (time: Rational) => void
  drawDraft: (motion: FramingMotion | null) => void
  onPreview: (plan: SemanticBatch | null) => void
}) {
  const scope = JSON.stringify([props.head?.projectId, props.head?.revisionId, props.head?.contentHash, clip.clipId, fps])
  const [form, setForm] = useState<{ scope: string; poses: PhotoEndpoints; canvas: 0 | 1 | null } | null>(null)
  const current = form?.scope === scope ? form : null
  const wide = useMemo(() => initialPhotoFrame(clip.transform, aspect), [clip.transform, aspect])
  const poses = current?.poses ?? untouched
  const times = useMemo(() => photoFrames(clip, fps), [clip, fps])
  const revision = props.head?.revisionId
  const proposal = useMemo(() => times && revision ? photoMotion(clip, aspect, revision, times, poses) : null,
    [clip, aspect, revision, poses, times])
  const sketch = !props.disabled && current?.canvas != null ? proposal?.draw : undefined
  useLayoutEffect(() => {
    drawDraft(sketch ?? null)
    return () => drawDraft(null)
  }, [drawDraft, sketch])

  function compose(i: 0 | 1, field?: keyof PhotoFrame, value?: string) {
    if (!times) return
    const next: [PhotoFrame | null, PhotoFrame | null] = [...poses]
    if (field !== undefined && value !== undefined) next[i] = { ...(next[i] ?? wide), [field]: value }
    setForm({ scope, poses: next, canvas: i })
    inspect(times[i])
  }

  const replacing = !!(clip.positionKeys?.length || clip.scaleKeys?.length)
  const reset = () => setForm(null)
  return <section aria-label="Still photo framing">
    <ConfirmedClipEdit {...props} edit="photo framing" inputIdentity={JSON.stringify([scope, aspect, poses])}
      onPreview={onPreview} onDiscardDraft={reset} draft={proposal && times && current ? () => ({
        steps: proposal.steps,
        ranges: [
          (replacing ? 'Replace saved position and scale keyframes' : 'Create position and scale keyframes') + ' together for ' + clip.clipId + '.',
          ...times.map((time, i) => {
            const pose = poses[i]
            return (i === 0 ? 'Start' : 'End') + ' at timeline ' + formatRational(time) + ' s · clip '
              + formatRational(subtract(time, clip.start)) + ' s · ' + (pose ? pose.zoom + '× static scale' : 'authored static pose')
          }),
        ],
      }) : null}>
      <p>Frame the start and end on the output canvas. Zoom is relative to the authored scale.
        X and Y pick a point in the original photo to centre in the canvas.</p>
      {replacing && <p role="status">Confirm will replace the saved motion for this photo
        ({clip.positionKeys?.length ?? 0} position keys, {clip.scaleKeys?.length ?? 0} scale keys).
        Cancel leaves both curves unchanged.</p>}
      {!times ? <p>Framing needs at least two visible frames on the editing grid.</p> : <>
        {([0, 1] as const).map(i => {
          const label = i === 0 ? 'Start' : 'End'
          const pose = poses[i]
          return <div key={i} role="group" aria-label={label + ' framing'}>
            <p>{label} · {formatRational(times[i])} s timeline · {formatRational(subtract(times[i], clip.start))} s clip time</p>
            <Button type="button" aria-pressed={current?.canvas === i} onClick={() => compose(i)}>Inspect {label.toLowerCase()} framing</Button>
            {!pose && <p>Uses the authored position and scale until edited.</p>}
            {([['x', 'focus X (%)'], ['y', 'focus Y (%)'], ['zoom', 'zoom (×)']] as const).map(([field, name]) =>
              <label key={field}>{label} {name} <Input aria-label={label + ' ' + name} value={(pose ?? wide)[field]}
                onChange={e => compose(i, field, e.target.value)} /></label>)}
          </div>
        })}
        {sketch && <p role="status">Draft framing on the canvas. Use Play Timeline to inspect the motion.</p>}
        {current && !proposal && <p role="alert">Choose a focus inside the authored crop and a zoom within the supported scale bounds.</p>}
        {current && <Button type="button" onClick={reset}>Discard framing draft</Button>}
      </>}
    </ConfirmedClipEdit>
  </section>
}
