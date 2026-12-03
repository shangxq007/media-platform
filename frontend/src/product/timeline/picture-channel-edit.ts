import { keyframeChangeSummary, keyframeStep, type KeyProperty, type KeyRow } from './clip-keyframes'
import { defaultControls, properties, readChannels, sampleChannel, validateChannels, wireChannel,
  type Controls, type Mode, type PictureChannels, type PictureKey, type PictureStep, type Property } from './picture-channels'
import type { ProjectedClip } from './timeline-projection'
import { add, compare, formatRational, subtract, type Rational } from './trim'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'

export const views = {
  position: ['Position', 'POSITION_X'], x: ['Position X', 'POSITION_X'], y: ['Position Y', 'POSITION_Y'],
  scale: ['Scale', 'ZOOM'], sx: ['Horizontal scale', 'SCALE_X'], sy: ['Vertical scale', 'SCALE_Y'],
  rotation: ['Rotation', 'ROTATION'], opacity: ['Opacity', 'OPACITY'],
} as const
export type View = keyof typeof views
export type Row = Omit<KeyRow, 'easing'> & { easing?: Mode; controls?: Controls }
export type Drafts = Partial<Record<View, Row[]>>
export const labels: Record<Mode,string> = { LINEAR: 'Linear', HOLD: 'Hold', SMOOTHSTEP: 'Smoothstep', CUBIC_BEZIER: 'Cubic Bézier' }
const factor = (p: Property) => p.startsWith('POSITION') ? 10000 : p === 'OPACITY' ? 1 : 1e6
export const keyTime = (k: Row) => formatRational(k.time)
export const pairId = (a: Row,b: Row) => keyTime(a) + ' → ' + keyTime(b)
const scalar = (rows: Row[], axis: 'value' | 'y') => rows.map(k => ({ ...k, value: k[axis] ?? '', y: undefined }))

function rowsFor(clip: ProjectedClip, p: Property): Row[] {
  return (readChannels(clip)[p] ?? []).map(k => {
    const time = add(clip.start, k.time)
    return { ...k, time, savedTime: formatRational(time), value: String(k.value / factor(p)) }
  })
}

export function editRows(clip: ProjectedClip, view: View, drafts: Drafts): Row[] | null {
  if (drafts[view]) return drafts[view]!
  if (view === 'x' && drafts.position) return scalar(drafts.position, 'value')
  if (view === 'y' && drafts.position) return scalar(drafts.position, 'y')
  const primary = view === 'position' && drafts.x || rowsFor(clip, views[view][1])
  if (view !== 'position') return primary
  const vertical = drafts.y ?? rowsFor(clip, 'POSITION_Y')
  if (primary.length !== vertical.length || primary.some((k, i) => compare(k.time, vertical[i].time)
    || (k.easing ?? 'LINEAR') !== (vertical[i].easing ?? 'LINEAR')
    || (['x1','y1','x2','y2'] as const).some(c => k.controls?.[c] !== vertical[i].controls?.[c]))) return null
  return primary.map((k,i) => ({ ...k, y: vertical[i].value }))
}

export function setRows(drafts: Drafts, view: View, rows: Row[]): Drafts {
  const next = { ...drafts }
  if (view === 'position') { delete next.x; delete next.y }
  if ((view === 'x' || view === 'y') && next.position) {
    next.x = scalar(next.position, 'value')
    next.y = scalar(next.position, 'y')
    delete next.position
  }
  next[view] = [...rows].sort((a,b) => compare(a.time,b.time))
  return next
}

function numeric(raw: string, p: Property) {
  if (!/^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:e[+-]?\d+)?$/i.test(raw.trim())) throw new Error('Finish the ' + p + ' value.')
  const num = Number(raw)
  if (p === 'OPACITY') return num
  const units = Math.round(num * factor(p))
  if (units / factor(p) !== num) throw new Error('Too many decimal places for ' + p + '.')
  return units
}

function convert(clip: ProjectedClip, p: Property, rows: Row[], axis: 'y'|'value' = 'value'): PictureKey[] {
  return rows.map((k,i) => ({ time: subtract(k.time, clip.start), value: numeric(k[axis] ?? '', p),
    ...(i + 1 < rows.length ? { easing: k.easing, controls: k.easing === 'CUBIC_BEZIER' ? k.controls : undefined } : {}) }))
}

