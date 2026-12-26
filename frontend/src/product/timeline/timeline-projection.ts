import { type Layer } from './picture-layer'
import { projectPictureChannels, type PictureChannels } from './picture-channels'
import type { SpatialPivot } from './spatial-geometry'
import { sourceMask, sourceMaskEffect, type SourceMask } from './source-mask'
import type { PhotoKeyframeEasing } from './photo-keyframe-easing'
import { subtitleDecorationId } from '../../contracts/app/render-job'
import type { SemanticStep } from '../../contracts/semantic-batch.generated'
import { decodeCompositionAspect, DEFAULT_COMPOSITION_ASPECT, type CompositionAspectRatio } from '../../contracts/app/composition-aspect'
/**
 * Read-only projection of a canonical Timeline snapshot.
 *
 * The projection is derived from the authoritative snapshot on every HEAD refresh and is never a
 * second persistent Timeline authority: it holds no draft, performs no writes and can be rebuilt
 * from the same snapshot bytes at any time.
 */
import { add, compare, formatRational, parseRational, subtract, ZERO, type Rational } from './trim'
import { readSubtitleAnimation, savedSubtitleFont, type SubtitleCue } from './subtitle-cues'

export interface SharedTransitionCut {
  key: string
  trackId: string
  trackName: string
  left: ProjectedClip
  right: ProjectedClip
  time: Rational
}

const unitForward = (clip: ProjectedClip) => clip.direction === 'FORWARD' && !clip.freezePosition
  && clip.rate.numerator === clip.rate.denominator

/** Adjacent pairs at exact shared boundaries in the accepted projection. */
export function sharedTransitionCuts(tracks: readonly ProjectedTrack[], media: 'VIDEO' | 'AUDIO'): SharedTransitionCut[] {
  return tracks.filter(track => track.type === media).flatMap(track => {
    const clips = [...track.clips].sort((a, b) => compare(a.start, b.start))
    return clips.flatMap((left, i) => {
      const right = clips[i + 1]
      return right && unitForward(left) && unitForward(right) && compare(left.end, right.start) === 0
        ? [{ left, right, time: left.end, trackId: track.trackId, trackName: track.name,
            key: JSON.stringify([track.trackId, left.clipId, right.clipId]) }]
        : []
    })
  })
}

export function cutTrackLabel(cut: SharedTransitionCut): string {
  return cut.trackName === cut.trackId ? cut.trackId : cut.trackName + ' (' + cut.trackId + ')'
}

export interface ProjectedVideoEffect {
  readonly brightness: number
  readonly contrast: number
  readonly saturation: number
  readonly grayscale: boolean
  readonly fadeInSeconds: number
  readonly fadeOutSeconds: number
  readonly blurRadiusPixels?: number
  readonly enabled: boolean
}

export const IDENTITY_VIDEO_EFFECT: ProjectedVideoEffect = {
  brightness: 0, contrast: 1, saturation: 1, grayscale: false,
  fadeInSeconds: 0, fadeOutSeconds: 0, enabled: true,
}

export type HorizontalWipeDirection = Extract<import('../../contracts/semantic-batch.generated').SemanticStep,
  { definitionId: 'timeline.transition.horizontal-wipe.create' }>['parameters']['direction']
export type VerticalWipeDirection = Extract<import('../../contracts/semantic-batch.generated').SemanticStep,
  { definitionId: 'timeline.transition.vertical-wipe.create' }>['parameters']['direction']
export type WipeDirection = HorizontalWipeDirection | VerticalWipeDirection
export type HorizontalPushDirection = Extract<import('../../contracts/semantic-batch.generated').SemanticStep,
  { definitionId: 'timeline.transition.horizontal-push.create' }>['parameters']['direction']
export type VerticalPushDirection = Extract<import('../../contracts/semantic-batch.generated').SemanticStep,
  { definitionId: 'timeline.transition.vertical-push.create' }>['parameters']['direction']
export type PushDirection = HorizontalPushDirection | VerticalPushDirection

export function isVerticalPushDirection(value: unknown): value is VerticalPushDirection {
  return value === 'UP' || value === 'DOWN'
}

export type WipeCurve = Extract<import('../../contracts/semantic-batch.generated').SemanticStep,
  { definitionId: 'timeline.transition.wipe-easing.create' }>['parameters']['curve']

export function isVerticalWipeDirection(value: unknown): value is VerticalWipeDirection {
  return value === 'TOP_TO_BOTTOM' || value === 'BOTTOM_TO_TOP'
}

export interface ProjectedTransition {
  readonly definitionId?: string
  readonly definitionVersion?: string
  readonly outgoingHandle?: boolean
  readonly audioCrossfade?: true
  readonly pushDirection?: PushDirection
  readonly wipeDirection?: WipeDirection
  readonly wipeCurve?: WipeCurve
  readonly transitionId: string
  readonly outgoingClipId: string
  readonly incomingClipId: string
  readonly duration: Rational
}

