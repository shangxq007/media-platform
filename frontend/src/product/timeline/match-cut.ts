import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { keyframeStep, sampleKey, savedKeyRows, type KeyProperty, type KeyRow } from './clip-keyframes'
import { sourceTimeAt } from './timeline-preview'
import type { ProjectedClip, SharedTransitionCut } from './timeline-projection'
import { add, compare, formatRational, rational, subtract, type Rational } from './trim'

export interface Point { x: number; y: number }

export function matchTimes(cut: SharedTransitionCut, frames: number, fps: number) {
  const frame = rational(1n, BigInt(fps))
  const boundary = add(cut.time, rational(BigInt(frames), BigInt(fps)))
  const tick = (boundary.numerator * BigInt(fps) + boundary.denominator - 1n) / boundary.denominator
  const incoming = rational(tick, BigInt(fps)), outgoing = subtract(incoming, frame)
  const leftSource = sourceTimeAt(cut.left, outgoing), rightSource = sourceTimeAt(cut.right, incoming)
  if (compare(outgoing, cut.left.start) < 0)
    throw new Error('The outgoing clip contains no preceding sample at ' + fps + ' editing fps.')
  if (compare(incoming, cut.right.end) >= 0)
    throw new Error('The incoming clip ends before or at the first sample on the ' + fps + ' fps editing grid.')
  if (rightSource.numerator < 0n) throw new Error('The incoming sample precedes the available source handle.')
  return { boundary, incoming, outgoing, leftSource, rightSource, frame }
}

export function poseAt(clip: ProjectedClip, time: Rational) {
  const position = sampleKey(clip, 'position', savedKeyRows(clip, 'position'), time)
  const scale = sampleKey(clip, 'scale', savedKeyRows(clip, 'scale'), time)
  return { x: Number(position.value) / 100, y: Number(position.y) / 100, scale: Number(scale.value) }
}

export function alignedPose(base: ReturnType<typeof poseAt>, from: Point, to: Point, scale: number, offset: Point) {
  const ratio = scale / base.scale
  return { x: to.x - (from.x - base.x) * ratio + offset.x,
    y: to.y - (from.y - base.y) * ratio + offset.y, scale }
}

// Both panes and the overlay use the same clipped, rotated output plane as the timeline canvas.
export function drawMatchFrame(ctx: CanvasRenderingContext2D, image: HTMLImageElement, clip: ProjectedClip,
  pose: ReturnType<typeof poseAt>, width: number, height: number) {
  const t = clip.transform, angle = t.rotationDegrees * Math.PI / 180
  const w = width * t.scaleX * pose.scale, h = height * t.scaleY * pose.scale
  const rw = Math.abs(w * Math.cos(angle)) + Math.abs(h * Math.sin(angle))
  const rh = Math.abs(w * Math.sin(angle)) + Math.abs(h * Math.cos(angle))
  ctx.save()
  ctx.translate(pose.x * width + rw / 2, pose.y * height + rh / 2)
  ctx.rotate(angle)
  ctx.drawImage(image, image.naturalWidth * t.cropLeft, image.naturalHeight * t.cropTop,
    Math.max(1, image.naturalWidth * (t.cropRight - t.cropLeft)), Math.max(1, image.naturalHeight * (t.cropBottom - t.cropTop)),
    -w / 2, -h / 2, w, h)
  ctx.restore()
}

