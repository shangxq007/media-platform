import { DialogueSelects, type SelectionScope } from './DialogueSelects'
import type { RangeCue } from './edit-suggestion-batch'
import { useTranslation } from '../../localization'
import type { LayerDraft } from './PictureLayerEdit'
import { poseAtLocal, type PictureDraft } from './picture-channels'
import { drawSpatialPicture } from './spatial-geometry'
import type { SpatialDraft } from './SpatialTransformEdit'
import { applyLayer, applyShape, maskAt, normalLayer, type Layer } from './picture-layer'
import { sourceMask, retainedSourceColumns, sourceFeatherColumns } from './source-mask'
import { queryText, subtitleIndex, decorationVisible, savedSubtitleFont, selectedTextAlpha, subtitleAnimationActive, subtitlePose, type SubtitleCue } from './subtitle-cues'
import type { SemanticBatch } from '../../contracts/semantic-batch.generated'
import { DEFAULT_COMPOSITION_ASPECT } from '../../contracts/app/composition-aspect'
import { previewRaster } from './composition-raster'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { useMemo, useEffect, useImperativeHandle, useLayoutEffect, useRef, useState, type Ref } from 'react'
import { Button } from '../../components/design-system'
import { FormalRenderAPI } from '../../api/formal-render'
import { discoverRepresentation, inspectSource, representationBytes } from '../../api/source-representations'
import { assetGateway } from '../../api/app/asset.gateway'
import { rational, parseRational, add, compare, subtract, toSeconds, formatRational, ZERO, type Rational } from './trim'
import { avcPreviewBlob } from './avc-preview-color'
import { activeClipsAt, audioCrossfadePlacement, audioFadeEnvelope, decimalCursor, clockCursor, positionAt, scaleAt, sourceTimeAt, timelineDuration, transitionForIncoming, pushOffsetsAt, wipeRegionsAt, applySourceBoxBlur } from './timeline-preview'
import { audioRouteFor, projectSnapshotJson, type ProjectedAudioFades, type ProjectedVideoEffect, type ProjectedClip, type ProjectedTransition, type ScaleKey, type TimelineProjection } from './timeline-projection'
import { projectId as validateProjectId } from './types'

interface SubtitleBitmaps {
  fixed: ImageBitmap
  selected?: ImageBitmap
  decoration?: { image: ImageBitmap; gap: number }
}

function closeSubtitle(images: SubtitleBitmaps) {
  images.fixed.close()
  images.selected?.close()
  images.decoration?.image.close()
}

type PreviewStatus = 'IDLE' | 'PREPARING' | 'READY' | 'PLAYING' | 'PAUSED' | 'FAILED'
interface AudioClip { origin?: Rational; clip: ProjectedClip; buffer: AudioBuffer; gain: number; mute: boolean; pan: number }

function pictureSeek(clip: ProjectedClip, time: Rational, origin = ZERO) {
  // Bridge to Chrome's media seek clock after calculating the exact source cursor.
  const seconds = toSeconds(subtract(sourceTimeAt(clip, time), origin))
  return Math.max(0, seconds + (clip.freezePosition ? 0.000002 : clip.direction === 'REVERSE' ? -0.000002 : 0))
}

// A simple PCM WAVE has no edit list or track offset. Sample zero starts its data chunk.
// Never assume the same for a container with unknown presentation timestamps.
async function pcmOrigin(blob: Blob, rate?: number) {
  const data = new DataView(await blob.slice(0, 4096).arrayBuffer())
  if (data.byteLength < 44 || data.getUint32(0) !== 0x52494646 || data.getUint32(8) !== 0x57415645 ||
      data.getUint32(12) !== 0x666d7420 || data.getUint32(16, true) !== 16 ||
      data.getUint16(20, true) !== 1 || data.getUint32(24, true) !== rate) return
  for (let pos = 36; pos + 8 <= data.byteLength;) {
    const size = data.getUint32(pos + 4, true)
    if (data.getUint32(pos) === 0x64617461 && pos + size + 8 === blob.size) return ZERO
    if (data.getUint32(pos) !== 0x4c495354) return
    pos += 8 + size + (size % 2)
  }
}

function reverseNativeTrim(context: AudioContext, buffer: AudioBuffer, clip: ProjectedClip, origin: Rational) {
  const tick = (time: Rational) => {
    const value = subtract(time, origin)
    const scaled = value.numerator * BigInt(buffer.sampleRate)
    if (scaled < 0n) throw new Error('The reverse trim starts before the recorded sound')
    return Number((scaled + value.denominator - 1n) / value.denominator)
  }
  const lo = tick(clip.sourceStart)
  const hi = tick(clip.sourceEnd)
  if (hi > buffer.length || hi <= lo || hi - lo > 120 * buffer.sampleRate) {
    throw new Error('Reverse audio needs complete sound and a source trim of at most 120 seconds')
  }
  const result = context.createBuffer(buffer.numberOfChannels, hi - lo, buffer.sampleRate)
  for (let channel = 0; channel < buffer.numberOfChannels; channel++) {
    const input = buffer.getChannelData(channel)
    const output = result.getChannelData(channel)
    for (let i = 0; i < output.length; i++) output[i] = input[hi - 1 - i]
  }
  return result
}
interface ScheduledAudio {
  source: AudioBufferSourceNode
  param: AudioParam
  authoredFade: AudioParam
  transitionGain: AudioParam
  transitionFades: ProjectedAudioFades
  playbackEnd: Rational
  clip: ProjectedClip
  gain: number
}
interface PreviewSession {
  generation: object
  cutReady?: boolean
  verified?: boolean
  revisionId: string | undefined
  controller: AbortController
  urls: string[]
  pictureOrigins: Map<string, Rational>
  displaySizes: Map<string, [number, number]>
  videos: Map<string, HTMLVideoElement>
  sharedFrames: { media: HTMLVideoElement; surface: HTMLCanvasElement }[]
  subtitleBlocks: Map<string, SubtitleBitmaps>
  subtitleSurface?: HTMLCanvasElement
  photos: Map<string, ImageBitmap>
  audioClips: AudioClip[]
  voiceoverAudition?: AudioClip
  scheduled: ScheduledAudio[]
  audio?: AudioContext
  mixer?: GainNode
  analyser?: AnalyserNode
  output?: AudioNode
  projection?: TimelineProjection
  sourceSurface?: HTMLCanvasElement
  duration: number
  end: Rational
  seekInputEnd: number
  cursor: number
  cursorExact: Rational
  origin: number
  playing: boolean
  starting: boolean
  loopStart?: number
  repeats?: number
  auditionEnd?: Rational
  playAttempt: number
  frame?: number
}

const clock = (session: PreviewSession) => session.audio?.currentTime ?? performance.now() / 1000
const seekInputMax = (duration: number) => Math.max(0.01, duration)

function effectiveSubtitleCues(projection: TimelineProjection, plan: SemanticBatch | null | undefined, revisionId: string | undefined) {
  const edit = plan?.baseRevisionId === revisionId ? plan?.operations[0] : undefined
  const replacement = edit?.definitionId === 'timeline.subtitle.cue.set' || edit?.definitionId === 'timeline.subtitle.cue.remove'
    ? edit.parameters.cueId : null
  const cues = (projection.subtitles ?? []).filter(cue => cue.cueId !== replacement)
  if (edit?.definitionId === 'timeline.subtitle.cue.set') {
    const saved = projection.subtitles?.find(cue => cue.cueId === replacement)
    cues.push({ ...edit.parameters, animation: edit.parameters.animation ?? saved?.animation })
  }
  return { cues, replacement }
}

function nativeSeekInputEnd(duration: number) {
  // A range control can serialize its maximum with fewer digits than its max attribute.
  // Measure that serialization without touching the live slider or snapping nearby positions.
  const input = document.createElement('input')
  input.type = 'range'
  input.min = '0'
  input.max = String(seekInputMax(duration))
  input.step = 'any'
  input.value = input.max
  return input.valueAsNumber
}

function stopPlayback(session: PreviewSession) {
  session.repeats = undefined
  session.auditionEnd = undefined
  session.playing = false
  if (session.frame !== undefined) cancelAnimationFrame(session.frame)
  for (const media of session.videos.values()) media.pause()
  for (const { source } of session.scheduled) {
    source.stop()
    source.disconnect()
  }
  session.scheduled = []
}

function loadVideo(media: HTMLVideoElement, url: string, signal: AbortSignal) {
  return new Promise<void>((resolve, reject) => {
    media.addEventListener('loadeddata', () => resolve(), { once: true, signal })
    media.addEventListener('error', () => reject(new Error('A video source could not be decoded.')), { once: true, signal })
    signal.addEventListener('abort', () => reject(signal.reason), { once: true })
    media.src = url
    media.load()
  })
}

async function cueRetimedPicture(media: HTMLVideoElement, offset: number, signal: AbortSignal) {
  if (signal.aborted || Math.abs(media.currentTime - offset) <= 0.001) return
  await new Promise<void>((resolve, reject) => {
    const cleanup = () => {
      media.removeEventListener('seeked', seeked)
      media.removeEventListener('error', failed)
      signal.removeEventListener('abort', aborted)
    }
    const seeked = () => { cleanup(); resolve() }
    const failed = () => { cleanup(); reject(new Error('The retimed picture could not reach its source in-point.')) }
    const aborted = () => { cleanup(); reject(signal.reason) }
    media.addEventListener('seeked', seeked)
    media.addEventListener('error', failed)
    signal.addEventListener('abort', aborted, { once: true })
    media.currentTime = offset
  })
}

/** Playback derived from the exact canonical revision. */
/** RGB code values, brightness then contrast, followed by BT.601 luma saturation. */
function applyBasicVideoColor(samples: Uint8ClampedArray, effect: ProjectedVideoEffect) {
  const gain = 1 + effect.brightness
  const saturation = effect.grayscale ? 0 : effect.saturation
  const adjust = (channel: number) =>
    Math.min(255, Math.max(0, Math.round((channel * gain - 127.5) * effect.contrast + 127.5)))
  for (let offset = 0; offset < samples.length; offset += 4) {
    const red = adjust(samples[offset])
    const green = adjust(samples[offset + 1])
    const blue = adjust(samples[offset + 2])
    const luma = 0.299 * red + 0.587 * green + 0.114 * blue
    samples[offset] = luma + saturation * (red - luma)
    samples[offset + 1] = luma + saturation * (green - luma)
    samples[offset + 2] = luma + saturation * (blue - luma)
  }
}