export function displayKey(view: View, k: Row) {
  if (view === 'position') return 'X ' + k.value + '% · Y ' + k.y + '%'
  return k.value + (view === 'x' || view === 'y' ? '%' : view === 'rotation' ? '°' : view === 'opacity' ? '' : '×')
}

export function stageChannels(clip: ProjectedClip, drafts: Drafts, still: boolean): {
  step?: SemanticStep; channels?: PictureChannels; ranges?: string[]; error?: string
} {
  const changed = Object.entries(drafts) as [View, Row[]][]
  if (!changed.length) return {}
  const patches: PictureChannels = {}
  const ranges: string[] = []
  try {
    for (const [view,rows] of changed) {
      const [name,p] = views[view]
      patches[p] = convert(clip,p,rows)
      if (view === 'position') patches.POSITION_Y = convert(clip,'POSITION_Y',rows,'y')
      ranges.push(clip.clipId + ' · ' + name, ...rows.map(k => keyTime(k) + ' s · ' + displayKey(view,k)))
      const retained = new Set(rows.map(k => k.savedTime).filter(Boolean))
      for (const saved of rowsFor(clip,p)) {
        if (!retained.has(saved.savedTime)) ranges.push(name + ' · Delete key at ' + keyTime(saved) + ' s')
      }
      if (!rows.length) ranges.push('Clear all ' + name + ' keys and restore the static value.')
    }
    const channels = { ...readChannels(clip), ...patches }
    validateChannels(channels, clip)
    const [view, rows] = changed[0]
    const legacy = view === 'position' || view === 'scale' || view === 'opacity'
    const saved = readChannels(clip)
    const established = !!saved[views[view][1]]?.length
    const legacyCount = rows.length >= 2 || rows.length === 0 && view !== 'opacity' || established
    if (changed.length === 1 && legacy && legacyCount && !clip.pictureChannels && rows.every(k => !k.easing || k.easing === 'LINEAR'
      || k.easing === 'SMOOTHSTEP' && still && view !== 'opacity')) {
      // Keep established single-channel operations and historical receipt identity when they express the edit exactly.
      const compatible = rows as KeyRow[]
      const result = keyframeStep(clip, view as KeyProperty, compatible)
      if (!result.step) return { error: result.error }
      return { channels, step: result.step, ranges: [...ranges, ...keyframeChangeSummary(clip,result.step,compatible).lines] }
    }
    for (const [view, rows] of changed) {
      const [name] = views[view]
      rows.forEach((k,i) => {
        if (k.savedTime && k.savedTime !== keyTime(k)) ranges.push(name + ' · Key moved · ' + k.savedTime + ' → ' + keyTime(k) + ' s')
        if (i+1 < rows.length) ranges.push(name + ' · ' + pairId(k,rows[i+1]) + ' s · ' + labels[k.easing ?? 'LINEAR']
          + (k.controls ? ' · (' + k.controls.x1/1e6 + ', ' + k.controls.y1/1e6 + ') (' + k.controls.x2/1e6 + ', ' + k.controls.y2/1e6 + ')' : ''))
      })
    }
    const step: PictureStep = { definitionId: 'timeline.clip.picture-channels.set', target: { clipId: clip.clipId },
      parameters: { channels: properties.filter(p => patches[p] !== undefined).map(p => wireChannel(p, patches[p]!)) } }
    return { step, channels, ranges }
  } catch (error) { return { error: error instanceof Error ? error.message : 'Invalid picture keys' } }
}

export function sampleRow(clip: ProjectedClip, view: View, rows: Row[], time: Rational): Row {
  const p = views[view][1], t = clip.transform
  const defaults: Record<Property, number> = { POSITION_X: t.positionX * 1e6, POSITION_Y: t.positionY * 1e6,
    SCALE_X: t.scaleX * 1e6, SCALE_Y: t.scaleY * 1e6, ZOOM: 1e6, ROTATION: t.rotationDegrees * 1e6, OPACITY: t.opacity }
  const sample = (prop: Property, axis: 'value'|'y') => {
    const v = sampleChannel(convert(clip,prop,rows,axis),subtract(time, clip.start),defaults[prop])
    return String((prop === 'OPACITY' ? v : Math.round(v)) / factor(prop))
  }
  return { time, value: sample(p,'value'), ...(view === 'position' ? { y: sample('POSITION_Y','y') } : {}) }
}

export function changeMode(row: Row, mode: Mode): Row {
  return { ...row, easing: mode, controls: mode === 'CUBIC_BEZIER' ? row.controls ?? defaultControls : undefined }
}