export interface ProjectedVideoTransform {
  readonly pivot?: SpatialPivot
  readonly positionX: number
  readonly positionY: number
  readonly scaleX: number
  readonly scaleY: number
  readonly rotationDegrees: number
  readonly cropLeft: number
  readonly cropRight: number
  readonly cropTop: number
  readonly cropBottom: number
  readonly opacity: number
}

export const IDENTITY_VIDEO_TRANSFORM: ProjectedVideoTransform = {
  positionX: 0, positionY: 0, scaleX: 1, scaleY: 1, rotationDegrees: 0,
  cropLeft: 0, cropRight: 1, cropTop: 0, cropBottom: 1, opacity: 1,
}

const TRANSFORM_FIELDS = {
  positionX: 'positionXMicros', positionY: 'positionYMicros',
  scaleX: 'scaleXMicros', scaleY: 'scaleYMicros', rotationDegrees: 'rotationMicroDegrees',
  cropLeft: 'cropLeftMicros', cropRight: 'cropRightMicros',
  cropTop: 'cropTopMicros', cropBottom: 'cropBottomMicros', opacity: 'opacityMicros',
} as const
const UNIT = 1_000_000
const FORMAT = 'composition-transform-micro-v1'
const PIVOT_FORMAT = 'composition-transform-micro-v2'

function object(value: unknown, label: string): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw new Error('Invalid ' + label)
  return value as Record<string, unknown>
}

function entries(value: unknown, label: string): unknown[] {
  if (!Array.isArray(value)) throw new Error('Invalid ' + label)
  return value
}

function text(value: unknown, label: string): string {
  if (typeof value !== 'string' || !value.trim()) throw new Error('Invalid ' + label)
  return value
}

function projectedNumber(value: unknown, label: string, min: number, max: number): number {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < min || value > max) {
    throw new Error('Invalid ' + label)
  }
  return value
}

type TransformParameters = Extract<SemanticStep, { definitionId: 'timeline.clip.transform.set' }>['parameters']

export function videoTransformParameters(draft: ProjectedVideoTransform): TransformParameters {
  const encoded = Object.fromEntries(Object.entries(TRANSFORM_FIELDS).map(([property, wire]) => {
    const value = draft[property as keyof typeof TRANSFORM_FIELDS]
    if (!Number.isFinite(value)) throw new Error('Invalid transform ' + property)
    return [wire, Math.round(value * UNIT)]
  }))
  const p = draft.pivot
  const parameters = p ? { ...encoded, format: PIVOT_FORMAT, pivot: {
    xMicros: Math.round(p.x * UNIT), yMicros: Math.round(p.y * UNIT), mirrorX: p.mirrorX, mirrorY: p.mirrorY,
  } } : { ...encoded, format: FORMAT }
  projectTransform(parameters)
  return parameters as TransformParameters
}

export function projectTransform(value: unknown): ProjectedVideoTransform {
  if (value == null) return IDENTITY_VIDEO_TRANSFORM
  const fields = object(value, 'Timeline transform')
  const spatial = fields.format === PIVOT_FORMAT
  if ((!spatial && fields.format !== FORMAT) || Object.keys(fields).length !== (spatial ? 12 : 11)) {
    throw new Error('Unsupported Timeline transform format')
  }
  const exact = (property: keyof typeof TRANSFORM_FIELDS, min: number, max: number) => {
    const v = projectedNumber(fields[TRANSFORM_FIELDS[property]], property, min * UNIT, max * UNIT)
    if (!Number.isInteger(v)) throw new Error('Nonintegral Timeline transform ' + property)
    return v / UNIT
  }
  const transform = {
    positionX: exact('positionX', -16, 16), positionY: exact('positionY', -16, 16),
    scaleX: exact('scaleX', 1 / UNIT, 10), scaleY: exact('scaleY', 1 / UNIT, 10),
    rotationDegrees: exact('rotationDegrees', -180, 180 - 1 / UNIT),
    cropLeft: exact('cropLeft', 0, 1), cropRight: exact('cropRight', 0, 1),
    cropTop: exact('cropTop', 0, 1), cropBottom: exact('cropBottom', 0, 1),
    opacity: exact('opacity', 0, 1),
  }
  if (transform.cropLeft >= transform.cropRight || transform.cropTop >= transform.cropBottom) {
    throw new Error('Invalid Timeline crop rectangle')
  }
  if (!spatial) return transform
  const p = object(fields.pivot, 'pivot')
  const x = projectedNumber(p.xMicros, 'pivot X', 0, UNIT)
  const y = projectedNumber(p.yMicros, 'pivot Y', 0, UNIT)
  if (Object.keys(p).length !== 4 || !Number.isInteger(x) || !Number.isInteger(y)
    || typeof p.mirrorX !== 'boolean' || typeof p.mirrorY !== 'boolean') throw new Error('Invalid spatial pivot')
  return { ...transform, pivot: { x: x / UNIT, y: y / UNIT, mirrorX: p.mirrorX, mirrorY: p.mirrorY } }
}

