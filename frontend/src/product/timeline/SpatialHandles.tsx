import { useRef, type PointerEvent } from 'react'
import { manipulate, spatialFrame, type Handle, type Point, type ScalePair } from './spatial-geometry'
import type { ProjectedVideoTransform } from './timeline-projection'

const controls: [Handle, number, number][] = [
  ['nw', 0, 0], ['ne', 1, 0], ['sw', 0, 1], ['se', 1, 1],
  ['left', 0, 0.5], ['right', 1, 0.5], ['top', 0.5, 0], ['bottom', 0.5, 1],
]

export function SpatialHandles({ pose, aspect, zoom, lock, limits, reference, change }: {
  pose: ProjectedVideoTransform; aspect: number; zoom: number; lock: boolean; limits: { min: number; max: number }
  reference: ScalePair
  change: (next: ProjectedVideoTransform, newReference?: ScalePair) => void
}) {
  const drag = useRef<{ handle: Handle; pose: ProjectedVideoTransform; start: Point; pointer: number; reference: ScalePair } | null>(null)
  const frame = spatialFrame(pose, aspect, 1, zoom)
  function point(event: PointerEvent<HTMLDivElement>) {
    const box = event.currentTarget.getBoundingClientRect()
    return { x: (event.clientX - box.left) / box.width * aspect, y: (event.clientY - box.top) / box.height }
  }
  const line = controls.slice(0, 4).map(([, u, v]) => frame.forward(u, v))
  function handle(name: Handle, at: Point, text: string) {
    return <button key={name} type="button" className={'spatial-handle spatial-' + name} data-handle={name}
      aria-label={text} title={text} style={{ left: at.x / aspect * 100 + '%', top: at.y * 100 + '%' }} />
  }
  return <div className="spatial-handles" aria-label="Spatial canvas controls"
    onPointerDown={e => {
      const target = (e.target as HTMLElement).closest<HTMLElement>('[data-handle]')
      if (!target || e.button !== 0 || drag.current) return
      drag.current = { handle: target.dataset.handle as Handle, pose, reference, start: point(e), pointer: e.pointerId }
      e.currentTarget.setPointerCapture(e.pointerId)
      e.preventDefault()
    }} onPointerMove={e => {
      const g = drag.current
      if (!g || g.pointer !== e.pointerId) return
      const next = manipulate(g.pose, g.handle, g.start, point(e), aspect, 1, zoom, lock, limits, g.reference)
      const cropping = ['left', 'right', 'top', 'bottom'].includes(g.handle)
      const resized = next.scaleX !== g.pose.scaleX || next.scaleY !== g.pose.scaleY
      change(next, cropping ? (resized ? next : g.reference) : undefined)
    }} onPointerUp={e => { if (drag.current?.pointer === e.pointerId) drag.current = null }}
    onPointerCancel={() => { const g = drag.current; drag.current = null; if (g) change(g.pose, g.reference) }}
    onLostPointerCapture={() => { drag.current = null }}>
    <div data-handle="move" aria-label="Move placement" style={{ position: 'absolute', inset: 0,
      background: 'rgba(70,180,240,.09)', cursor: 'move', clipPath: 'polygon(' + [0, 1, 3, 2].map(i =>
        line[i].x / aspect * 100 + '% ' + line[i].y * 100 + '%').join(',') + ')' }} />
    {controls.map(([name, u, v], i) => handle(name, frame.forward(u, v), (i < 4 ? 'Resize ' : 'Crop ') + name))}
    {handle('rotate', frame.forward(0.7, 0.08), 'Rotate placement')}
    {handle('pivot', frame.pivot, 'Move pivot')}
  </div>
}