export interface PreviewTransport {
  auditionRange?(start: Rational, end: Rational, loop: boolean): 'silent' | 'playing' | 'unavailable'
  captureCut?(clipId: string, revision: string, hash: string): Rational | null
  pause(): Rational
  seek(position: Rational): void
  play(): void
}

export interface ComparisonPreview {
  audioContext(): AudioContext
  onLoading(): void
  onPrepared(end: Rational | null): void
  onStarted(): void
  onCursor(position: Rational): void
  onEnd(): void
}

// Ordinary playback and original-only audition share the same balance law,
// channel order, session master, limiter and meter.
function connectMonitor(input: AudioNode, channels: number, pan: number, mixer: GainNode) {
  const audio = input.context
  const splitter = audio.createChannelSplitter(2)
  const merger = audio.createChannelMerger(2)
  const left = audio.createGain()
  const right = audio.createGain()
  left.gain.value = (1 - pan) / 2
  right.gain.value = (1 + pan) / 2
  input.connect(splitter)
  splitter.connect(left, 0)
  splitter.connect(right, Math.min(1, channels - 1))
  left.connect(merger, 0, 0)
  right.connect(merger, 0, 1)
  merger.connect(mixer)
  return () => merger.disconnect()
}

export function TimelineMediaPreview({ selects, pickRange, subtitleSearch, savedHash, fps = 24, cursorOnOpen, layerDraft, pictureDraft, spatialHost, spatialDraft, matchPlan, maskPlan, revisionId, tenantId, projectId, onTime, onStillPhotos, transportRef, comparison, suspended, opacityPreview, dissolvePlan, positionPreview, scalePreview, gainPreview, fadePreview, subtitlePlan, audioCrossfadePlan, voiceoverPlan, portraitPreview }: {
  selects?: SelectionScope
  pickRange?: (cue: RangeCue) => void
  subtitleSearch?: 'current' | 'denied' | 'stale'
  revisionId: string | undefined
  portraitPreview?: { revisionId: string; canonicalTimelineJson: string; kind?: "reveal" | "rate" | "hold" | "proposal" } | null
  tenantId: string | null
  projectId: string
  matchPlan?: SemanticBatch | null
  maskPlan?: SemanticBatch | null
  subtitlePlan?: SemanticBatch | null
  dissolvePlan?: SemanticBatch | null
  audioCrossfadePlan?: SemanticBatch | null
  voiceoverPlan?: SemanticBatch | null
  opacityPreview?: { revisionId: string; clipId: string; keys: import('./timeline-projection').OpacityKeys } | null
  positionPreview?: { revisionId: string; clipId: string; keys: readonly import('./timeline-projection').PositionKey[] } | null
  spatialHost?: React.RefObject<HTMLDivElement | null>
  layerDraft?: LayerDraft | null
  pictureDraft?: PictureDraft | null
  spatialDraft?: SpatialDraft | null
  scalePreview?: { revisionId: string; clipId: string; keys: readonly import('./timeline-projection').ScaleKey[] } | null
  gainPreview?: { revisionId: string; clipId: string; keys: readonly ScaleKey[] } | null
  fadePreview?: ({ revisionId: string; clipId: string } & Partial<ProjectedAudioFades>) | null
  fps?: number
  cursorOnOpen?: Rational
  onTime?: (time: number, exactTime: Rational) => void
  onStillPhotos?: (value: { tenantId: string; projectId: string; revisionId: string; clips: readonly string[]; pictureSizes?: Readonly<Record<string, [number, number]>>; audioStreamCounts: Readonly<Record<string, number>> }) => void
  savedHash?: string
  transportRef?: Ref<PreviewTransport>
  comparison?: ComparisonPreview
  suspended?: boolean
}) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const host = useRef<HTMLElement>(null)
  const cancelSelects = useRef<(() => void) | null>(null)
  const current = useRef<PreviewSession | null>(null)
  const draftSnapshot = portraitPreview?.revisionId === revisionId ? portraitPreview?.canonicalTimelineJson : undefined
  const lastCursor = useRef<{ revisionId: string | undefined; time: Rational } | null>(null)
  const reviewedMask = useRef(maskPlan)
  reviewedMask.current = maskPlan
  const rollPlan = useRef(matchPlan)
  rollPlan.current = matchPlan
  const dissolve = useRef(dissolvePlan)
  dissolve.current = dissolvePlan
  const transient = useRef(opacityPreview)
  transient.current = opacityPreview
  const positionDraft = useRef(positionPreview)
  positionDraft.current = positionPreview
  const pendingLayer = useRef(layerDraft)
  pendingLayer.current = layerDraft
  const motionDraft = useRef(pictureDraft)
  motionDraft.current = pictureDraft
  const spatial = useRef(spatialDraft)
  spatial.current = spatialDraft
  const scaleDraft = useRef(scalePreview)
  scaleDraft.current = scalePreview
  useEffect(() => { if (current.current?.projection) draw(current.current) }, [matchPlan, maskPlan, opacityPreview, dissolvePlan, positionPreview, scalePreview, spatialDraft, pictureDraft, layerDraft])
  useEffect(() => { if (current.current?.playing) pause() }, [matchPlan])
  const initialCursor = useRef(cursorOnOpen ?? ZERO)
  const [monitorTracks, setMonitorTracks] = useState<string[]>([])
  const monitor = useRef({ muted: new Set<string>(), solo: '' })
  const [, updateMonitor] = useState(0)
  function changeMonitor(id: string, solo: boolean) {
    const state = monitor.current
    const resume = current.current?.playing && !current.current.auditionEnd
    pause()
    if (solo) state.solo = state.solo === id ? '' : id
    else if (state.muted.has(id)) state.muted.delete(id)
    else state.muted.add(id)
    updateMonitor(n => n + 1)
    if (resume) void play(false)
  }
  function stepFrame(direction: number) {
    const at = pause()
    if (at && Number.isSafeInteger(fps) && fps > 0) seek(add(at, rational(BigInt(direction), BigInt(fps))))
  }
  const gainDraft = useRef(gainPreview)
  gainDraft.current = gainPreview
  const fadeDraft = useRef(fadePreview)
  fadeDraft.current = fadePreview
  useEffect(() => {
    const session = current.current
    if (!session?.playing || !session.audio) return
    const cursor = clockCursor(Math.max(0, session.audio.currentTime - session.origin))
    for (const item of session.scheduled) applyGainEnvelope(session, item, cursor)
  }, [gainPreview, fadePreview])
  function applyGainEnvelope(session: PreviewSession, item: ScheduledAudio, cursor: Rational) {
    const draft = gainDraft.current
    const keys = draft && draft.revisionId === session.revisionId && draft.clipId === item.clip.clipId
      ? draft.keys : item.clip.gainKeys
    const first = compare(cursor, item.clip.start) < 0 ? item.clip.start : cursor
    if (compare(first, item.playbackEnd) >= 0) return
    const when = session.origin + toSeconds(first)
    item.param.cancelScheduledValues(when)
    item.param.setValueAtTime(item.gain * scaleAt(keys, first), when)
    for (const key of keys ?? []) {
      if (compare(key.time, first) > 0) {
        item.param.linearRampToValueAtTime(item.gain * key.multiplierMicros / 1_000_000,
          session.origin + toSeconds(key.time))
      }
    }
    const requested = fadeDraft.current
    const edgeDraft = requested?.revisionId === session.revisionId && requested?.clipId === item.clip.clipId ? requested : undefined
    const fades = { fadeIn: edgeDraft?.fadeIn ?? item.clip.audioFades?.fadeIn ?? ZERO,
      fadeOut: edgeDraft?.fadeOut ?? item.clip.audioFades?.fadeOut ?? ZERO }
    // Multiplying two independent AudioParams gives the quadratic overlap,
    // including when a seek starts with both ramps already in progress.
    const at = (time: Rational) => session.origin + toSeconds(time)
    const schedule = (param: AudioParam, durations: ProjectedAudioFades, end: Rational) => {
      const edge = audioFadeEnvelope(durations, item.clip.start, end, first)
      param.cancelScheduledValues(when)
      param.setValueAtTime(edge.value, when)
      if (edge.attackEnd) param.linearRampToValueAtTime(1, at(edge.attackEnd))
      if (edge.releaseStart && (!edge.attackEnd || compare(edge.releaseStart, edge.attackEnd) > 0))
        param.setValueAtTime(1, at(edge.releaseStart))
      if (edge.releaseEnd) param.linearRampToValueAtTime(0, at(edge.releaseEnd))
    }
    schedule(item.authoredFade, fades, item.clip.end)
    schedule(item.transitionGain, item.transitionFades, item.playbackEnd)
  }
  // A changing audition changes source coverage as well as gain. Preserve
  // transport time and rebuild the scheduled sources on the same audio clock.
  useEffect(() => {
    const session = current.current
    if (!session?.playing || !session.audio) return
    const cursor = Math.min(session.duration, Math.max(session.cursor, clock(session) - session.origin))
    stopPlayback(session)
    session.cursor = cursor
    session.cursorExact = clockCursor(cursor)
    start(session)
  }, [audioCrossfadePlan])

  function reviewedRoll(session: PreviewSession) {
    const plan = rollPlan.current
    if (plan?.baseRevisionId !== session.revisionId) return undefined
    return plan?.operations.find(step => step.definitionId === 'timeline.clip.roll')?.parameters
  }

  function rolledClip(clip: ProjectedClip, roll: NonNullable<ReturnType<typeof reviewedRoll>>): ProjectedClip {
    const cut = parseRational(roll.cutTime)!
    if (clip.clipId === roll.leftClipId) return { ...clip, end: cut, sourceEnd: sourceTimeAt(clip, cut) }
    if (clip.clipId === roll.rightClipId) return { ...clip, start: cut, sourceStart: sourceTimeAt(clip, cut) }
    return clip
  }

  function activeAudioTransitions(session: PreviewSession): readonly ProjectedTransition[] {
    const saved = session.projection?.transitions ?? []
    const plan = audioCrossfadePlan
    if (!plan || plan.baseRevisionId !== session.revisionId) return saved
    const step = plan.operations[0]
    switch (step?.definitionId) {
      case 'timeline.transition.audio-crossfade.create':
        if (!('clipId' in step.target)) return saved
        return [...saved, { transitionId: step.parameters.transitionId, outgoingClipId: step.target.clipId,
          incomingClipId: step.parameters.incomingClipId, duration: parseRational(step.parameters.duration)!,
          outgoingHandle: true, audioCrossfade: true }]
      case 'timeline.transition.audio-crossfade.update':
        return saved.map(t => t.audioCrossfade && t.transitionId === step.target.transitionId
          ? { ...t, duration: parseRational(step.parameters.duration)! } : t)
      case 'timeline.transition.audio-crossfade.delete':
        return saved.filter(t => !t.audioCrossfade || t.transitionId !== step.target.transitionId)
      default:
        return saved
    }
  }
  const currentSubtitlePlan = useRef(subtitlePlan)
  currentSubtitlePlan.current = subtitlePlan
  const pendingSubtitle = useRef<{ plan: SemanticBatch; image: SubtitleBitmaps } | null>(null)
  const [cueTarget, setCueTarget] = useState<{ session: PreviewSession; width: number } | null>(null)
  useEffect(() => {
    const session = current.current
    const step = subtitlePlan?.baseRevisionId === revisionId ? subtitlePlan?.operations[0] : null
    if (session?.projection) refreshComposition(session)
    if (!tenantId || !subtitlePlan || step?.definitionId !== 'timeline.subtitle.cue.set'
        || !cueTarget || cueTarget.session !== session) return
    const controller = new AbortController()
    let bitmap: SubtitleBitmaps | null = null
    void loadSubtitle(tenantId, step.parameters, cueTarget.width, controller.signal).then(image => {
      if (controller.signal.aborted) { closeSubtitle(image); return }
      bitmap = image
      pendingSubtitle.current = { plan: subtitlePlan, image }
      if (current.current?.projection) draw(current.current)
    }).catch(error => {
      if (!controller.signal.aborted && current.current) fail(current.current, error)
    })
    return () => {
      controller.abort()
      if (bitmap) closeSubtitle(bitmap)
      if (pendingSubtitle.current?.plan === subtitlePlan) pendingSubtitle.current = null
    }
  }, [subtitlePlan, tenantId, projectId, revisionId, cueTarget])
  const timeCallback = useRef(onTime)
  timeCallback.current = onTime
  const stillCallback = useRef(onStillPhotos)
  stillCallback.current = onStillPhotos
  const comparisonRef = useRef(comparison)
  comparisonRef.current = comparison
  const suspendedRef = useRef(suspended)
  suspendedRef.current = suspended
  const [status, setStatus] = useState<PreviewStatus>('IDLE')
  const [audition, setAudition] = useState<'idle' | 'loading' | 'ready' | 'failed'>('idle')
  const auditionTransportReady = status === 'READY' || status === 'PLAYING' || status === 'PAUSED'

  useEffect(() => {
    const session = current.current
    if (!session?.audio || !auditionTransportReady) return
    const step = voiceoverPlan?.baseRevisionId === session.revisionId ? voiceoverPlan?.operations[0] : undefined
    const replacement = step?.definitionId === 'timeline.clip.voiceover.replace' && 'clipId' in step.target
      ? step : null

    const swap = (clip: AudioClip | undefined) => {
      const resume = session.playing
      if (resume) {
        session.cursor = Math.min(session.duration, Math.max(session.cursor, clock(session) - session.origin))
        session.cursorExact = clockCursor(session.cursor)
        stopPlayback(session)
      }
      session.voiceoverAudition = clip
      if (resume) start(session)
    }
    if (!replacement || !tenantId || !('clipId' in replacement.target)) {
      if (session.voiceoverAudition) swap(undefined)
      setAudition('idle')
      return
    }
    const clipId = replacement.target.clipId
    const saved = session.audioClips.find(item => item.clip.clipId === clipId)
    const sourceStart = parseRational(replacement.parameters.sourceStart)
    if (!saved || !sourceStart) return
    const controller = new AbortController()
    const audio = session.audio
    // Keep the saved transport and picture. Swap only this source after
    // decoding the server-previewed immutable pin.
    setAudition('loading')
    const prepare = async () => {
      const pin = replacement.parameters
      const media = await assetGateway.readSourceContent(tenantId, projectId, pin.artifactId, controller.signal)
      if (!media.ok) throw new Error(media.message)
      const buffer = await audio.decodeAudioData(await media.value.arrayBuffer())
      if (controller.signal.aborted || current.current !== session) return
      swap({ ...saved, buffer, clip: { ...saved.clip, artifactId: pin.artifactId, mediaStreamId: pin.mediaStreamId,
        contentDigest: pin.contentDigest, sourceStart,
        sourceEnd: add(sourceStart, subtract(saved.clip.end, saved.clip.start)) } })
      setAudition('ready')
    }
    void prepare().catch(() => {
      if (!controller.signal.aborted && current.current === session) {
        if (session.voiceoverAudition) swap(undefined)
        setAudition('failed')
      }
    })
    return () => controller.abort()
  }, [voiceoverPlan, auditionTransportReady, tenantId, projectId])

  const [duration, setDuration] = useState(0)
  const [time, setTime] = useState(0)
  const [exactSeek, setExactSeek] = useState('')
  const exactTarget = exactSeek.length <= 64 ? parseRational(exactSeek) ?? decimalCursor(exactSeek) : null
  const { t } = useTranslation()
  const [message, setMessage] = useState('')
  const [quality, setQuality] = useState<'original' | 'proxy'>('original')
  const [playingSources, setPlayingSources] = useState<string[]>([])
  const [hdPreview, setHdPreview] = useState(false)
  const [retry, setRetry] = useState(0)

  function publishTime(seconds: number, exactTime: Rational = ZERO) {
    setTime(seconds)
    timeCallback.current?.(seconds, exactTime)
  }

  function refreshComposition(session: PreviewSession) {
    if (!session.projection) return
    let end = timelineDuration(session.projection)
    for (const cue of effectiveSubtitleCues(session.projection, currentSubtitlePlan.current, session.revisionId).cues) {
      const cueEnd = parseRational(cue.end)!
      if (compare(cueEnd, end) > 0) end = cueEnd
    }
    session.end = end
    session.duration = toSeconds(end)
    session.seekInputEnd = nativeSeekInputEnd(session.duration)
    setDuration(session.duration)
    const clamped = compare(session.cursorExact, end) > 0
    if (session.playing && compare(session.cursorExact, end) >= 0) {
      stopPlayback(session)
      setStatus('PAUSED')
    }
    if (clamped) {
      session.cursor = session.duration
      session.cursorExact = end
      publishTime(session.cursor, session.cursorExact)
    }
    draw(session, clamped)
  }

  function fail(session: PreviewSession, error: unknown) {
    if (current.current !== session) return
    session.playAttempt++
    session.starting = false
    stopPlayback(session)
    if (host.current) host.current.dataset.audioRms = '0'
    session.cutReady = false
    setStatus('FAILED')
    comparisonRef.current?.onPrepared(null)
    setMessage(error instanceof Error ? error.message : 'Timeline media could not be played.')
  }

  async function loadSubtitle(tenant: string, cue: SubtitleCue, destinationWidth: number, signal: AbortSignal) {
    const { text, width, fontSize, fontProfile, selectedTextFade } = cue
    const selection = selectedTextFade && { start: selectedTextFade.start, end: selectedTextFade.end }
    const body = { text, width, fontSize, fontProfile: savedSubtitleFont(fontProfile), destinationWidth,
      ...(cue.fontRuns?.length ? { fontRuns: cue.fontRuns } : {}), ...(selection && { selection }) }
    const raster = async (input: typeof body & { paintSelected?: boolean }) =>
      createImageBitmap(await FormalRenderAPI.subtitleLayout(tenant, projectId, input, signal))
    const images: SubtitleBitmaps = { fixed: await raster(body) }
    try {
      if (selection) images.selected = await raster({ ...body, paintSelected: true })
      if (cue.decoration?.enabled) {
        const { assetId, placement } = cue.decoration
        const catalog = await FormalRenderAPI.listSubtitleDecorations(tenant, projectId, signal)
        const asset = catalog.find(item => item.id === assetId && item.placement === placement)
        if (!asset) throw new Error('Subtitle decoration is unavailable')
        const png = await FormalRenderAPI.subtitleDecorationRaster(tenant, projectId, asset.id, destinationWidth, signal)
        images.decoration = { image: await createImageBitmap(png),
          gap: Math.round(asset.gap * destinationWidth / asset.referenceWidth) }
      }
      return images
    } catch (error) {
      closeSubtitle(images)
      throw error
    }
  }

  function draw(session: PreviewSession, forceSeek = false) {
    const target = canvas.current
    if (!target) return
    const raster = previewRaster(session.projection?.compositionAspectRatio ?? DEFAULT_COMPOSITION_ASPECT, hdPreview)
    if (!raster) return
    const { width, height } = raster
    // Keep the hit surface the same size as the raster, including portrait projects.
    if (!comparison && target.parentElement) {
      const limit = `min(480px, ${42 * width / height}vh)`
      if (target.parentElement.style.maxWidth !== limit) target.parentElement.style.maxWidth = limit
    }
    if (target.width !== width || target.height !== height) {
      target.width = width
      target.height = height
    }
    const context = target.getContext('2d')
    if (!context) return
    const time = session.cursorExact
    if (host.current) host.current.dataset.previewCursor = formatRational(time)
    let projection = session.projection
    const roll = reviewedRoll(session)
    if (projection && roll) {
      const tracks = projection.tracks.map(track => track.trackId !== roll.trackId ? track : { ...track,
        clips: track.clips.map(clip => rolledClip(clip, roll)) })
      projection = { ...projection, tracks, clips: tracks.flatMap(t => t.clips) }
    }
    const plan = dissolve.current
    if (projection && plan && plan.baseRevisionId === revisionId) {
      let transitions = projection.transitions
      for (const step of plan.operations) {
        if ((step.definitionId === 'timeline.transition.cross-dissolve.create'
            || step.definitionId === 'timeline.transition.wipe-left-to-right.create'
            || step.definitionId === 'timeline.transition.horizontal-wipe.create'
            || step.definitionId === 'timeline.transition.vertical-wipe.create'
            || step.definitionId === 'timeline.transition.wipe-easing.create'
            || step.definitionId === 'timeline.transition.horizontal-push.create'
            || step.definitionId === 'timeline.transition.vertical-push.create') && 'clipId' in step.target) {
          const wipeDirection = (step.definitionId === 'timeline.transition.horizontal-wipe.create' || step.definitionId === 'timeline.transition.vertical-wipe.create' || step.definitionId === 'timeline.transition.wipe-easing.create') ? step.parameters.direction
            : step.definitionId === 'timeline.transition.wipe-left-to-right.create' ? 'LEFT_TO_RIGHT' : undefined
          transitions = [...transitions, { transitionId: step.parameters.transitionId, incomingClipId: step.parameters.incomingClipId,
            outgoingClipId: step.target.clipId, wipeDirection,
            pushDirection: (step.definitionId === 'timeline.transition.horizontal-push.create'
              || step.definitionId === 'timeline.transition.vertical-push.create') ? step.parameters.direction : undefined,
            wipeCurve: (step.definitionId === 'timeline.transition.wipe-easing.create'
              || step.definitionId === 'timeline.transition.horizontal-push.create'
              || step.definitionId === 'timeline.transition.vertical-push.create') ? step.parameters.curve : undefined,
            outgoingHandle: true, duration: parseRational(step.parameters.duration)! }]
        } else if (step.definitionId === 'timeline.transition.cross-dissolve.update' || step.definitionId === 'timeline.transition.wipe-left-to-right.update'
            || step.definitionId === 'timeline.transition.horizontal-wipe.update'
            || step.definitionId === 'timeline.transition.vertical-wipe.update'
            || step.definitionId === 'timeline.transition.wipe-easing.update'
            || step.definitionId === 'timeline.transition.horizontal-push.update'
            || step.definitionId === 'timeline.transition.vertical-push.update') {
          transitions = transitions.map(t => t.transitionId === step.target.transitionId
            ? { ...t, duration: step.parameters.duration ? parseRational(step.parameters.duration)! : t.duration,
              wipeDirection: (step.definitionId === 'timeline.transition.horizontal-wipe.update' || step.definitionId === 'timeline.transition.vertical-wipe.update'
                || step.definitionId === 'timeline.transition.wipe-easing.update') ? step.parameters.direction ?? t.wipeDirection : t.wipeDirection,
              pushDirection: (step.definitionId === 'timeline.transition.horizontal-push.update'
                || step.definitionId === 'timeline.transition.vertical-push.update') ? step.parameters.direction : t.pushDirection,
              wipeCurve: (step.definitionId === 'timeline.transition.wipe-easing.update'
                || step.definitionId === 'timeline.transition.horizontal-push.update'
                || step.definitionId === 'timeline.transition.vertical-push.update') ? step.parameters.curve : t.wipeCurve } : t)
        } else if (step.definitionId === 'timeline.transition.cross-dissolve.delete' || step.definitionId === 'timeline.transition.wipe-left-to-right.delete'
            || step.definitionId === 'timeline.transition.horizontal-wipe.delete'
            || step.definitionId === 'timeline.transition.vertical-wipe.delete'
            || step.definitionId === 'timeline.transition.wipe-easing.delete'
            || step.definitionId === 'timeline.transition.horizontal-push.delete'
            || step.definitionId === 'timeline.transition.vertical-push.delete') {
          transitions = transitions.filter(t => t.transitionId !== step.target.transitionId)
        }
      }
      projection = { ...projection, transitions }
    }
    const clips = projection ? activeClipsAt(projection, time) : []
    const wipeRegions = projection ? wipeRegionsAt(projection, time, width, height) : null
    const pushOffsets = projection ? pushOffsetsAt(projection, time, width, height) : null
    const top = clips.length ? clips[clips.length - 1] : null
    if (host.current) host.current.dataset.activeClip = top?.clipId ?? ''
    const activeIds = new Set(clips.map(clip => clip.clipId))
    const activeMedia = new Set<HTMLVideoElement>()
    for (const [clipId, media] of session.videos) {
      if (activeIds.has(clipId)) activeMedia.add(media)
    }
    for (const media of new Set(session.videos.values())) {
      if (!activeMedia.has(media) && !media.paused) media.pause()
    }
    const layerPlan = reviewedMask.current
    const layerStep = layerPlan?.baseRevisionId === session.revisionId ? layerPlan?.operations[0] : undefined
    const reviewedLayer = layerStep?.definitionId === 'timeline.clip.picture-layer.set' ? layerStep : null
    const layered = !!pendingLayer.current || !!reviewedLayer || clips.some(c => c.layer)
    context.fillStyle = '#000'
    if (layered) context.clearRect(0, 0, target.width, target.height)
    else context.fillRect(0, 0, target.width, target.height)
    const sampled = new Set<HTMLCanvasElement>()
    for (const clip of clips) {
      const media = session.videos['get'](clip.clipId)
      const photo = session.photos['get'](clip.clipId)
      if (!media && !photo) continue
      const shared = media && session.sharedFrames.find(frame => frame.media === media)?.surface
      const captured = shared && sampled.has(shared)
      if (media && !captured) {
        const offset = pictureSeek(clip, time, session.pictureOrigins.get(clip.artifactId))
        const forward = clip.direction === 'FORWARD' && !clip.freezePosition
        const rate = toSeconds(clip.rate)
        const retimedForward = forward && rate !== 1
        if (!forward && !media.paused) media.pause()
        const liveRetime = retimedForward && session.playing && !forceSeek
        const drift = (offset - media.currentTime) / rate
        const tolerance = !forward ? 0.0000001 : forceSeek || !session.playing ? 0.001 : liveRetime ? rate * 0.24 : 0.12
        if (Math.abs(media.currentTime - offset) > tolerance && (forward && !liveRetime || !media.seeking)) {
          media.currentTime = offset
        }
        if (liveRetime && !media.seeking) {
          // The sound is scheduled from the authored clock. Steer its silent
          // picture follower gently for clock skew instead of seeking every
          // frame and dropping the picture during a decoder round trip.
          const targetSpeed = rate * (1 + Math.max(-0.18, Math.min(0.18, drift * 4)))
          if (Math.abs(media.playbackRate - targetSpeed) > 0.01) media.playbackRate = targetSpeed
        }
        if (session.playing && forward && media.paused && !media.seeking) {
          if (!liveRetime) media.playbackRate = rate
          void media.play().catch(error => {
            if (session.playing && error.name !== 'AbortError') fail(session, error)
          })
        }
        if (media.readyState < 2 || media.seeking && forward) continue
      }
      const effect = clip.effect.enabled ? clip.effect : null
      const now = toSeconds(time)
      const clipStart = toSeconds(clip.start)
      const clipEnd = toSeconds(clip.end)
      const fadeIn = effect && effect.fadeInSeconds > 0
        ? Math.min(1, Math.max(0, (now - clipStart) / effect.fadeInSeconds)) : 1
      const fadeOut = effect && effect.fadeOutSeconds > 0
        ? Math.min(1, Math.max(0, (clipEnd - now) / effect.fadeOutSeconds)) : 1
      const transition = projection
        ? transitionForIncoming(projection, clip.clipId) : null
      const transitionAlpha = transition && !transition.wipeDirection && !transition.pushDirection
        ? Math.min(1, Math.max(0, (now - clipStart) / toSeconds(transition.duration))) : 1
      const edit = spatial.current
      const draft = edit && edit.revision === session.revisionId && edit.clipId === clip.clipId ? edit : null
      const pending = motionDraft.current
      const channels = pending?.revisionId === session.revisionId && pending?.clipId === clip.clipId ? pending.channels : clip.pictureChannels
      const baseTransform = draft?.transform ?? clip.transform
      const t = channels ? poseAtLocal(baseTransform, channels, subtract(time, clip.start)) : baseTransform
      const sourceWidth = session.displaySizes.get(clip.artifactId)?.[0] ?? photo?.width ?? media?.videoWidth
      const sourceHeight = session.displaySizes.get(clip.artifactId)?.[1] ?? photo?.height ?? media?.videoHeight
      if (!sourceWidth || !sourceHeight) {
        fail(session, new Error('Source video dimensions are unavailable.'))
        return
      }
      const zoom = scaleDraft.current
      const scale = channels ? 1 : scaleAt(zoom && zoom.revisionId === revisionId && zoom.clipId === clip.clipId ? zoom.keys : clip.scaleKeys, time)
      const maskBatch = reviewedMask.current
      const step = maskBatch?.baseRevisionId === session.revisionId ? maskBatch?.operations[0] : undefined
      const editLayer = reviewedLayer && 'clipId' in reviewedLayer.target && reviewedLayer.target.clipId === clip.clipId
        ? reviewedLayer.parameters : pendingLayer.current?.revision === session.revisionId && pendingLayer.current?.clipId === clip.clipId
          ? pendingLayer.current.edit : undefined
      const layer: Layer = editLayer ? applyLayer(clip.layer ?? normalLayer, editLayer) : clip.layer ?? normalLayer
      const mask = editLayer?.mask ? undefined : step?.definitionId === 'timeline.clip.mask.set' && 'clipId' in step.target && step.target.clipId === clip.clipId
        ? sourceMask(step.parameters) : clip.mask
      const adjustColor = effect && (effect.brightness !== 0 || effect.contrast !== 1
        || effect.saturation !== 1 || effect.grayscale)
      // A playing HTMLVideoElement can advance between drawImage calls. Freeze one decoded
      // sample per paint so every coincident layer really reads the same picture.
      if (shared && !captured) {
        if (shared.width !== sourceWidth || shared.height !== sourceHeight) {
          shared.width = sourceWidth
          shared.height = sourceHeight
        }
        const sampleContext = shared.getContext('2d')
        if (!sampleContext) { fail(session, new Error('Shared preview frame is unavailable.')); return }
        sampleContext.clearRect(0, 0, sourceWidth, sourceHeight)
        sampleContext.drawImage(media!, 0, 0, sourceWidth, sourceHeight)
        sampled.add(shared)
      }
      let sample: CanvasImageSource = photo ?? shared ?? media!
      const blur = effect?.blurRadiusPixels ?? 0
      if (mask || layer.mask || adjustColor || blur || media && !shared && (media.videoWidth !== sourceWidth || media.videoHeight !== sourceHeight)) {
        const surface = session.sourceSurface ??= document.createElement('canvas')
        if (surface.width !== sourceWidth || surface.height !== sourceHeight) {
          surface.width = sourceWidth
          surface.height = sourceHeight
        }
        const sourceContext = surface.getContext('2d', { willReadFrequently: true })
        if (!sourceContext) { fail(session, new Error('Preview source surface unavailable.')); return }
        sourceContext.clearRect(0, 0, sourceWidth, sourceHeight)
        sourceContext.drawImage(sample, 0, 0, sourceWidth, sourceHeight)
        const clipTime = subtract(time, clip.start)
        const feather = mask && sourceFeatherColumns(mask, clipTime, sourceWidth)
        if (adjustColor || blur || feather || layer.mask) {
          const frame = sourceContext.getImageData(0, 0, sourceWidth, sourceHeight)
          if (adjustColor) applyBasicVideoColor(frame.data, effect)
          if (blur) applySourceBoxBlur(frame.data, sourceWidth, sourceHeight, blur)
          if (layer.mask) applyShape(frame.data, sourceWidth, sourceHeight, maskAt(layer.mask,
            editLayer?.mask && editLayer.mask.shape !== clip.layer?.mask?.shape ? {} : channels ?? {}, clipTime))
          if (feather) {
            for (let offset = 3; offset < frame.data.length;) {
              for (const coverage of feather) {
                frame.data[offset] = Math.floor((frame.data[offset] * coverage + 127) / 255)
                offset += 4
              }
            }
          }
          sourceContext.putImageData(frame, 0, 0)
        }
        if (mask && !feather) {
          const columns = retainedSourceColumns(mask, clipTime, sourceWidth)
          sourceContext.clearRect(columns, 0, sourceWidth - columns, sourceHeight)
        }
        sample = surface
      }
      context.save()
      const region = wipeRegions?.[clip.clipId]
      if (region) {
        context.beginPath()
        context.rect(region.x, region.y, region.width, region.height)
        context.clip()
      }
      const override = transient.current
      const keys = override && override.revisionId === revisionId && override.clipId === clip.clipId ? override.keys : clip.opacityKeys
      let opacity = t.opacity
      if (keys && !channels) {
        const samples = [{ time: keys.firstTime, value: keys.firstValue }, ...(keys.interiorKeys ?? []),
          { time: keys.lastTime, value: keys.lastValue }]
        const next = samples.findIndex(k => compare(time, k.time) <= 0)
        const right = samples[next < 0 ? samples.length - 1 : next], left = next > 0 ? samples[next - 1] : right
        opacity = left === right ? right.value : left.value + (right.value - left.value)
          * toSeconds(subtract(time, left.time)) / toSeconds(subtract(right.time, left.time))
      }
      if (layer.blend !== 'NORMAL') context.globalCompositeOperation = layer.blend === 'SCREEN' ? 'screen' : 'multiply'
      context.globalAlpha = opacity * fadeIn * fadeOut * transitionAlpha
      const preview = positionDraft.current
      const positions = preview && preview.revisionId === revisionId && preview.clipId === clip.clipId ? preview.keys : draft?.positions ?? clip.positionKeys
      const { positionX, positionY } = channels ? t : positionAt(positions, time, t)
      const pushOffset = pushOffsets?.[clip.clipId]
      drawSpatialPicture(context, sample, sourceWidth, sourceHeight, { ...t, positionX, positionY },
        target.width, target.height, scale, pushOffset)
      context.restore()
    }
    if (layered) {
      context.save()
      context.globalCompositeOperation = 'destination-over'
      context.fillStyle = '#000'
      context.fillRect(0, 0, target.width, target.height)
      context.restore()
    }
    const cuePlan = currentSubtitlePlan.current
    const { cues, replacement } = projection ? effectiveSubtitleCues(projection, cuePlan, session.revisionId)
      : { cues: [], replacement: null }
    const visibleCues: string[] = []
    const visibleDecorations: string[] = []
    for (const cue of cues.sort((a,b) => a.cueId < b.cueId ? -1 : a.cueId === b.cueId ? 0 : 1)) {
      const pose = subtitlePose(cue, time)
      const image = cue.cueId === replacement
        ? (pendingSubtitle.current?.plan === cuePlan ? pendingSubtitle.current?.image : null)
        : session.subtitleBlocks.get(cue.cueId)
      if (!pose || !image) continue
      const x = pose.x * target.width, y = pose.y * target.height
      const moving = cue.keys.some(key => key.xMicros !== cue.keys[0].xMicros || key.yMicros !== cue.keys[0].yMicros)
      context.save()
      context.globalAlpha = pose.alpha
      const sliding = cue.animation?.entrance === 'SLIDE_UP'
      // Static placement retains the existing integer anchor, with a fractional slide on top.
      const rest = sliding && !moving ? subtitlePose({ ...cue, animation: undefined }, time)! : null
      context.translate(moving ? x : Math.round(x), rest
        ? Math.round(rest.y * target.height) + (pose.y - rest.y) * target.height : moving ? y : Math.round(y))
      const decoration = decorationVisible(cue, time) ? image.decoration : undefined
      const composedDecoration = subtitleAnimationActive(cue.animation) ? decoration : undefined
      const decorationX = image.fixed.width + (decoration?.gap ?? 0)
      if (image.selected || composedDecoration) {
        const surface = session.subtitleSurface ??= document.createElement('canvas')
        const width = composedDecoration ? Math.max(image.fixed.width, decorationX + composedDecoration.image.width) : image.fixed.width
        const height = Math.max(image.fixed.height, composedDecoration?.image.height ?? 0)
        if (surface.width !== width || surface.height !== height) {
          surface.width = width
          surface.height = height
        }
        const layers = surface.getContext('2d')!
        layers.globalAlpha = 1
        layers.clearRect(0, 0, surface.width, surface.height)
        layers.drawImage(image.fixed, 0, 0)
        if (image.selected) {
          layers.globalAlpha = selectedTextAlpha(cue, time)
          layers.drawImage(image.selected, 0, 0)
          layers.globalAlpha = 1
        }
        if (composedDecoration) layers.drawImage(composedDecoration.image, decorationX, 0)
        context.drawImage(surface, 0, 0)
      } else {
        context.drawImage(image.fixed, 0, 0)
      }
      if (decoration) {
        if (!composedDecoration) context.drawImage(decoration.image, decorationX, 0)
        visibleDecorations.push(cue.cueId)
      }
      context.restore()
      visibleCues.push(cue.cueId)
    }
    context.globalAlpha = 1
    if (host.current) {
      host.current.dataset.activeSubtitles = visibleCues.join(',')
      host.current.dataset.activeDecorations = visibleDecorations.join(',')
    }
  }

  const generation = useMemo(() => ({}), [projectId, retry, revisionId, tenantId, draftSnapshot, hdPreview, quality, savedHash])
  useEffect(() => {
    const resumeAt = lastCursor.current?.revisionId === revisionId ? lastCursor.current?.time ?? ZERO : initialCursor.current
    const session: PreviewSession = {
      generation, revisionId, controller: new AbortController(), urls: [], pictureOrigins: new Map(), displaySizes: new Map(), videos: new Map(), sharedFrames: [], photos: new Map(), subtitleBlocks: new Map(), audioClips: [], scheduled: [],
      duration: 0, end: ZERO, seekInputEnd: 0, cursor: toSeconds(resumeAt), cursorExact: resumeAt, origin: 0, playing: false, starting: false, playAttempt: 0,
    }
    current.current = session
    setCueTarget(null)
    const signal = session.controller.signal
    publishTime(session.cursor, resumeAt)
    setDuration(0)
    setPlayingSources([])
    setMessage('')
    draw(session)
    if (host.current) host.current.dataset.audioRms = '0'
    const sharedAudio = comparisonRef.current?.audioContext

    async function prepare(revision: string, tenant: string) {
      setStatus('PREPARING')
      comparisonRef.current?.onLoading()
      try {
        const sourceJson = draftSnapshot ?? (await FormalRenderAPI.snapshot(projectId, revision, signal)).canonicalTimelineJson
        if (signal.aborted) return
        session.verified = !!savedHash && !draftSnapshot && await verifySavedSnapshotContent(sourceJson,savedHash).catch(() => false)
        if (signal.aborted) return
        const projection = projectSnapshotJson(sourceJson)
        const raster = previewRaster(projection.compositionAspectRatio, hdPreview)
        if (!raster) {
          throw new Error('No supported preview raster exactly matches the authored composition aspect ratio.')
        }
        setCueTarget({ session, width: raster.width })
        for (const cue of projection.subtitles ?? []) {
          const bitmap = await loadSubtitle(tenant, cue, raster.width, signal)
          if (signal.aborted) { closeSubtitle(bitmap); return }
          session.subtitleBlocks.set(cue.cueId, bitmap)
        }
        const audioTracks = projection.tracks.filter(track => track.type === 'AUDIO')
        const videoTracks = projection.tracks.filter(track => track.type === 'VIDEO')
        const videoClips = videoTracks.flatMap(track => track.clips)
        // Embedded video audio participates only through an explicit canonical
        // AudioRoute. A second video track never implicitly adds its audio.
        const routedVideoClips = videoClips.filter(clip => {
          const route = audioRouteFor(projection, clip.trackId, clip.clipId)
          return route !== null && !clip.freezePosition && !(clip.direction === 'REVERSE' && route.mute)
        })
        // Embedded video audio is opt-in through an explicit canonical AudioRoute.
        // No video-track-count heuristic silently adds or drops audio.
        const independentAudio = audioTracks.flatMap(track => track.clips)
        const audioClips = [...independentAudio, ...routedVideoClips]
        const scopedSources = projection.clips.length ? await assetGateway.listSourcePins(tenant, validateProjectId(projectId), signal) : null
        if (signal.aborted) return
        if (scopedSources && !scopedSources.ok) throw new Error(scopedSources.message)
        const verifiedSources = new Map(scopedSources?.value.map(source => [String(source.artifactId), source]))
        const audioStreamCounts: Record<string, number> = Object.create(null)
        for (const track of projection.tracks) {
          for (const clip of track.clips) {
            const source = verifiedSources.get(clip.artifactId)
            const selected = source?.streams.filter(stream => stream.kind === track.type)
            if (!source || source.contentDigest !== clip.contentDigest || selected?.length !== 1
                || selected[0].streamId !== clip.mediaStreamId) {
              throw new Error('Preview does not support the selected source stream for ' + clip.clipId)
            }
            if (track.type === 'VIDEO') {
              audioStreamCounts[clip.clipId] = source.streams.filter(stream => stream.kind === 'AUDIO').length
              const grid = selected[0].displayGrid
              if (grid) session.displaySizes.set(clip.artifactId, [grid.width, grid.height])
            }
          }
        }
        for (const clip of audioClips) {
          const streams = verifiedSources.get(clip.artifactId)?.streams.filter(stream => stream.kind === 'AUDIO')
          if (streams?.length !== 1 || (independentAudio.includes(clip) && (clip.direction !== 'FORWARD'
              || clip.freezePosition || clip.rate.numerator !== clip.rate.denominator))) {
            throw new Error('Preview does not support the selected audio stream or mapping for ' + clip.clipId)
          }
        }
        // Older source records can predate the display observation. Resolve only
        // selected video streams, once per artifact, through the pinned inspection.
        for (const id of new Set(videoClips.map(c => c.artifactId))) {
          const source = verifiedSources.get(id)!
          const stream = source.streams.find(s => s.kind === 'VIDEO')
          if (!stream || stream.stillImageAspect || session.displaySizes.has(id)) continue
          try {
            const inspected = await inspectSource({ tenant, project: projectId, artifactId: id,
              streamId: stream.streamId, contentDigest: source.contentDigest }, signal)
            if (signal.aborted) return
            const observed = inspected.observation
            if (inspected.spatialEditing && observed?.displayWidth && observed.displayHeight)
              session.displaySizes.set(id, [observed.displayWidth, observed.displayHeight])
          } catch (error) {
            if (signal.aborted) return
            // Older flat playback can still read its original while inspection is
            // unavailable. A source-space edit requires the pinned grid.
            if (videoClips.some(clip => clip.artifactId === id && (clip.mask || clip.layer?.mask
                || clip.transform.cropLeft !== 0 || clip.transform.cropRight !== 1
                || clip.transform.cropTop !== 0 || clip.transform.cropBottom !== 1))) throw error
          }
        }
        const playback = new Map<string, Blob>()
        const descriptions = new Map<string, string>()
        if (quality === 'proxy') {
          for (const id of new Set(videoClips.map(c => c.artifactId))) {
            const source = verifiedSources.get(id)!
            const stream = source.streams.find(s => s.kind === 'VIDEO')
            if (!stream || stream.stillImageAspect) continue
            const pin = { tenant, project: projectId, artifactId: id, streamId: stream.streamId, contentDigest: source.contentDigest }
            try {
              const view = await discoverRepresentation(pin, signal)
              if (signal.aborted) return
              if (view.state !== 'COMPLETED') throw new Error(view.reason ?? view.state.toLowerCase())
              const origin = parseRational(view.sourcePlaybackStart)
              if (!origin || !view.displayWidth || !view.displayHeight) throw new Error('source mapping unavailable')
              const grid = session.displaySizes.get(id)
              if (grid && (view.displayWidth !== grid[0] || view.displayHeight !== grid[1]))
                throw new Error('proxy geometry differs from the pinned source')
              const bytes = await representationBytes(pin, view, signal)
              if (signal.aborted) return
              playback.set(id, bytes)
              session.pictureOrigins.set(id, origin)
              session.displaySizes.set(id, [view.displayWidth,view.displayHeight])
              descriptions.set(id, source.name + ' · Editing proxy ' + view.width + '×' + view.height + ' · generation ' + view.generation)
            } catch (error) {
              if (signal.aborted) return
              descriptions.set(id, source.name + ' · Original fallback · ' + (error instanceof Error ? error.message : 'proxy unavailable'))
            }
          }
        }
        const artifacts = new Set([...videoClips.filter(c => !playback.has(c.artifactId)), ...audioClips].map(clip => clip.artifactId))
        const blobs = new Map<string, Blob>()
        for (const id of artifacts) {
          if (!id) throw new Error('A Timeline clip has no source Artifact.')
          const result = await assetGateway.readSourceContent(tenant, projectId, id, signal)
          if (signal.aborted) return
          if (!result.ok) throw new Error(result.message)
          blobs.set(id, result.value)
        }
        const videoUrls = new Map<string, Promise<string | null>>()
        const identicalPictures: Record<string, Promise<HTMLVideoElement | null> | undefined> = Object.create(null)
        const videosReady = videoClips.map(async clip => {
          const blob = playback.get(clip.artifactId) ?? blobs['get'](clip.artifactId)!
          const stream = verifiedSources.get(clip.artifactId)?.streams.find(item => item.streamId === clip.mediaStreamId)
          if (stream?.stillImageAspect) {
            if (blob.type !== 'image/jpeg') throw new Error('Still-photo content did not match the verified JPEG pin.')
            const photo = await createImageBitmap(blob, { imageOrientation: 'none' })
            if (signal.aborted) { photo.close(); return }
            session.photos.set(clip.clipId, photo)
            return
          }
          let preparingUrl = videoUrls.get(clip.artifactId)
          if (!preparingUrl) {
            preparingUrl = avcPreviewBlob(blob).then(prepared => {
              if (signal.aborted) return null
              const url = URL.createObjectURL(prepared)
              session.urls.push(url)
              return url
            })
            videoUrls.set(clip.artifactId, preparingUrl)
          }
          const url = await preparingUrl
          if (!url || signal.aborted) return
          // Identical pins and clocks share a playback element, but keep separate picture operations.
          const key = [clip.artifactId, clip.mediaStreamId, clip.direction, formatRational(clip.rate),
            clip.freezePosition ? formatRational(clip.freezePosition) : '',
            formatRational(clip.start), formatRational(clip.end),
            formatRational(clip.sourceStart), formatRational(clip.sourceEnd)].join('\n')
          let ready = identicalPictures[key]
          const sharesPlayback = !!ready
          if (!ready) {
            const media = document.createElement('video')
            media.preload = 'auto'
            media.playsInline = true
            media.muted = true
            media.addEventListener('seeked', () => { if (!session.playing) draw(session) }, { signal })
            media.addEventListener('error', () => fail(session, new Error('A video source became unavailable.')), { signal })
            session.videos.set(clip.clipId, media)
            ready = loadVideo(media, url, signal).then(async () => {
              if (clip.freezePosition || clip.direction === 'REVERSE' || clip.rate.numerator !== clip.rate.denominator) {
                // Do not spend the first active frames seeking from source zero.
                // The first decoded picture and the scheduled sound share the trim in-point.
                await cueRetimedPicture(media, pictureSeek(clip, clip.start, session.pictureOrigins.get(clip.artifactId)), signal)
              }
              if (clip.freezePosition && !signal.aborted) {
                // Derive a single stable picture from this pinned source and
                // clock. Repeated media seeks can invalidate the decoded frame.
                const held = await createImageBitmap(media)
                if (signal.aborted) held.close()
                else session.photos.set(clip.clipId, held)
                session.videos.delete(clip.clipId)
                media.removeAttribute('src')
                media.load()
                return null
              }
              return signal.aborted ? null : media
            })
            identicalPictures[key] = ready
          }
          const media = await ready
          if (media && !signal.aborted) {
            session.videos.set(clip.clipId, media)
            if (sharesPlayback && !session.sharedFrames.some(frame => frame.media === media)) {
              session.sharedFrames.push({ media, surface: document.createElement('canvas') })
            }
          }
        })
        await Promise.all(videosReady)
        if (signal.aborted) return
        for (const clip of videoClips) {
          if (playback.has(clip.artifactId)) continue
          const media = session.videos.get(clip.clipId)
          const photo = session.photos.get(clip.clipId)
          const previous = descriptions.get(clip.artifactId) ?? (verifiedSources.get(clip.artifactId)!.name + ' · Original')
          if (!previous.includes('×')) descriptions.set(clip.artifactId, previous + ' · ' + (photo?.width ?? media?.videoWidth) + '×' + (photo?.height ?? media?.videoHeight))
        }
        setPlayingSources([...descriptions.values()])
        stillCallback.current?.({ tenantId: tenant, projectId, revisionId: revision,
          clips: videoClips.filter(clip => !clip.freezePosition && session.photos.has(clip.clipId)).map(clip => clip.clipId),
          pictureSizes: Object.fromEntries(videoClips.map(c => {
            const still = session.photos.get(c.clipId), video = session.videos.get(c.clipId)
            return [c.clipId, session.displaySizes.get(c.artifactId) ?? [still?.width ?? video?.videoWidth ?? 0, still?.height ?? video?.videoHeight ?? 0]]
          })), audioStreamCounts })
        if (audioClips.length) {
          const context = sharedAudio ? sharedAudio() : new AudioContext({ sampleRate: 48_000 })
          session.audio = context
          const mixer = context.createGain()
          mixer.gain.value = 0.5
          mixer.channelCount = 2
          mixer.channelCountMode = 'explicit'
          const limiter = context.createWaveShaper()
          limiter.curve = new Float32Array([-1, 1])
          const analyser = context.createAnalyser()
          analyser.fftSize = 4096
          mixer.connect(limiter).connect(analyser).connect(context.destination)
          session.mixer = mixer
          session.analyser = analyser
          session.output = analyser
          const buffers = new Map<string, AudioBuffer>()
          for (const clip of audioClips) {
            const reverse = clip.direction === 'REVERSE'
            const facts = verifiedSources.get(clip.artifactId)?.streams.find(s => s.kind === 'AUDIO')
            const nativeRate = facts?.nativeSampleRate
            const origin = parseRational(facts?.playbackStart) ?? await pcmOrigin(blobs.get(clip.artifactId)!, nativeRate)
            if (signal.aborted) return
            const key = [clip.artifactId, reverse ? nativeRate : 'output'].join(':')
            let buffer = buffers.get(key)
            if (!buffer) {
              if (reverse && (!nativeRate || !origin || nativeRate < 8000 || nativeRate > 96000)) {
                throw new Error('Reverse sound needs a verified native audio clock from 8 to 96 kHz. Reimport this source or mute it.')
              }
              const decoder = reverse ? new OfflineAudioContext(2, 1, nativeRate!) : context
              buffer = await decoder.decodeAudioData(await blobs.get(clip.artifactId)!.arrayBuffer())
              if (signal.aborted) return
              buffers.set(key, buffer)
            }
            if (reverse) buffer = reverseNativeTrim(context, buffer, clip, origin!)
            const route = audioRouteFor(projection, clip.trackId, clip.clipId)
            session.audioClips.push({ clip, buffer, origin: reverse ? ZERO : origin ?? undefined,
              gain: route?.gain ?? 1, mute: route?.mute ?? false, pan: route?.pan ?? 0 })
          }
        }
        session.projection = projection
        setMonitorTracks([...new Set(session.audioClips.map(item => item.clip.trackId))])
        refreshComposition(session)
        session.cutReady = true
        setStatus('READY')
        comparisonRef.current?.onPrepared(session.end)
      } catch (error) {
        if (!signal.aborted) fail(session, error)
      }
    }

    if (revisionId && tenantId) void prepare(revisionId, tenantId)
    else setStatus('IDLE')
    return () => {
      lastCursor.current = { revisionId: session.revisionId, time: session.cursorExact }
      session.controller.abort()
      stopPlayback(session)
      for (const media of new Set(session.videos.values())) {
        media.removeAttribute('src')
        media.load()
      }
      for (const bitmap of session.subtitleBlocks.values()) closeSubtitle(bitmap)
      for (const photo of session.photos.values()) photo.close()
      for (const url of session.urls) URL.revokeObjectURL(url)
      if (sharedAudio) session.output?.disconnect()
      else if (session.audio) void session.audio.close()
      current.current = null
    }
  }, [generation])

  function start(session: PreviewSession) {
    const now = clock(session)
    // Schedule both sources and their automation on one future render quantum.
    // Starting at currentTime can lose the first samples while constructing the second route.
    const boundary = session.auditionEnd ?? session.end
    const passes = session.repeats ?? 1
    const entry = session.cursor
    session.loopStart = entry
    const period = toSeconds(boundary) - entry
    const lead = session.audio ? 2048 / session.audio.sampleRate : 0
    session.origin = now + lead - session.cursor
    session.playing = true
    const audio = session.audio
    if (audio && session.mixer) {
      const transitions = activeAudioTransitions(session)
      const origin = session.origin
      // Schedule all passes on the same clock. Decoder seeks and RAF cannot move the seam.
      for (let pass = 0; pass < passes; pass++) {
        session.origin = origin + period * pass
        for (const saved of session.audioClips) {
          const replacement = session.voiceoverAudition
          const item = replacement?.clip.clipId === saved.clip.clipId ? replacement : saved
          const { buffer, gain, mute, pan } = item
          const roll = reviewedRoll(session)
          const clip = roll ? rolledClip(item.clip, roll) : item.clip
          if (mute || monitor.current.muted.has(clip.trackId) ||
            (monitor.current.solo && monitor.current.solo !== clip.trackId)) continue
          const { end: playbackEnd, transitionFades } = audioCrossfadePlacement(clip, transitions)
          const clipStart = toSeconds(clip.start)
          const start = Math.max(session.cursor, clipStart)
          const duration = Math.min(toSeconds(playbackEnd), toSeconds(boundary)) - start
          if (duration <= 0) continue
          const source = audio.createBufferSource()
          source.buffer = buffer
          const speed = toSeconds(clip.rate)
          source.playbackRate.value = speed
          const level = audio.createGain()
          level.gain.value = gain
          const authoredFade = audio.createGain()
          const transitionGain = audio.createGain()
          const scheduled = { source, param: level.gain, authoredFade: authoredFade.gain,
            transitionGain: transitionGain.gain, transitionFades, playbackEnd, clip, gain }
          applyGainEnvelope(session, scheduled, session.cursorExact)
          source.connect(level).connect(authoredFade).connect(transitionGain)
          connectMonitor(transitionGain,buffer.numberOfChannels,pan,session.mixer)
          // Web Audio takes offset and duration in source-buffer seconds, not timeline seconds.
          const inPoint = clip.direction === 'REVERSE' ? 0 : toSeconds(subtract(clip.sourceStart, item.origin ?? ZERO))
          const offset = inPoint + (start - clipStart) * speed
          const skip = Math.max(0, -offset)
          // Both edge samples belong to the interval on their right. Quantize only
          // buffer reads. Each pass still begins on the original project clock.
          const sample = (time: number) => session.repeats
            ? Math.ceil(time * buffer.sampleRate - 1e-8) / buffer.sampleRate : time
          const first = sample(offset + skip)
          const limit = sample(offset + duration * speed)
          if (limit > first && first < buffer.duration) {
            source.start(session.origin + start + skip / speed, first, limit - first)
            session.scheduled.push(scheduled)
          } else source.disconnect()
        }
      }
      session.origin = origin
    }
    const samples = session.analyser ? new Float32Array(session.analyser.fftSize) : null
    const advance = () => {
      if (!session.playing) return
      const running = Math.max(0, clock(session) - session.origin - entry)
      const pass = passes > 1 ? Math.min(passes - 1, Math.floor(running / period)) : 0
      const elapsed = entry + (running - pass * period)
      const exact = clockCursor(elapsed)
      const reachedEnd = compare(exact, boundary) >= 0
      session.cursorExact = reachedEnd ? boundary : exact
      session.cursor = reachedEnd ? toSeconds(boundary) : elapsed
      publishTime(session.cursor, session.cursorExact)
      draw(session)
      comparisonRef.current?.onCursor(session.cursorExact)
      if (samples && host.current && session.analyser) {
        session.analyser.getFloatTimeDomainData(samples)
        let energy = 0
        for (const sample of samples) energy += sample * sample
        host.current.dataset.audioRms = Math.sqrt(energy / samples.length).toFixed(4)
      }
      if (reachedEnd) {
        stopPlayback(session)
        setStatus('PAUSED')
        comparisonRef.current?.onEnd()
      } else {
        session.frame = requestAnimationFrame(advance)
      }
    }
    setStatus('PLAYING')
    session.frame = requestAnimationFrame(advance)
    comparisonRef.current?.onStarted()
  }

  function pause(): Rational {
    cancelSelects.current?.()
    const session = current.current
    if (!session) return ZERO
    session.playAttempt++
    session.starting = false
    if (session.playing) {
      const start = session.loopStart ?? 0
      const elapsed = Math.max(0, clock(session) - session.origin - start)
      const span = toSeconds(session.auditionEnd ?? session.end) - start
      const looping = session.repeats && session.repeats > 1 && elapsed < session.repeats * span
      const now = clockCursor(start + (looping ? elapsed % span : elapsed))
      const boundary = session.auditionEnd ?? session.end
      session.cursorExact = compare(now, boundary) < 0 ? now : boundary
      session.cursor = toSeconds(session.cursorExact)
      stopPlayback(session)
      publishTime(session.cursor, session.cursorExact)
      draw(session, true)
      if (host.current) host.current.dataset.audioRms = '0'
      setStatus('PAUSED')
    }
    session.auditionEnd = undefined
    session.repeats = undefined
    return session.cursorExact
  }

  async function play(resetOnEnd: boolean) {
    cancelSelects.current?.()
    const session = current.current
    if (!session?.duration || session.playing || session.starting || suspendedRef.current) return
    if (!resetOnEnd && compare(session.cursorExact, session.end) >= 0) return
    const attempt = ++session.playAttempt
    session.starting = true
    try {
      if (session.audio) await session.audio.resume()
      if (session.auditionEnd) {
        const deadline = performance.now() + 5000
        while ([...session.videos.values()].some(media => media.seeking)) {
          if (current.current !== session || session.playAttempt !== attempt || session.controller.signal.aborted) return
          if (performance.now() >= deadline) throw Error(t('timeline.dialogue.blocked'))
          await new Promise(resolve => setTimeout(resolve, 16))
        }
      }
      if (current.current !== session || session.playAttempt !== attempt || suspendedRef.current) return
      if (compare(session.cursorExact, session.end) >= 0) {
        if (!resetOnEnd) return
        session.cursorExact = ZERO
        session.cursor = 0
        publishTime(0)
        draw(session, true)
      }
      start(session)
    } catch (error) {
      if (session.playAttempt === attempt) fail(session, session.auditionEnd ? Error(t('timeline.dialogue.blocked')) : error)
    } finally {
      if (session.playAttempt === attempt) session.starting = false
    }
  }

  function toggle() {
    if (current.current?.playing || current.current?.starting) pause()
    else void play(true)
  }

  const issued = useRef<PreviewTransport | null>(null)
  useImperativeHandle(transportRef, () => {
    const handle: PreviewTransport = {
      pause, seek, play: () => { void play(false) },
      auditionRange(from, until, loop) {
        const session = current.current
        if (issued.current !== handle || !session || !searchable || document.hidden ||
          session.generation !== generation || session.controller.signal.aborted || compare(from, until) >= 0 ||
          compare(from, ZERO) < 0 || compare(until, session.end) > 0) return 'unavailable'
        pause()
        seek(from)
        if (session.audioClips.some(({ origin, clip, mute }) => !origin && !mute &&
            compare(clip.start, until) < 0 && compare(clip.end, from) > 0)) return 'unavailable'
        session.repeats = loop ? 3 : 1
        session.auditionEnd = until
        void play(false)
        return audible(session, from, until) ? 'playing' : 'silent'
      },
      captureCut(clip, revision, hash) {
        const session = current.current
        if (issued.current !== handle || !host.current?.isConnected || !session?.cutReady || !session.verified || !session.projection
            || session.generation !== generation || session.controller.signal.aborted || session.starting
            || suspendedRef.current || comparisonRef.current || session.revisionId !== revision || savedHash !== hash
            || !session.videos.has(clip) || session.photos.has(clip) || portraitPreview || pictureDraft || layerDraft
            || spatialDraft || matchPlan || maskPlan || dissolvePlan || positionPreview || scalePreview || opacityPreview
            || gainPreview || fadePreview || subtitlePlan || audioCrossfadePlan || voiceoverPlan) return null
        return pause()
      },
    }
    issued.current = handle
    return handle
  })
  useLayoutEffect(() => { if (suspended) pause() }, [suspended])

  function seek(position: Rational, nativeEnd = false) {
    cancelSelects.current?.()
    const session = current.current
    if (!session?.projection) return
    const resume = session.playing && !session.auditionEnd
    if (session.auditionEnd) pause()
    stopPlayback(session)
    session.cursorExact = nativeEnd || compare(position, session.end) >= 0 ? session.end
      : compare(position, ZERO) < 0 ? ZERO : position
    session.cursor = toSeconds(session.cursorExact)
    publishTime(session.cursor, session.cursorExact)
    draw(session, true)
    if (resume) start(session)
  }

  const saved = cueTarget?.session
  const originals = saved?.audioClips.filter(item => saved.projection?.tracks.some(track =>
    track.type === 'VIDEO' && track.clips.some(c => c.artifactId === item.clip.artifactId)))
  const voice = originals?.find(item => item.origin && !item.mute && item.gain === 1 && !item.pan
    && !monitor.current.muted.has(item.clip.trackId) && (!monitor.current.solo || monitor.current.solo === item.clip.trackId))
  const searchable = subtitleSearch === 'current' && saved?.verified && saved.cutReady && saved.projection
    && saved.generation === generation && !suspended && !comparison && !portraitPreview && !pictureDraft && !layerDraft
    && !spatialDraft && !matchPlan && !maskPlan && !dissolvePlan && !positionPreview && !scalePreview && !opacityPreview
    && !gainPreview && !fadePreview && !subtitlePlan && !audioCrossfadePlan && !voiceoverPlan

  function audible(session: PreviewSession, from: Rational, until: Rational) {
    return session.audioClips.some(({ clip, mute, gain, origin, buffer }) => !mute && gain > 0
      && (!origin || (compare(sourceTimeAt(clip, until), origin) > 0
        && toSeconds(subtract(sourceTimeAt(clip, from), origin)) < buffer.duration))
      && !monitor.current.muted.has(clip.trackId) && (!monitor.current.solo || monitor.current.solo === clip.trackId)
      && compare(clip.start, until) < 0 && compare(clip.end, from) > 0)
  }
  useLayoutEffect(() => {
    const hide = () => { if (document.hidden && current.current?.auditionEnd) pause() }
    document.addEventListener('visibilitychange', hide)
    return () => document.removeEventListener('visibilitychange', hide)
  }, [])
  return <section ref={host} aria-label={t('timeline.proposal.preview')} data-preview-status={status}
    data-preview-draft={draftSnapshot ? portraitPreview?.kind ?? "portrait" : undefined} data-preview-revision={revisionId} data-audition-status={audition} data-preview-time={time.toFixed(3)} data-audio-rms="0">
    <p role="status">{
      status === 'PREPARING' ? t('timeline.proposal.preparing')
        : status === 'READY' ? t('timeline.proposal.ready')
          : status === 'PLAYING' ? t('timeline.proposal.playing')
            : status === 'PAUSED' ? t('timeline.proposal.paused') : status === 'FAILED' ? message : t('timeline.proposal.absent')
    }</p>
    {subtitleSearch && !searchable && <p role="status">{subtitleSearch === 'denied' ? t('timeline.dialogue.denied')
      : subtitleSearch === 'stale' ? t('timeline.dialogue.stale') : t('timeline.dialogue.unavailable')}</p>}
    {searchable && saved.projection && <SavedSubtitleSearch cues={saved.projection.subtitles ?? []} duration={saved.end}
      selection={selects ? (lines,match) => <DialogueSelects owner={selects} lines={lines} match={match}
        timeline={saved.projection!} audio={saved.audio && saved.mixer && voice?.origin ? { context:saved.audio, sound:voice.buffer,
          connect: node => connectMonitor(node,voice.buffer.numberOfChannels,voice.pan,saved.mixer!),
          origin:voice.origin, clipId:voice.clip.clipId, pauseTimeline:pause, cancel:cancelSelects } : null} /> : undefined}
      pickRange={pickRange} silent={(from, until) => !audible(saved, from, until)} stop={() => {
        if (current.current === saved && saved.auditionEnd) pause()
      }} locate={(from, until) => {
        if (current.current !== saved || !saved.cutReady || saved.controller.signal.aborted || suspendedRef.current) return
        pause()
        seek(from)
        if (until) {
          saved.auditionEnd = until
          void play(false)
        }
      }} />}
    {audition !== 'idle' && <p role="status">{audition === 'loading' ? 'Loading replacement audio…'
      : audition === 'ready' ? 'Auditioning replacement voiceover. Saved revision is unchanged.'
        : 'Replacement audio cannot be auditioned. The preview is playing saved media.'}</p>}
    {!comparison && <details><summary>{t('timeline.proposal.quality')}</summary><label>{t('timeline.proposal.playback')} <select aria-label={t('timeline.proposal.playback')} value={quality} onChange={e => setQuality(e.target.value === 'proxy' ? 'proxy' : 'original')}>
      <option value="original">{t('timeline.proposal.original')}</option><option value="proxy">{t('timeline.proposal.proxy')}</option></select></label>
    {playingSources.length > 0 && <p aria-label={t('timeline.proposal.representations')}>{playingSources.join(' · ')}</p>}
    <label>{t('timeline.proposal.detail')} <select aria-label={t('timeline.proposal.detail')} value={hdPreview ? 'hd' : 'standard'} onChange={e=>setHdPreview(e.target.value === 'hd')}>
      <option value="standard">{t('timeline.proposal.standard')}</option><option value="hd">{t('timeline.proposal.high')}</option></select></label></details>}
    <div ref={spatialHost} style={{ position: 'relative', width: '100%', maxWidth: 480 }}>
    <canvas ref={canvas} width={320} height={240} hidden={status === 'FAILED'} aria-label={t('timeline.proposal.canvas')}
      style={{ display: status === 'FAILED' ? 'none' : 'block', width: '100%', maxWidth: 480, background: '#000', borderRadius: 4 }} />
    </div>
    {!comparison && <><div style={{ display: 'flex', gap: 8, alignItems: 'center', marginTop: 8 }}>
      <Button type="button" disabled={!duration || (audition === 'loading' && status !== 'PLAYING') || !['READY', 'PAUSED', 'PLAYING'].includes(status)}
        onClick={() => void toggle()}>{status === 'PLAYING' ? t('timeline.proposal.pause') : t('timeline.proposal.play')}</Button>
      {/* The native input must be able to reach a canonical end that is off the centisecond grid. */}
      <input aria-label={t('timeline.proposal.seek')} type="range" min={0} max={seekInputMax(duration)}
        step="any" value={time} onChange={event => {
          const cursor = decimalCursor(event.target.value)
          if (cursor) seek(cursor, event.target.valueAsNumber === current.current?.seekInputEnd)
        }} style={{ flex: 1, minWidth: 0 }} />
      <output aria-label={t('timeline.proposal.cursor')}>{time.toFixed(2)}s / {duration.toFixed(2)}s</output>
    </div>
    <div className="cut-tools">
      <Button type="button" disabled={!duration} onClick={() => stepFrame(-1)}>{t('timeline.proposal.previousFrame')}</Button>
      <Button type="button" disabled={!duration} onClick={() => stepFrame(1)}>{t('timeline.proposal.nextFrame')}</Button>
      <span>{fps} fps</span>
    </div>
    {monitorTracks.length > 0 && <details><summary>{t('timeline.proposal.monitor')}</summary>
      {monitorTracks.map(id => <div key={id} className="cut-tools">
        <span>{id}</span>
        <Button type="button" aria-pressed={monitor.current.muted.has(id)} onClick={() => changeMonitor(id, false)}>{t('timeline.proposal.mute')} {id}</Button>
        <Button type="button" aria-pressed={monitor.current.solo === id} onClick={() => changeMonitor(id, true)}>{t('timeline.proposal.solo')} {id}</Button>
      </div>)}
    </details>}
    <details>
      <summary>{t('timeline.proposal.precise')}</summary>
      <label>{t('timeline.proposal.exact')} <input value={exactSeek} placeholder="1/24" maxLength={64}
        onChange={event => setExactSeek(event.target.value)} onKeyDown={event => {
          if (event.key === 'Enter' && exactTarget && exactTarget.numerator >= 0n && duration > 0
            && (status === 'READY' || status === 'PAUSED' || status === 'PLAYING')) {
            event.preventDefault()
            seek(exactTarget)
          }
        }} /></label>
      <Button type="button" disabled={!exactTarget || exactTarget.numerator < 0n || !duration
        || !['READY', 'PAUSED', 'PLAYING'].includes(status)}
        onClick={() => { if (exactTarget) seek(exactTarget) }}>{t('timeline.proposal.go')}</Button>
    </details></>}
    {status === 'FAILED' && <Button type="button" onClick={() => setRetry(value => value + 1)}>{t('timeline.proposal.retry')}</Button>}
  </section>
}