export function matchPlan(cut: SharedTransitionCut, frames: number, fps: number, pose: ReturnType<typeof poseAt>, dip: number | null) {
  const { boundary, incoming: firstVisible, frame } = matchTimes(cut, frames, fps)
  const incoming = { ...cut.right, start: boundary }
  const operations: SemanticStep[] = [], ranges: string[] = [], replacements: string[] = []
  const f = formatRational
  if (frames !== 0) {
    operations.push({ definitionId: 'timeline.clip.roll', parameters: { trackId: cut.trackId, leftClipId: cut.left.clipId,
      rightClipId: incoming.clipId, cutTime: f(boundary) } })
    ranges.push(cut.left.clipId + ' end and ' + incoming.clipId + ' start · ' + f(cut.time) + ' → ' + f(boundary) + ' s')
  }
  const original = poseAt(incoming, firstVisible)
  function channel(property: KeyProperty, change: Partial<KeyRow>) {
    const saved = savedKeyRows(incoming, property)
    if (saved.some(k => compare(k.time, boundary) < 0)) throw new Error('The cut would discard an existing ' + property + ' key.')
    const next = saved.find(k => compare(k.time, firstVisible) > 0)
    const lastFrame = subtract(incoming.end, frame)
    const half = add(firstVisible, rational(1n, 2n))
    const end = next?.time ?? (compare(half, lastFrame) < 0 ? half : lastFrame)
    if (compare(end, firstVisible) <= 0) throw new Error('Leave at least two editing frames for the incoming animation.')
    const describe = (row: KeyRow) => property === 'position' ? 'X ' + row.value + '%, Y ' + row.y + '%'
      : row.value + (property === 'scale' ? '×' : '')
    const rows: KeyRow[] = []
    function alignedKey(time: Rational) {
      const authored = saved.find(k => compare(k.time, time) === 0)
      const row = authored ?? sampleKey(incoming, property, saved, time)
      const proposed = { ...row, ...change }
      if (authored && (Number(row.value) !== Number(proposed.value) || Number(row.y ?? 0) !== Number(proposed.y ?? 0))) {
        replacements.push(property + ' at ' + f(time) + ' s · ' + describe(row) + ' → ' + describe(proposed)
          + ' · ' + (row.easing ?? 'LINEAR'))
      }
      return proposed
    }
    if (compare(boundary, firstVisible) < 0) {
      const beforeSample = saved.filter(k => compare(k.time, boundary) >= 0 && compare(k.time, firstVisible) < 0)
      if (!beforeSample.length || compare(beforeSample[0].time, boundary) > 0) {
        const atCut = sampleKey(incoming, property, saved, boundary)
        rows.push(beforeSample.length ? atCut : { ...atCut, ...change })
      }
      for (const row of beforeSample) {
        rows.push(row)
        ranges.push('Keep ' + property + ' at ' + f(row.time) + ' s · ' + describe(row) + ' · ' + (row.easing ?? 'LINEAR'))
      }
    }
    rows.push(alignedKey(firstVisible))
    if (property === 'opacity' && dip !== null) {
      const duration = subtract(end, firstVisible)
      const middleFrame = duration.numerator * BigInt(fps) / (2n * duration.denominator)
      if (middleFrame < 1n) throw new Error('The opacity dip needs three visible frames.')
      rows.push({ time: add(firstVisible, rational(middleFrame, BigInt(fps))), value: String(dip) })
    }
    if (!next) rows.push(sampleKey(incoming, property, saved, end))
    rows.push(...saved.filter(k => compare(k.time, firstVisible) > 0))
    const result = keyframeStep(incoming, property, rows)
    if (!result.step) throw new Error(result.error)
    operations.push(result.step)
    ranges.push(incoming.clipId + ' · ' + property + ' · [' + f(boundary) + ', ' + f(end) + '] s')
  }
  if (Math.round(original.x * 1e6) !== Math.round(pose.x * 1e6) || Math.round(original.y * 1e6) !== Math.round(pose.y * 1e6))
    channel('position', { value: (pose.x * 100).toFixed(4), y: (pose.y * 100).toFixed(4) })
  if (Math.round(original.scale * 1e6) !== Math.round(pose.scale * 1e6))
    channel('scale', { value: String(pose.scale) })
  if (dip !== null) channel('opacity', {})
  if (!operations.length) throw new Error('Choose an alignment change to preview.')
  return { steps: operations as [SemanticStep, ...SemanticStep[]], ranges, replacements }
}
