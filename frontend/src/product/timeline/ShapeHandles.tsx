import { useRef, type PointerEvent } from 'react'
import { cropPixels, spatialFrame, type Point } from './spatial-geometry'
import type { ShapeMask } from './picture-layer'
import type { ProjectedVideoTransform } from './timeline-projection'

type Handle = 'move' | 'width' | 'height' | 'angle'
export function ShapeHandles({ mask, pose, source, aspect, zoom, push, change }: {
  mask: ShapeMask; pose: ProjectedVideoTransform; source: [number, number]; aspect: number; zoom: number
  push?: Point; change(mask: ShapeMask): void
}) {
  const drag = useRef<{ handle: Handle; start: Point; mask: ShapeMask; id: number } | null>(null)
  const [w, h] = source
  const crop = (low: number, high: number, size: number) => pose.pivot ? cropPixels(low, high, size)
    : { start: low * size, length: Math.max(1, size * (high - low)) }
  const x = crop(pose.cropLeft, pose.cropRight, w), y = crop(pose.cropTop, pose.cropBottom, h)
  const frame = spatialFrame(pose, aspect, 1, zoom)
  function sourcePoint(e: PointerEvent<SVGSVGElement>) {
    const transform = e.currentTarget.getScreenCTM()
    if (!transform) return null
    const view = new DOMPoint(e.clientX, e.clientY).matrixTransform(transform.inverse())
    const uv = frame.inverse(view.x / 1000 - (push?.x ?? 0), view.y / 1000 - (push?.y ?? 0))
    return { x: x.start + uv.x * x.length, y: y.start + uv.y * y.length }
  }
  const theta = mask.angleMicroDegrees / 1e6 * Math.PI / 180
  const cx = mask.centerXMicros / 1e6 * w, cy = mask.centerYMicros / 1e6 * h
  const a = mask.widthMicros / 2e6 * w, b = mask.heightMicros / 2e6 * h
  function canvasPoint(u: number, v: number) {
    const pt = frame.forward((cx + Math.cos(theta) * u - Math.sin(theta) * v - x.start) / x.length,
      (cy + Math.sin(theta) * u + Math.cos(theta) * v - y.start) / y.length)
    return { x: 1000 * (pt.x + (push?.x ?? 0)), y: 1000 * (pt.y + (push?.y ?? 0)) }
  }
  const corners = mask.shape === 'ELLIPSE'
    ? Array.from({ length: 96 }, (_,i) => canvasPoint(a*Math.cos(i*Math.PI/48), b*Math.sin(i*Math.PI/48)))
    : [canvasPoint(-a,-b), canvasPoint(a,-b), canvasPoint(a,b), canvasPoint(-a,b)]
  const handles: [Handle,Point][] = [['move',canvasPoint(0,0)],['width',canvasPoint(a,0)],
    ['height',canvasPoint(0,b)],['angle',canvasPoint(0,-b)]]
  const clamp = (n: number, min: number, max: number) => Math.max(min, Math.min(max, Math.round(n)))
  function cancel() { const g = drag.current; drag.current = null; if (g) change(g.mask) }
  return <svg viewBox={'0 0 '+aspect*1000+' 1000'} className="spatial-handles" style={{width:'100%',height:'100%'}}
    aria-label="Source mask guides" tabIndex={0}
    onKeyDown={e => { if (e.key === 'Escape' && drag.current) { e.stopPropagation(); cancel() } }}
    onPointerDown={e => {
      const handle = (e.target as SVGElement).getAttribute('data-mask-handle') as Handle | null
      const start = sourcePoint(e)
      if (!handle || !start || e.button || drag.current) return
      e.currentTarget.focus()
      drag.current = { handle, start, mask, id: e.pointerId }
      e.currentTarget.setPointerCapture(e.pointerId)
    }} onPointerMove={e => {
      const g = drag.current, p = sourcePoint(e)
      if (!g || !p || g.id !== e.pointerId) return
      const m = g.mask, dx = p.x-g.start.x, dy = p.y-g.start.y
      const t = m.angleMicroDegrees/1e6*Math.PI/180, c = Math.cos(t), s = Math.sin(t)
      if (g.handle === 'move') change({ ...m, centerXMicros: clamp(m.centerXMicros+dx/w*1e6,-16e6,16e6),
        centerYMicros: clamp(m.centerYMicros+dy/h*1e6,-16e6,16e6) })
      if (g.handle === 'width') change({ ...m, widthMicros: clamp(m.widthMicros+2e6*(c*dx+s*dy)/w,1,16e6) })
      if (g.handle === 'height') change({ ...m, heightMicros: clamp(m.heightMicros+2e6*(c*dy-s*dx)/h,1,16e6) })
      if (g.handle === 'angle') {
        const angle = (q: Point) => Math.atan2(q.y-m.centerYMicros/1e6*h, q.x-m.centerXMicros/1e6*w)
        const delta = angle(p)-angle(g.start)
        change({ ...m, angleMicroDegrees: clamp(m.angleMicroDegrees+Math.atan2(Math.sin(delta),Math.cos(delta))*180e6/Math.PI,-3600e6,3600e6) })
      }
    }} onPointerUp={e => { if (e.pointerId === drag.current?.id) drag.current = null }}
    onPointerCancel={cancel} onLostPointerCapture={cancel}>
    <polygon points={corners.map(p=>[p.x,p.y].join(',')).join(' ')} fill="none" stroke="white" vectorEffect="non-scaling-stroke" />
    {handles.map(([name,p])=><circle key={name} data-mask-handle={name} aria-label={'Mask '+name} cx={p.x} cy={p.y}
      r={16} fill={name === 'angle' ? '#ae87ff' : '#fff'} stroke="#163b54" strokeWidth={3}><title>{'Mask '+name}</title></circle>)}
  </svg>
}
