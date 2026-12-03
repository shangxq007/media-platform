import { useRef, useState, type PointerEvent } from 'react'
import { Input } from '../../components/design-system'
import { type Controls, type Mode, validControls } from './picture-channels'

const ticks = ['x1', 'y1', 'x2', 'y2'] as const
export function EasingGraph({ mode, controls, onChange, onUnfinished }: {
  mode: Mode; controls?: Controls; onChange(value: Controls): void; onUnfinished(raw: string | null): void
}) {
  const svg = useRef<SVGSVGElement>(null)
  const drag = useRef<{ id: number; handle: 1|2; start: Controls } | null>(null)
  const [field,setField] = useState<{ coord: keyof Controls; raw: string } | null>(null)
  const mapped = (v: number) => v / 1e6 * 100
  function point(event: PointerEvent<SVGCircleElement>) {
    const current = drag.current, matrix = svg.current?.getScreenCTM()
    if (!current || event.pointerId !== current.id || !matrix || !controls) return
    const p = new DOMPoint(event.clientX,event.clientY).matrixTransform(matrix.inverse())
    const clamp = (v: number) => Math.max(0,Math.min(1e6,Math.round(v * 10000)))
    const x = clamp(p.x), y = clamp(100-p.y)
    onChange(current.handle === 1 ? { ...controls, x1: Math.min(controls.x2,x), y1: y }
      : { ...controls, x2: Math.max(controls.x1,x), y2: y })
  }
  const path = mode === 'HOLD' ? 'M0 100 H100 V0' : mode === 'SMOOTHSTEP' ? 'M0 100 C33.3333 100 66.6667 0 100 0'
    : controls ? 'M0 100 C' + mapped(controls.x1) + ' ' + (100-mapped(controls.y1)) + ' ' + mapped(controls.x2) + ' ' + (100-mapped(controls.y2)) + ' 100 0' : 'M0 100 L100 0'
  return <div className="easing-graph">
    <figure><figcaption>Interval easing · progress (%) against elapsed time (%)</figcaption>
      <svg ref={svg} viewBox="-12 -6 119 118" aria-label="Normalized interval easing graph" role="img">
        <path d="M0 0 V100 H100" fill="none" stroke="currentColor" strokeWidth=".7"/>
        <text x="-9" y="102" fontSize="5">0</text><text x="-11" y="3" fontSize="5">100</text><text x="94" y="108" fontSize="5">100</text>
        <path d={path} stroke="currentColor" fill="none" strokeWidth="2"/>
        {controls && ([1,2] as const).map(i => {
          const x = mapped(i === 1 ? controls.x1 : controls.x2), y = 100-mapped(i === 1 ? controls.y1 : controls.y2)
          return <g key={i}><line x1={i===1 ? 0 : 100} y1={i===1 ? 100 : 0} x2={x} y2={y} stroke="currentColor" strokeDasharray="2 2"/>
            <circle aria-label={'Bézier handle ' + i} data-bezier-handle={i} cx={x} cy={y} r="3.5" fill="currentColor"
              onPointerDown={e => { e.currentTarget.setPointerCapture(e.pointerId); drag.current={ id:e.pointerId, handle:i,start:controls }; onUnfinished('dragging') }}
              onPointerMove={point} onPointerUp={e => { if (drag.current?.id===e.pointerId) { point(e); drag.current=null; onUnfinished(null) } }}
              onPointerCancel={() => { if(drag.current) onChange(drag.current.start); drag.current=null; onUnfinished(null) }}
              onLostPointerCapture={() => { if(drag.current) { onChange(drag.current.start); drag.current=null; onUnfinished(null) } }}/>
          </g>
        })}
      </svg>
    </figure>
    {controls && <fieldset><legend>Bézier controls (0–1)</legend>{ticks.map(coord => {
      const commit = (raw: string) => {
        const n = Number(raw)
        if (!/^(?:0(?:\.\d{1,6})?|1(?:\.0{1,6})?|\.\d{1,6})$/.test(raw)) return false
        const updated = { ...controls, [coord]: Math.round(n*1e6) }
        if (!validControls(updated)) return false
        onChange(updated); setField(null); onUnfinished(null); return true
      }
      return <label key={coord}>{coord}<Input aria-label={'Bézier ' + coord} value={field?.coord === coord ? field.raw : controls[coord]/1e6}
        onChange={e => { setField({ coord,raw:e.target.value }); onUnfinished(e.target.value) }}
        onBlur={e => { if (field?.coord===coord) commit(e.target.value) }}
        onKeyDown={e => { if(e.key==='Enter') commit(e.currentTarget.value); if(e.key==='Escape') { setField(null); onUnfinished(null) } }}/></label>
    })}{field && <p>Enter a bounded coordinate with up to six decimals. Press Enter to commit or Escape to cancel.</p>}</fieldset>}
  </div>
}
