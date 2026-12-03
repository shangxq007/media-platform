import { baseScaleBounds, type ProjectedVideoTransform as Transform } from './timeline-projection'

export interface Point { x: number; y: number }
export interface SpatialPivot extends Point { mirrorX: boolean; mirrorY: boolean }
export const centerPivot: SpatialPivot = { x: 0.5, y: 0.5, mirrorX: false, mirrorY: false }
export const micro = (v: number) => Math.round(v * 1_000_000) / 1_000_000

/** The columns map a unit of cropped source width/height to composition pixels. */
export function spatialFrame(t: Transform, width: number, height: number, zoom = 1) {
  const angle = t.rotationDegrees * Math.PI / 180
  const dx = t.scaleX * width * zoom, dy = t.scaleY * height * zoom
  const pivot = t.pivot ?? centerPivot
  const c = Math.cos(angle), s = Math.sin(angle)
  const ax = dx * (pivot.mirrorX ? -1 : 1), ay = dy * (pivot.mirrorY ? -1 : 1)
  const a = c * ax, b = s * ax, d = c * ay, e = -s * ay
  const x = t.positionX * width + (t.pivot ? 0 : (Math.abs(a) + Math.abs(e)) / 2)
  const y = t.positionY * height + (t.pivot ? 0 : (Math.abs(b) + Math.abs(d)) / 2)
  const tx = x - a * pivot.x - e * pivot.y, ty = y - b * pivot.x - d * pivot.y
  return {
    a, b, c: e, d, tx, ty, pivot: { x, y },
    forward: (u: number, v: number) => ({ x: tx + a * u + e * v, y: ty + b * u + d * v }),
    inverse: (px: number, py: number) => ({
      x: pivot.x + (c * (px - x) + s * (py - y)) / ax,
      y: pivot.y + (c * (py - y) - s * (px - x)) / ay,
    }),
  }
}

export function reanchor(t: Transform, point: Point, width: number, height: number, zoom = 1): Transform {
  const pivot = { ...(t.pivot ?? centerPivot), x: micro(point.x), y: micro(point.y) }
  const fixed = spatialFrame(t, width, height, zoom).forward(pivot.x, pivot.y)
  return { ...t, pivot, positionX: micro(fixed.x / width), positionY: micro(fixed.y / height) }
}

export function cropPixels(low: number, high: number, size: number) {
  if (!Number.isSafeInteger(size) || size < 1) throw new Error('Expected a positive source dimension.')
  function boundary(value: number) {
    const edge = Math.round(value * 1_000_000)
    if (!Number.isInteger(edge) || edge < 0 || edge > 1_000_000) throw new Error('Invalid source crop edge.')
    // ceil((2*N*m - U)/(2*U)). Adding the positive divisor minus one
    // makes the dividend nonnegative even for the origin, so / truncates toward floor.
    return Number((2n * BigInt(size) * BigInt(edge) + 999_999n) / 2_000_000n)
  }
  const start = Math.min(size - 1, boundary(low))
  return { start, length: Math.max(1, boundary(high) - start) }
}

/** Paint into the caller's saved canvas state after its opacity, transition and mask decisions. */
export function drawSpatialPicture(ctx: CanvasRenderingContext2D, image: CanvasImageSource,
  sourceWidth: number, sourceHeight: number, t: Transform, width: number, height: number, zoom: number, push?: Point) {
  const x = t.pivot ? cropPixels(t.cropLeft, t.cropRight, sourceWidth) : null
  const y = t.pivot ? cropPixels(t.cropTop, t.cropBottom, sourceHeight) : null
  const center = spatialFrame(t, width, height, zoom).forward(0.5, 0.5)
  ctx.translate(center.x + (push?.x ?? 0), center.y + (push?.y ?? 0))
  ctx.rotate(t.rotationDegrees * Math.PI / 180)
  if (t.pivot?.mirrorX || t.pivot?.mirrorY) ctx.scale(t.pivot.mirrorX ? -1 : 1, t.pivot.mirrorY ? -1 : 1)
  const dw = width * t.scaleX * zoom, dh = height * t.scaleY * zoom
  ctx.drawImage(image, x?.start ?? sourceWidth * t.cropLeft, y?.start ?? sourceHeight * t.cropTop,
    x?.length ?? Math.max(1, sourceWidth * (t.cropRight - t.cropLeft)),
    y?.length ?? Math.max(1, sourceHeight * (t.cropBottom - t.cropTop)), -dw / 2, -dh / 2, dw, dh)
}

export type Handle = 'move' | 'rotate' | 'pivot' | 'nw' | 'ne' | 'sw' | 'se' | 'left' | 'right' | 'top' | 'bottom'

export type ScalePair = Pick<Transform, 'scaleX' | 'scaleY'>