function projectEffect(value: unknown): ProjectedVideoEffect {
  if (value == null) return IDENTITY_VIDEO_EFFECT
  const effects = entries(value, 'Timeline effects').filter(raw => {
    const key = object(raw, 'Timeline effect').effectKey
    return key !== 'audio.fade_in' && key !== 'audio.fade_out' && key !== sourceMaskEffect && key !== 'video.picture-layer.v1'
  })
  if (!effects.length) return IDENTITY_VIDEO_EFFECT
  if (effects.length !== 1) throw new Error('Unsupported Timeline effect stack')
  const entry = object(effects[0], 'Timeline effect')
  if (entry.effectKey !== 'video.basic') throw new Error('Unsupported Timeline effect definition')
  const p = object(entry.parameters, 'basic video effect parameters')
  const hasBlur = Object.prototype.hasOwnProperty.call(p, 'blurRadiusPixels')
  if (p.format !== 'rgb-basic-v1' || Object.keys(p).length !== (hasBlur ? 9 : 8)
      || typeof p.grayscale !== 'boolean' || typeof p.enabled !== 'boolean'
      || (hasBlur && (typeof p.blurRadiusPixels !== 'number' || !Number.isInteger(p.blurRadiusPixels)
        || p.blurRadiusPixels < 0 || p.blurRadiusPixels > 32))) {
    throw new Error('Invalid basic video effect parameters')
  }
  const number = (key: string, min: number, max = Infinity) =>
    projectedNumber(p[key], 'basic video effect ' + key, min, max)
  return { brightness: number('brightness', -1, 1), contrast: number('contrast', 0, 2),
    saturation: number('saturation', 0, 2), grayscale: p.grayscale,
    fadeInSeconds: number('fadeInSeconds', 0), fadeOutSeconds: number('fadeOutSeconds', 0), enabled: p.enabled,
    ...(hasBlur ? { blurRadiusPixels: p.blurRadiusPixels as number } : {}) }
}

export interface PositionKey {
  readonly time: Rational
  readonly easing?: PhotoKeyframeEasing
  readonly xMicros: number
  readonly yMicros: number
}

export interface ScaleKey {
  readonly time: Rational
  readonly easing?: PhotoKeyframeEasing
  readonly multiplierMicros: number
}

function scalePartnerBounds(smallestMicros: number, largestMicros: number) {
  return { min: Math.ceil(1_000_000 / smallestMicros), max: Math.floor(10_000_000_000_000 / largestMicros) }
}

export function scaleMultiplierBounds(transform: ProjectedVideoTransform) {
  const x = Math.round(transform.scaleX * 1_000_000)
  const y = Math.round(transform.scaleY * 1_000_000)
  return scalePartnerBounds(Math.min(x, y), Math.max(x, y))
}

export function baseScaleBounds(keys?: readonly ScaleKey[]) {
  // The identity multiplier also enforces the static scale limits.
  let smallest = 1_000_000, largest = 1_000_000
  for (const key of keys ?? []) {
    smallest = Math.min(smallest, key.multiplierMicros)
    largest = Math.max(largest, key.multiplierMicros)
  }
  return scalePartnerBounds(smallest, largest)
}

export interface OpacityKeys {
  interiorKeys?: readonly { time: Rational; value: number }[]
  firstTime: Rational
  firstValue: number
  lastTime: Rational
  lastValue: number
}

export interface ProjectedAudioFades {
  readonly fadeIn: Rational
  readonly fadeOut: Rational
}

export interface ProjectedClip {
  readonly rangeProtected?: boolean
  readonly pictureChannels?: PictureChannels
  readonly opacityKeys?: OpacityKeys
  readonly layer?: Layer
  readonly mask?: SourceMask
  readonly positionKeys?: readonly PositionKey[]
  readonly scaleKeys?: readonly ScaleKey[]
  readonly gainKeys?: readonly ScaleKey[]
  readonly audioFades?: ProjectedAudioFades
  readonly clipId: string
  readonly trackId: string
  readonly mediaAssetId?: string
  readonly artifactId: string
  readonly contentDigest: string
  readonly mediaStreamId: string
  readonly start: Rational
  readonly end: Rational
  readonly sourceStart: Rational
  readonly sourceEnd: Rational
  readonly rate: Rational
  readonly direction: 'FORWARD' | 'REVERSE'
  readonly freezePosition?: Rational
  readonly transform: ProjectedVideoTransform
  readonly effect: ProjectedVideoEffect
}

export interface ProjectedTrack {
  readonly trackId: string
  readonly name: string
  readonly type: 'VIDEO' | 'AUDIO'
  readonly clips: readonly ProjectedClip[]
}

export interface ProjectedAudioRoute {
  readonly trackId: string
  readonly clipId: string
  readonly gain: number
  readonly mute: boolean
  readonly pan: number
}

export interface TimelineProjection {
  readonly rangeProtected?: boolean
  readonly compositionAspectRatio: CompositionAspectRatio
  readonly tracks: readonly ProjectedTrack[]
  readonly clips: readonly ProjectedClip[]
  readonly audioRoutes: readonly ProjectedAudioRoute[]
  readonly transitions: readonly ProjectedTransition[]
  readonly subtitles?: readonly SubtitleCue[]
}

