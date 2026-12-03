import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { sampleChannel, type PictureChannels } from './picture-channels'
import type { Rational } from './trim'

export type LayerStep = Extract<SemanticStep, { definitionId: 'timeline.clip.picture-layer.set' }>
export type LayerEdit = NonNullable<LayerStep['parameters']>
export type ShapeMask = Exclude<NonNullable<LayerEdit['mask']>, { shape: 'NONE' }>
export interface Layer { mask?: ShapeMask; blend: NonNullable<LayerEdit['blend']> }
export const normalLayer: Layer = { blend: 'NORMAL' }
export const maskFields = {
  MASK_CENTER_X: 'centerXMicros', MASK_CENTER_Y: 'centerYMicros', MASK_WIDTH: 'widthMicros',
  MASK_HEIGHT: 'heightMicros', MASK_ANGLE: 'angleMicroDegrees', MASK_FEATHER: 'featherMicros',
} as const
export const defaultShape: ShapeMask = { shape: 'ELLIPSE', centerXMicros: 500000, centerYMicros: 500000,
  widthMicros: 600000, heightMicros: 600000, angleMicroDegrees: 0, featherMicros: 0, inverted: false }

export function applyLayer(layer: Layer, edit: LayerEdit): Layer {
  return { blend: edit.blend ?? layer.blend, mask: edit.mask?.shape === 'NONE' ? undefined : edit.mask ?? layer.mask }
}

export function maskAt(mask: ShapeMask, channels: PictureChannels, local: Rational) {
  const result = { ...mask }
  for (const [property, field] of Object.entries(maskFields) as [keyof typeof maskFields, typeof maskFields[keyof typeof maskFields]][]) {
    result[field] = sampleChannel(channels[property], local, mask[field])
  }
  return result
}

export function applyShape(data: Uint8ClampedArray, width: number, height: number, mask: ShapeMask) {
  const cx = mask.centerXMicros * width / 1e6, cy = mask.centerYMicros * height / 1e6
  const rx = mask.widthMicros * width / 2e6, ry = mask.heightMicros * height / 2e6
  const theta = mask.angleMicroDegrees / 1e6 * Math.PI / 180
  const quarter = mask.angleMicroDegrees / 90e6
  const c = Number.isInteger(quarter) ? Math.round(Math.cos(theta)) : Math.cos(theta)
  const s = Number.isInteger(quarter) ? Math.round(Math.sin(theta)) : Math.sin(theta)
  const feather = mask.featherMicros * Math.min(width, height) / 1e6
  for (let y = 0, i = 3; y < height; y++) {
    const dy = y + .5 - cy
    for (let x = 0; x < width; x++, i += 4) {
      const dx = x + .5 - cx
      const u = c * dx + s * dy, v = c * dy - s * dx
      const distance = mask.shape === 'RECTANGLE' ? Math.min(rx - Math.abs(u), ry - Math.abs(v))
        : (1 - Math.sqrt((u / rx) ** 2 + (v / ry) ** 2)) * Math.min(rx, ry)
      const coverage = feather ? Math.max(0, Math.min(1, .5 + distance / feather)) : Number(distance > 0)
      data[i] = Math.round(data[i] * (mask.inverted ? 1 - coverage : coverage))
    }
  }
}