export function SavedSubtitleSearch({ selection, cues, duration, locate, stop, silent, pickRange }: {
  pickRange?: (cue: RangeCue) => void
  selection?: (lines: RangeCue[], match?: RangeCue) => React.ReactNode
  cues: readonly SubtitleCue[]
  duration: Rational
  locate: (start: Rational, end?: Rational) => void
  stop: () => void
  silent: (from: Rational, until: Rational) => boolean
}) {
  const { t } = useTranslation()
  const [query, setQuery] = useState('')
  const [index, setIndex] = useState(0)
  const details = useRef<HTMLDetailsElement>(null)
  const field = useRef<HTMLInputElement>(null)
  const lines = useMemo(() => subtitleIndex(cues, duration), [cues, duration])
  const needle = queryText(query)
  const matches = useMemo(() => needle ? lines.filter(line => line.normalized.includes(needle)) : [], [lines, needle])
  const match = matches[index]

  // The parent unmounts a visit whenever its preview generation or authorization changes.
  const visit = useMemo(() => ({}), [matches, index])
  const active = useRef<object | null>(null)
  useLayoutEffect(() => {
    active.current = visit
    return () => { active.current = null }
  }, [visit])
  const cancel = useRef(stop)
  cancel.current = stop
  useLayoutEffect(() => () => cancel.current(), [])

  function change(value: string) {
    if (active.current !== visit) return
    stop()
    setQuery(value)
    setIndex(0)
  }

  function select(offset: number) {
    if (active.current !== visit || !matches.length) return
    const next = (index + offset + matches.length) % matches.length
    setIndex(next)
    locate(matches[next].from)
  }

  return <><details className="subtitle-search" style={{ minWidth: 0, overflowWrap: 'anywhere' }} ref={details} onToggle={event => {
    if (!event.currentTarget.open) change('')
  }} onKeyDown={event => {
    event.stopPropagation()
    if (event.nativeEvent.isComposing || event.keyCode === 229) return
    if (event.key === 'Escape' && details.current?.open) {
      event.preventDefault()
      change('')
      details.current.open = false
      details.current.querySelector('summary')?.focus()
    } else if (event.key === 'Enter' && event.target === field.current) {
      event.preventDefault()
      select(0)
    }
  }}>
    <summary>{t('timeline.dialogue.title')}</summary>
    <p>{t('timeline.dialogue.source')}</p>
    <label>{t('timeline.dialogue.query')} <input type="search" style={{ maxWidth: '100%' }} autoComplete="off" ref={field}
      disabled={!lines.length} value={query} onChange={event => change(event.target.value)} /></label>
    <button type="button" onClick={() => { change(''); field.current?.focus() }}>{t('timeline.dialogue.clear')}</button>
    <div role="status" aria-atomic="true" style={{ overflowWrap: 'anywhere' }}>
      {!lines.length ? t('timeline.dialogue.none') : !needle ? t('timeline.dialogue.empty')
        : !match ? t('timeline.dialogue.miss') : <>
          <strong>{index + 1} / {matches.length}</strong> · [{formatRational(match.from)}, {formatRational(match.until)}) {t('timeline.dialogue.seconds')}
          <div style={{ maxHeight: '4.5em', overflow: 'auto', whiteSpace: 'pre-wrap' }} key={match.cueId} tabIndex={0}>{match.text}</div>
        </>}
    </div>
    {match && <>
      {pickRange && <Button type="button" onClick={() => {
        if (active.current !== visit) return
        stop()
        pickRange(match)
      }}>{t('timeline.range.use')}</Button>}
      {silent(match.from, match.until) && <p>{t('timeline.dialogue.silent')}</p>}
      <button type="button" disabled={matches.length < 2} onClick={() => select(-1)}>{t('timeline.dialogue.prev')}</button>
      <button type="button" onClick={() => select(0)}>{t('timeline.dialogue.seek')}</button>
      <button type="button" disabled={matches.length < 2} onClick={() => select(1)}>{t('timeline.dialogue.next')}</button>
      <button type="button" onClick={() => { if (active.current === visit) locate(match.from, match.until) }}>{t('timeline.dialogue.replay')}</button>
      <button type="button" onClick={stop}>{t('timeline.dialogue.stop')}</button>
    </>}
  </details>
  {selection?.(lines,match)}</>
}