function exactTime(value: unknown, label: string): Rational {
  const time = typeof value === 'string' ? parseRational(value) : null
  if (!time || time.numerator < 0n || time.denominator <= 0n) throw new Error('Invalid ' + label)
  return time
}

function projectClip(value: unknown, trackId: string): ProjectedClip {
  const clip = object(value, 'Timeline clip')
  if (clip.sourceKind !== 'MEDIA_STREAM') throw new Error('Unsupported Timeline clip source')
  const start = exactTime(clip.startTime, 'clip start')
  const end = exactTime(clip.endTime, 'clip end')
  const masks = entries(clip.effects ?? [], 'effects').map(raw => object(raw, 'effect')).filter(e => e.effectKey === sourceMaskEffect)
  if (masks.length > 1) throw new Error('Duplicate source mask.')
  const layers = entries(clip.effects ?? [], 'effects').map(raw => object(raw, 'effect')).filter(e => e.effectKey === 'video.picture-layer.v1')
  const layer = layers.length ? object(layers[0].parameters, 'picture layer') as unknown as Layer : undefined
  if (layers.length > 1 || layer && (!['NORMAL','MULTIPLY','SCREEN'].includes(layer.blend)
    || layers[0].id !== 'picture-layer-' + clip.clipId || layer.mask && !['ELLIPSE','RECTANGLE'].includes(layer.mask.shape))) throw new Error('Invalid picture layer.')
  const mask = masks.length ? sourceMask(object(masks[0].parameters, 'source mask parameters')) : undefined
  const sourceStart = exactTime(clip.trimStart, 'source start')
  const sourceEnd = exactTime(clip.trimEnd, 'source end')
  if (compare(start, end) >= 0 || compare(sourceStart, sourceEnd) >= 0) throw new Error('Invalid clip range')
  const mapping = object(clip.temporalMapping, 'Timeline temporal mapping')
  const freezePosition = mapping.kind === 'FREEZE' ? exactTime(mapping.sourcePosition, 'held source frame') : undefined
  if (freezePosition && (compare(freezePosition, sourceStart) < 0 || compare(freezePosition, sourceEnd) >= 0)) {
    throw new Error('Held source frame must be inside the trim')
  }
  if (!freezePosition && (mapping.kind !== 'CONSTANT_RATE' || (mapping.direction !== 'FORWARD' && mapping.direction !== 'REVERSE'))) {
    throw new Error('Unsupported Timeline temporal mapping')
  }
  const rate = freezePosition ? { numerator: 1, denominator: 1 } : object(mapping.rate, 'Timeline playback rate')
  const numerator = projectedNumber(rate.numerator, 'playback rate numerator', 1, Number.MAX_SAFE_INTEGER)
  const denominator = projectedNumber(rate.denominator, 'playback rate denominator', 1, Number.MAX_SAFE_INTEGER)
  if (!Number.isSafeInteger(numerator) || !Number.isSafeInteger(denominator)) throw new Error('Inexact Timeline rate')
  const contentDigest = text(clip.contentDigest, 'clip content digest')
  if (!/^[a-f0-9]{64}$/.test(contentDigest)) throw new Error('Invalid clip content digest')
  return {
    clipId: text(clip.clipId, 'clip identity'), trackId, start, end, sourceStart, sourceEnd,
    ...(typeof clip.mediaAssetId === 'string' && clip.mediaAssetId ? { mediaAssetId: clip.mediaAssetId } : {}),
    artifactId: text(clip.artifactId, 'clip artifact'), contentDigest,
    mediaStreamId: text(clip.mediaStreamId, 'clip media stream'),
    rate: { numerator: BigInt(numerator), denominator: BigInt(denominator) },
    direction: mapping.direction === 'REVERSE' ? 'REVERSE' : 'FORWARD',
    ...(freezePosition ? { freezePosition } : {}), rangeProtected: !!entries(clip.effects ?? [], "effects").length, mask, layer, transform: projectTransform(clip.transform), effect: projectEffect(clip.effects),
  }
}