const staticScaleLimits = baseScaleBounds()

export function lockedScale(t: Transform, factor: number, limits = staticScaleLimits, reference: ScalePair = t): Transform {
  const x = Math.round(reference.scaleX * 1e6), y = Math.round(reference.scaleY * 1e6)
  if (Math.min(x, y) <= 0 || !Number.isFinite(factor)) return t
  const lower = limits.min / Math.min(x, y), upper = limits.max / Math.max(x, y)
  if (lower > upper) return t
  const common = Math.max(lower, Math.min(upper, factor))
  return { ...t, scaleX: Math.round(x * common) / 1e6, scaleY: Math.round(y * common) / 1e6 }
}

/** Compute each pointer sample from the gesture's starting pose, avoiding accumulated rounding. */
export function manipulate(t: Transform, handle: Handle, from: Point, to: Point,
  width: number, height: number, zoom: number, locked: boolean, limits = staticScaleLimits, reference: ScalePair = t): Transform {
  const frame = spatialFrame(t, width, height, zoom)
  const u = frame.inverse(to.x, to.y), start = frame.inverse(from.x, from.y)
  const dx = to.x - from.x, dy = to.y - from.y
  const p = t.pivot ?? centerPivot
  const clamp = (value: number, lo: number, hi: number) => micro(Math.max(lo, Math.min(hi, value)))
  if (handle === 'move') return { ...t, positionX: micro(t.positionX + dx / width), positionY: micro(t.positionY + dy / height) }
  if (handle === 'pivot') return reanchor(t, { x: clamp(p.x + u.x - start.x, 0, 1), y: clamp(p.y + u.y - start.y, 0, 1) }, width, height, zoom)
  if (handle === 'rotate') {
    const angle = (point: Point) => Math.atan2(point.y - frame.pivot.y, point.x - frame.pivot.x)
    const degrees = t.rotationDegrees + (angle(to) - angle(from)) * 180 / Math.PI
    const microDegrees = Math.round(degrees * 1_000_000)
    const fullTurn = 360_000_000
    const turns = Math.floor((microDegrees + fullTurn / 2) / fullTurn)
    return { ...t, rotationDegrees: (microDegrees - turns * fullTurn) / 1_000_000 }
  }
  if (['nw', 'ne', 'sw', 'se'].includes(handle)) {
    const corner = { x: handle.endsWith('e') ? 1 : 0, y: handle.startsWith('s') ? 1 : 0 }
    if (corner.x === p.x && corner.y === p.y) return t
    const cornerPoint = frame.forward(corner.x, corner.y)
    const vx = cornerPoint.x - frame.pivot.x, vy = cornerPoint.y - frame.pivot.y
    const factor = 1 + (vx * dx + vy * dy) / (vx * vx + vy * vy || 1)
    if (locked) {
      if (factor === 1) return t
      const axis = reference.scaleX >= reference.scaleY ? 'scaleX' : 'scaleY'
      return lockedScale(t, (t[axis] / reference[axis]) * factor, limits, reference)
    }
    const fx = corner.x === p.x ? 1 : 1 + (u.x - start.x) / (corner.x - p.x)
    const fy = corner.y === p.y ? 1 : 1 + (u.y - start.y) / (corner.y - p.y)
    return { ...t, scaleX: clamp(t.scaleX * fx, limits.min / 1e6, limits.max / 1e6),
      scaleY: clamp(t.scaleY * fy, limits.min / 1e6, limits.max / 1e6) }
  }
  const cw = t.cropRight - t.cropLeft, ch = t.cropBottom - t.cropTop
  const l = handle === 'left' ? clamp(t.cropLeft + cw * (u.x - start.x), 0, t.cropRight - 0.000001) : t.cropLeft
  const r = handle === 'right' ? clamp(t.cropRight + cw * (u.x - start.x), t.cropLeft + 0.000001, 1) : t.cropRight
  const top = handle === 'top' ? clamp(t.cropTop + ch * (u.y - start.y), 0, t.cropBottom - 0.000001) : t.cropTop
  const bottom = handle === 'bottom' ? clamp(t.cropBottom + ch * (u.y - start.y), t.cropTop + 0.000001, 1) : t.cropBottom
  const anchor = frame.forward((l - t.cropLeft + (r - l) * p.x) / cw, (top - t.cropTop + (bottom - top) * p.y) / ch)
  return { ...t, pivot: p, cropLeft: l, cropRight: r, cropTop: top, cropBottom: bottom,
    scaleX: micro(t.scaleX * (r - l) / cw), scaleY: micro(t.scaleY * (bottom - top) / ch),
    positionX: micro(anchor.x / width), positionY: micro(anchor.y / height) }
}
