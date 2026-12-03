import { keyframeChangeSummary, keyframeStep, keyLimit, type KeyProperty, type KeyRow } from './clip-keyframes'
import { defaultControls, properties, readChannels, sampleChannel, validateChannels, wireChannel,
  type Controls, type Mode, type PictureChannels, type PictureKey, type PictureStep, type Property } from './picture-channels'
import { lockedScale, type ScalePair } from './spatial-geometry'
import type { ProjectedClip } from './timeline-projection'
import { add, compare, formatRational, subtract, type Rational } from './trim'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'

export const views = {
  position: ['Position', 'POSITION_X'], x: ['Position X', 'POSITION_X'], y: ['Position Y', 'POSITION_Y'],
  scale: ['Scale', 'ZOOM'], sx: ['Horizontal scale', 'SCALE_X'], sy: ['Vertical scale', 'SCALE_Y'],
  mx: ['Mask center X', 'MASK_CENTER_X'], my: ['Mask center Y', 'MASK_CENTER_Y'],
  mw: ['Mask width', 'MASK_WIDTH'], mh: ['Mask height', 'MASK_HEIGHT'],
  ma: ['Mask angle', 'MASK_ANGLE'], mf: ['Mask feather', 'MASK_FEATHER'],
  rotation: ['Rotation', 'ROTATION'], opacity: ['Opacity', 'OPACITY'],
} as const
export type View = keyof typeof views
export type Row = Omit<KeyRow, 'easing'> & { easing?: Mode; controls?: Controls }
export type Drafts = Partial<Record<View, Row[]>>
export const labels: Record<Mode,string> = { LINEAR: 'Linear', HOLD: 'Hold', SMOOTHSTEP: 'Smoothstep', CUBIC_BEZIER: 'Cubic Bézier' }
const factor = (p: Property) => (p.startsWith('POSITION') || p.startsWith('MASK_') && p !== 'MASK_ANGLE') ? 10000 : p === 'OPACITY' ? 1 : 1e6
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
  return k.value + (view === 'x' || view === 'y' || view.startsWith('m') && view !== 'ma' ? '%' : view === 'rotation' || view === 'ma' ? '°' : view === 'opacity' ? '' : '×')
}

export function linkedScaleDraft(clip: ProjectedClip, drafts: Drafts, view: 'sx'|'sy', row: Row, raw: string, reference: ScalePair) {
  const value = numeric(raw, views[view][1]) / 1e6
  if (value <= 0 || !Number.isFinite(value)) throw new Error('Enter a positive scale.')
  if (value === Number(row.value)) return drafts
  const horizontal = view === 'sx'
  const partner = horizontal ? 'sy' : 'sx'
  const axis = horizontal ? 'scaleX' : 'scaleY'
  const other = horizontal ? 'scaleY' : 'scaleX'
  const scaled = lockedScale(clip.transform, value / reference[axis], undefined, reference)
  if (scaled[axis] === Number(row.value)) return drafts
  const rows = editRows(clip, partner, drafts)!
  const existing = rows.find(k => compare(k.time, row.time) === 0)
  if (!existing && rows.length >= keyLimit) throw new Error(views[partner][0] + ' already has sixteen keys.')
  // Splitting an interval retains its outgoing mode and controls on both sections.
  const rightIndex = rows.findIndex(k => compare(k.time, row.time) > 0)
  const left = rows[(rightIndex < 0 ? rows.length : rightIndex) - 1]
  const key = existing ?? { time: row.time, easing: left?.easing, controls: left?.controls }
  const primary = editRows(clip, view, drafts)!.map(k => compare(k.time, row.time) === 0 ? { ...k, value: String(scaled[axis]) } : k)
  return setRows(setRows(drafts, view, primary), partner, [
    ...rows.filter(k => k !== existing), { ...key, value: String(scaled[other]) },
  ])
}