function projectSubtitle(raw: unknown): SubtitleCue {
  const element = object(raw, 'TextElement')
  if (!element.subtitleCue) throw new Error('Unsupported Timeline preview semantics: textElements')
  const motion = object(element.subtitleCue, 'subtitle motion')
  const fontProfile = savedSubtitleFont(motion.fontProfile)
  const fontRational = (raw: unknown) => {
    const value = object(raw, 'exact subtitle time or dimension')
    if (!Number.isSafeInteger(value.numerator) || !Number.isSafeInteger(value.denominator)) throw new Error('Invalid subtitle rational')
    const rational = parseRational(String(value.numerator) + '/' + String(value.denominator))
    if (!rational) throw new Error('Invalid subtitle rational')
    return rational
  }
  const start = fontRational(element.start), duration = fontRational(element.duration)
  const animation = readSubtitleAnimation(motion.animation, duration)
  const styled = object(element.styledText, 'styled subtitle')
  const frame = object(element.frame, 'subtitle frame')
  const styleRuns = entries(styled.styleRuns, 'subtitle style runs').map(run => object(run, 'subtitle style run'))
  const style = object(styleRuns[0].style, 'subtitle style')
  const canonicalStyleRuns = styleRuns.every(run => run.range != null)
    ? styleRuns.map(run => {
      const range = object(run.range, 'subtitle style range')
      return { start: projectedNumber(range.start, 'style range start', 0, 384),
        end: projectedNumber(range.end, 'style range end', 0, 384),
        styleIdentity: JSON.stringify(object(run.style, 'canonical text style')) }
    }) : null
  const hasPinnedTextRanges = (Array.isArray(styled.semanticRuns) && styled.semanticRuns.length > 0)
    || (Array.isArray(element.resolvedFontRuns) && element.resolvedFontRuns.length > 0)
  const size = fontRational(object(style.fontSize, 'subtitle font size').value)
  const width = fontRational(frame.widthConstraint)
  if (size.denominator !== 1n || width.denominator !== 1n) throw new Error('Invalid subtitle layout dimensions')
  const fontRuns = entries(motion.fontRuns ?? [], 'subtitle font ranges').map(raw => {
    const run = object(raw, 'subtitle font range')
    const start = projectedNumber(run.start, 'font range start', 0, 383)
    const end = projectedNumber(run.end, 'font range end', 1, 384)
    if (!Number.isInteger(start) || !Number.isInteger(end) || end <= start) throw new Error('Invalid subtitle font range')
    return { start, end, fontProfile: savedSubtitleFont(text(run.fontProfile, 'font range profile')) }
  })
  let selectedTextFade: SubtitleCue['selectedTextFade']
  if (motion.selectedTextFade != null) {
    const fade = object(motion.selectedTextFade, 'selected text fade')
    const from = projectedNumber(fade.start, 'fade selection start', 0, 383)
    const to = projectedNumber(fade.end, 'fade selection end', 1, 384)
    const time = parseRational(text(fade.time, 'fade start'))
    const length = parseRational(text(fade.duration, 'fade duration'))
    if (!Number.isInteger(from) || !Number.isInteger(to) || to <= from || !time || time.numerator < 0n
      || !length || length.numerator <= 0n || compare(add(time, length), duration) > 0) {
      throw new Error('Invalid selected text fade')
    }
    selectedTextFade = { start: from, end: to, time: formatRational(time), duration: formatRational(length) }
  }
  let decoration: SubtitleCue['decoration']
  if (motion.decoration != null) {
    const config = object(motion.decoration, 'subtitle decoration')
    const begin = parseRational(text(config.start, 'decoration start'))
    const finish = parseRational(text(config.end, 'decoration end'))
    if (!subtitleDecorationId(config.assetId) || config.placement !== 'right-of-cue-v1' || typeof config.enabled !== 'boolean'
        || !begin || !finish || begin.numerator < 0n || compare(begin, finish) >= 0 || compare(finish, duration) > 0) {
      throw new Error('Invalid subtitle decoration')
    }
    decoration = { assetId: config.assetId, placement: config.placement, enabled: config.enabled,
      start: formatRational(begin), end: formatRational(finish) }
  }
  const keys = entries(motion.keys, 'subtitle keys').map(row => {
    const k = object(row, 'subtitle key')
    const time = parseRational(text(k.time, 'subtitle cue-local key time'))
    if (!time || time.numerator < 0n || compare(time, duration) >= 0) throw new Error('Invalid subtitle key time')
    const xMicros = projectedNumber(k.xMicros, 'subtitle X', -16000000, 16000000)
    const yMicros = projectedNumber(k.yMicros, 'subtitle Y', -16000000, 16000000)
    const opacityMicros = projectedNumber(k.opacityMicros, 'subtitle opacity', 0, 1000000)
    if (![xMicros,yMicros,opacityMicros].every(Number.isInteger)) throw new Error('Subtitle key values must be integral')
    return { time: formatRational(time), xMicros, yMicros, opacityMicros }
  })
  if (keys.length === 1 || keys.length > 16 ||
      keys.some((k,i) => i > 0 && compare(parseRational(keys[i-1].time)!, parseRational(k.time)!) >= 0))
    throw new Error('Invalid subtitle motion')
  return { cueId: text(element.id, 'subtitle identity'), text: text(styled.content, 'subtitle text'),
    start: formatRational(start), end: formatRational(add(start, duration)), width: Number(width.numerator),
    fontSize: Number(size.numerator), fontProfile, keys, canonicalStyleRuns, hasPinnedTextRanges,
    ...(fontRuns.length ? { fontRuns } : {}), ...(selectedTextFade && { selectedTextFade }), ...(decoration && { decoration }), ...(animation && { animation }) }
}

/** Reject unsupported semantics at the read-only projection boundary. */
export function projectTimeline(document: unknown): TimelineProjection {
  const root = object(document, 'Timeline snapshot')
  if (root.schemaVersion !== 'timeline-1.0') throw new Error('Unsupported Timeline schema version')
  const subtitles = entries(root.textElements ?? [], 'textElements').map(projectSubtitle)
  const metadata = root.metadata == null ? {} : object(root.metadata, 'Timeline metadata')
  const aspect = metadata.compositionAspectRatio === undefined ? DEFAULT_COMPOSITION_ASPECT
    : decodeCompositionAspect(metadata.compositionAspectRatio)
  const curves = entries(root.automations ?? [], 'automations').map(c => object(c, 'automation'))
  const consumed = new Set()
  const tracks: ProjectedTrack[] = entries(root.tracks, 'Timeline tracks').map(raw => {
    const track = object(raw, 'Timeline track')
    if (track.type !== 'video' && track.type !== 'audio') throw new Error('Unsupported Timeline track type')
    const trackId = text(track.trackId, 'track identity')
    return { trackId, name: typeof track.name === 'string' ? track.name : trackId, type: track.type === 'video' ? 'VIDEO' : 'AUDIO',
      clips: entries(track.clips, 'track clips').map(rawClip => {
        let clip = projectClip(rawClip, trackId)
        const effects = entries(object(rawClip, 'clip').effects ?? [], 'effects').map(e => object(e, 'effect'))
        const motion = projectPictureChannels(clip, curves, effects.find(e => e.effectKey === 'video.basic')?.id)
        if (motion) {
          if (track.type !== 'video') throw new Error('Picture channels require a video placement.')
          motion.bound.forEach(c => consumed.add(c))
          clip = { ...clip, pictureChannels: motion.channels }
        }
        const channels = curves.filter(c => !consumed.has(c) && c.targetEntityId === clip.clipId &&
          (c.parameterPath === 'transform.positionXMicros' || c.parameterPath === 'transform.positionYMicros'))
        if (channels.length) {
          const x = channels.find(c => c.parameterPath === 'transform.positionXMicros')
          const y = channels.find(c => c.parameterPath === 'transform.positionYMicros')
          if (track.type !== 'video' || channels.length !== 2 || !x || !y ||
            channels.some(c => c.valueType !== 'float' || c.extrapolation !== 'HOLD'))
            throw new Error('Invalid paired position channels')
          const xKeys = entries(x.keyframes, 'X position keys'), yKeys = entries(y.keyframes, 'Y position keys')
          if (xKeys.length < 2 || xKeys.length > 16 || xKeys.length !== yKeys.length)
            throw new Error('Position channels require matching keys')
          const positionKeys = xKeys.map((raw, i) => {
            const a = object(raw, 'X position key'), b = object(yKeys[i], 'Y position key')
            const time = exactTime(a.time, 'position time')
            const xMicros = projectedNumber(a.value, 'X position', -16000000, 16000000)
            const yMicros = projectedNumber(b.value, 'Y position', -16000000, 16000000)
            const eased = a.interpolation === 'SMOOTHSTEP' && i < xKeys.length - 1
            if ((!eased && a.interpolation !== 'LINEAR') || a.interpolation !== b.interpolation
              || compare(time, exactTime(b.time, 'position time')) !== 0
              || compare(time, clip.start) < 0 || compare(time, clip.end) >= 0
              || !Number.isInteger(xMicros) || !Number.isInteger(yMicros))
              throw new Error('Invalid position key')
            return { time, xMicros, yMicros, ...(eased ? { easing: 'SMOOTHSTEP' as const } : {}) }
          })
          if (positionKeys.some((key, i) => i > 0 && compare(positionKeys[i - 1].time, key.time) >= 0))
            throw new Error('Position key times must strictly increase')
          channels.forEach(c => consumed.add(c))
          clip = { ...clip, positionKeys }
        }
        const scales = curves.filter(c => !consumed.has(c) && c.targetEntityId === clip.clipId && c.parameterPath === 'transform.scaleMultiplierMicros')
        if (scales.length) {
          const channel = scales[0]
          const keys = entries(channel.keyframes, 'scale keys')
          if (track.type !== 'video' || scales.length !== 1 || channel.valueType !== 'float'
            || channel.extrapolation !== 'HOLD' || keys.length < 2 || keys.length > 16) {
            throw new Error('Invalid scale channel')
          }
          const limits = scaleMultiplierBounds(clip.transform)
          const scaleKeys = keys.map((raw, i) => {
            const key = object(raw, 'scale key')
            const time = exactTime(key.time, 'scale time')
            const multiplierMicros = projectedNumber(key.value, 'scale multiplier', limits.min, limits.max)
            const eased = key.interpolation === 'SMOOTHSTEP' && i < keys.length - 1
            if ((!eased && key.interpolation !== 'LINEAR') || !Number.isSafeInteger(multiplierMicros)
              || compare(time, clip.start) < 0 || compare(time, clip.end) >= 0) throw new Error('Invalid scale key')
            return { time, multiplierMicros, ...(eased ? { easing: 'SMOOTHSTEP' as const } : {}) }
          })
          if (scaleKeys.some((key, i) => i > 0 && compare(scaleKeys[i - 1].time, key.time) >= 0))
            throw new Error('Scale key times must strictly increase')
          consumed.add(channel)
          clip = { ...clip, scaleKeys }
        }
        const gains = curves.filter(c => c.targetEntityId === clip.clipId && c.parameterPath === 'audio.gainMultiplierMicros')
        if (gains.length) {
          const channel = gains[0]
          const keys = entries(channel.keyframes, 'gain keys')
          if (track.type !== 'audio' || gains.length !== 1 || channel.valueType !== 'float'
            || channel.extrapolation !== 'HOLD' || keys.length < 2 || keys.length > 16) {
            throw new Error('Invalid gain channel')
          }
          const gainKeys = keys.map(raw => {
            const key = object(raw, 'gain key')
            const time = exactTime(key.time, 'gain time')
            const multiplierMicros = projectedNumber(key.value, 'gain multiplier', 0, UNIT)
            if (key.interpolation !== 'LINEAR' || !Number.isSafeInteger(multiplierMicros)
              || compare(time, clip.start) < 0 || compare(time, clip.end) >= 0) throw new Error('Invalid gain key')
            return { time, multiplierMicros }
          })
          if (gainKeys.some((key, i) => i > 0 && compare(gainKeys[i - 1].time, key.time) >= 0))
            throw new Error('Gain key times must strictly increase')
          consumed.add(channel)
          clip = { ...clip, gainKeys }
        }

        const edge = (key: string): Rational => {
          const found = effects.filter(effect => effect.effectKey === key)
          if (!found.length) return ZERO
          const parameters = object(found[0].parameters, 'audio fade parameters')
          const duration = exactTime(parameters.duration, 'audio fade duration')
          if (track.type !== 'audio' || found.length !== 1 || Object.keys(parameters).length !== 1
            || duration.numerator === 0n || formatRational(duration) !== parameters.duration)
            throw new Error('Invalid audio fade')
          return duration
        }
        const fadeIn = edge('audio.fade_in'), fadeOut = edge('audio.fade_out')
        if (fadeIn.numerator || fadeOut.numerator) {
          if (compare(add(fadeIn, fadeOut), subtract(clip.end, clip.start)) > 0)
            throw new Error('Audio fade durations exceed the clip interval')
          clip = { ...clip, audioFades: { fadeIn, fadeOut } }
        }
        const bound = curves.filter(c => !consumed.has(c) && effects.some(e => e.id != null && e.id === c.targetEntityId))
        if (!bound.length) return clip
        const curve = bound[0]
        const keys = entries(curve.keyframes, 'opacity keys').map(k => object(k, 'opacity key'))
        if (bound.length !== 1 || curve.parameterPath !== 'opacity' || track.type !== 'video'
          || curve.valueType !== 'float' || curve.extrapolation !== 'HOLD' || keys.length < 2 || keys.length > 16
          || keys.some(k => k.interpolation !== 'LINEAR')) throw new Error('Unsupported Timeline preview semantics: automation curve. Its saved keys are preserved.')
        const samples = keys.map(k => ({ time: exactTime(k.time, 'opacity time'), value: projectedNumber(k.value, 'opacity', 0, 1) }))
        const first = samples[0], last = samples[samples.length - 1]
        if (compare(first.time, clip.start) < 0 || compare(last.time, clip.end) >= 0
          || samples.some((key, i) => i > 0 && compare(samples[i - 1].time, key.time) >= 0))
          throw new Error('Opacity keys must increase within the visible clip interval')
        consumed.add(curve)
        return { ...clip, opacityKeys: { firstTime: first.time, firstValue: first.value, lastTime: last.time, lastValue: last.value,
          ...(samples.length > 2 ? { interiorKeys: samples.slice(1, -1) } : {}) } }
      }) }
  })
  if (consumed.size !== curves.length) throw new Error('Unsupported Timeline preview semantics: automations')
  const clips = tracks.flatMap(track => track.clips)
  if (new Set(tracks.map(track => track.trackId)).size !== tracks.length ||
      new Set(clips.map(clip => clip.clipId)).size !== clips.length) throw new Error('Duplicate Timeline identity')

  const rawMix = root.audioMix === undefined ? { routes: [] } : object(root.audioMix, 'Timeline audio mix')
  const audioRoutes = entries(rawMix.routes, 'Timeline audio routes').map(raw => {
    const route = object(raw, 'Timeline audio route')
    const input = object(route.input, 'audio route input')
    const trackId = text(input.trackId, 'audio route track')
    const clipId = text(input.clipId, 'audio route clip')
    if (!clips.some(clip => clip.trackId === trackId && clip.clipId === clipId)) throw new Error('Unmatched audio route')
    const mute = object(route.mute, 'audio route mute').muted
    if (typeof mute !== 'boolean') throw new Error('Invalid audio route mute')
    return { trackId, clipId, mute,
      gain: projectedNumber(object(route.gain, 'audio route gain').linear, 'audio route gain', 0, 2),
      pan: projectedNumber(object(route.balance, 'audio route balance').value, 'audio route balance', -1, 1) }
  })

  const incoming = new Set<string>()
  const transitions = entries(root.transitions === undefined ? [] : root.transitions, 'Timeline transitions').map(raw => {
    const t = object(raw, 'Timeline transition')
    const transitionId = text(t.transitionId, 'transition identity')
    const outgoingClipId = text(t.outgoingClipId, 'outgoing clip')
    const incomingClipId = text(t.incomingClipId, 'incoming clip')
    const duration = exactTime(t.duration, 'transition duration')
    const outgoingHandle = t.alignment === 'START_AT_CUT' && t.temporalPolicy === 'USE_SOURCE_HANDLES'
    const definitionId = text(t.transitionDefinitionId, 'transition definition')
    const audioCrossfade = definitionId === 'audio.crossfade'
    const parameters = object(t.parameters, 'transition parameters')
    const directionalWipe = definitionId === 'video.horizontal-wipe'
    const verticalWipe = definitionId === 'video.vertical-wipe'
    const easingWipe = definitionId === 'video.wipe-easing'
    const horizontalPush = definitionId === 'video.horizontal-push'
    const verticalPush = definitionId === 'video.vertical-push'
    const push = horizontalPush || verticalPush
    const legacyWipe = definitionId === 'video.wipe-left-to-right'
    const direction = legacyWipe ? 'LEFT_TO_RIGHT' : parameters.direction
    const wipeDirection: WipeDirection | null = (verticalWipe || easingWipe) && isVerticalWipeDirection(direction) ? direction
      : (legacyWipe || directionalWipe || easingWipe) && (direction === 'LEFT_TO_RIGHT' || direction === 'RIGHT_TO_LEFT') ? direction : null
    const pushDirection: PushDirection | undefined = horizontalPush && (direction === 'LEFT' || direction === 'RIGHT') ? direction
      : verticalPush && isVerticalPushDirection(direction) ? direction : undefined
    const wipeCurve: WipeCurve | undefined = (easingWipe || push) && (parameters.curve === 'LINEAR' || parameters.curve === 'SMOOTHSTEP')
      ? parameters.curve : undefined
    const supported = audioCrossfade ? t.mediaType === 'AUDIO' && outgoingHandle
      : push ? !!pushDirection && t.mediaType === 'VIDEO' && outgoingHandle && Object.keys(parameters).length === 2
      : legacyWipe || directionalWipe || verticalWipe || easingWipe ? !!wipeDirection && t.mediaType === 'VIDEO' && outgoingHandle
        && Object.keys(parameters).length === (legacyWipe ? 1 : 2)
      : definitionId === 'video.cross-dissolve' && t.mediaType === 'VIDEO'
        && (outgoingHandle || (t.alignment === 'START_AT_INCOMING' && t.temporalPolicy === 'OVERLAP_TIMELINE'))
    if (outgoingClipId === incomingClipId || duration.numerator <= 0n || incoming.has(incomingClipId)
        || !clips.some(clip => clip.clipId === incomingClipId) || !clips.some(clip => clip.clipId === outgoingClipId)
        || !supported || t.transitionDefinitionVersion !== '1.0'
        || ((easingWipe || push) ? !wipeCurve : parameters.curve !== 'LINEAR')) {
      throw new Error('Unsupported Timeline transition')
    }
    incoming.add(incomingClipId)
    return { definitionId, definitionVersion: t.transitionDefinitionVersion, transitionId, outgoingClipId, incomingClipId, duration, ...(outgoingHandle ? { outgoingHandle } : {}),
      ...(audioCrossfade ? { audioCrossfade: true as const } : {}),
      ...(pushDirection ? { pushDirection } : {}), ...(wipeDirection ? { wipeDirection } : {}), ...(wipeCurve ? { wipeCurve } : {}) }
  })
  const linked = [root.semanticRelationships, root.automation, root.groups].some(v => v != null && Object.keys(Object(v)).length > 0)
  return { ...(linked ? { rangeProtected: true } : {}), compositionAspectRatio: aspect, tracks, clips, audioRoutes, transitions, ...(subtitles.length ? { subtitles } : {}) }
}