function describeMode(k: Row) {
  const c = k.controls
  return labels[k.easing ?? 'LINEAR'] + (c ? ' · (' + c.x1/1e6 + ', ' + c.y1/1e6 + ') (' + c.x2/1e6 + ', ' + c.y2/1e6 + ')' : '')
}

function scaleReview(clip: ProjectedClip, view: 'sx'|'sy', rows: Row[]) {
  const previous = rowsFor(clip, views[view][1])
  const name = views[view][0]
  const lines: string[] = []
  for (const k of rows) {
    const existing = previous.find(old => compare(k.time,old.time) === 0)
    if (existing && Number(existing.value) === Number(k.value)) continue
    const old = existing ?? sampleRow(clip,view,previous,k.time)
    lines.push(name + ' · ' + (existing ? 'Change' : 'Insert') + ' key at clip ' + formatRational(subtract(k.time,clip.start))
      + ' s · ' + old.value + '× → ' + k.value + '×')
  }
  previous.slice(0,-1).forEach((k,i) => lines.push(name + ' · Saved interval ' + pairId(k,previous[i+1]) + ' s · ' + describeMode(k)))
  return lines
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
      if (!rows.length) {
        const fallback = sampleRow(clip,view,[],clip.start)
        ranges.push('Clear all ' + name + ' keys and restore ' + displayKey(view,fallback)
          + (view === 'scale' ? ' of the authored base scales.' : '.'))
      }
      if (view === 'sx' || view === 'sy') ranges.push(...scaleReview(clip,view,rows))
    }
    const channels = { ...readChannels(clip), ...patches }
    validateChannels(channels, clip)
    const [view, rows] = changed[0]
    const legacy = view === 'position' || view === 'scale' || view === 'opacity'
    const legacyCount = rows.length >= 2 || rows.length === 0 && view !== 'opacity'
    if (changed.length === 1 && legacy && legacyCount && !clip.pictureChannels && rows.every(k => !k.easing || k.easing === 'LINEAR'
      || k.easing === 'SMOOTHSTEP' && still && view !== 'opacity')) {
      // Keep established single-channel operations and historical receipt identity when they express the edit exactly.
      const compatible = rows as KeyRow[]
      const result = keyframeStep(clip, view as KeyProperty, compatible)
      if (result.step) return { channels, step: result.step, ranges: [...ranges, ...keyframeChangeSummary(clip,result.step,compatible).lines] }
    }
    for (const [view, rows] of changed) {
      const [name] = views[view]
      rows.forEach((k,i) => {
        if (k.savedTime && k.savedTime !== keyTime(k)) ranges.push(name + ' · Key moved · ' + k.savedTime + ' → ' + keyTime(k) + ' s')
        if (i+1 < rows.length) ranges.push(name + ' · ' + pairId(k,rows[i+1]) + ' s · ' + describeMode(k))
      })
    }
    const step: PictureStep = { definitionId: 'timeline.clip.picture-channels.set', target: { clipId: clip.clipId },
      parameters: { channels: properties.filter(p => patches[p] !== undefined).map(p => wireChannel(p, patches[p]!)) } }
    return { step, channels, ranges }
  } catch (error) { return { error: error instanceof Error ? error.message : 'Invalid picture keys' } }
}

export function sampleRow(clip: ProjectedClip, view: View, rows: Row[], time: Rational): Row {
  const p = views[view][1], t = clip.transform
  const mask = clip.layer?.mask
  const defaults: Record<Property, number> = {
    MASK_CENTER_X: mask?.centerXMicros ?? 0, MASK_CENTER_Y: mask?.centerYMicros ?? 0,
    MASK_WIDTH: mask?.widthMicros ?? 1, MASK_HEIGHT: mask?.heightMicros ?? 1,
    MASK_ANGLE: mask?.angleMicroDegrees ?? 0, MASK_FEATHER: mask?.featherMicros ?? 0, POSITION_X: t.positionX * 1e6, POSITION_Y: t.positionY * 1e6,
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