export function projectSnapshotJson(canonicalTimelineJson: string): TimelineProjection {
  return projectTimeline(JSON.parse(canonicalTimelineJson))
}

export function clipById(projection: TimelineProjection, clipId: string): ProjectedClip | null {
  return projection.clips.find(clip => clip.clipId === clipId) ?? null
}

export function trackById(projection: TimelineProjection, trackId: string): ProjectedTrack | null {
  return projection.tracks.find(track => track.trackId === trackId) ?? null
}

export function audioRouteFor(projection: TimelineProjection, trackId: string, clipId: string): ProjectedAudioRoute | null {
  return projection.audioRoutes.find(route => route.trackId === trackId && route.clipId === clipId) ?? null
}

/** First track that can host a video clip. */
export function firstVideoTrack(projection: TimelineProjection): ProjectedTrack | null {
  return projection.tracks.find(track => track.type === 'VIDEO') ?? null
}

/** End of the latest clip in the projection, used as a default append position. */
export function timelineEnd(projection: TimelineProjection): Rational {
  let end: Rational = { numerator: 0n, denominator: 1n }
  for (const clip of projection.clips) if (compare(clip.end, end) > 0) end = clip.end
  return end
}

/** Start of the largest gap after the last clip, or 0 for an empty Timeline. */
export function defaultAppendStart(projection: TimelineProjection): Rational {
  return timelineEnd(projection)
}

export function addDuration(start: Rational, duration: Rational): Rational {
  return add(start, duration)
}
