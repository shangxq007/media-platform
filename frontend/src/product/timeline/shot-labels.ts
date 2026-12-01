import type { TimelineProjection } from './timeline-projection'

export const SHOT_LABELS_SCHEMA = 'platform.shot-labels.v1'
export const SHOT_LABELS = ['INTERVIEW', 'GARDEN_WIDE', 'CHAPTER_OPENING', 'OTHER'] as const
export type ShotLabel = typeof SHOT_LABELS[number]

export interface ShotLabelsPin {
  projectId: string
  baseRevisionId: string
  baseContentHash: string
}

export const shotLabelKey = (trackId: string, clipId: string) => JSON.stringify([trackId, clipId])

export function videoShotClips(timeline: TimelineProjection) {
  return timeline.tracks.filter(track => track.type === 'VIDEO').flatMap(track => track.clips.map(clip => ({
    trackId: track.trackId, clipId: clip.clipId, time: clip.start,
    sourceStart: clip.sourceStart, sourceEnd: clip.sourceEnd,
    key: shotLabelKey(track.trackId, clip.clipId),
  })))
}

const record = (v: unknown): Record<string, unknown> | null =>
  v !== null && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : null

export function isShotLabel(value: unknown): value is ShotLabel {
  return SHOT_LABELS.some(label => value === label)
}

export function readShotLabels(input: unknown, pin: ShotLabelsPin, timeline: TimelineProjection) {
  const data = record(input)
  if (data?.schemaVersion !== SHOT_LABELS_SCHEMA || !Array.isArray(data.shots)) {
    throw new Error('Expected ' + SHOT_LABELS_SCHEMA + ' with an explicit shots array')
  }
  if (data.projectId !== pin.projectId) throw new Error('Shot labels belong to a different project')
  if (data.baseRevisionId !== pin.baseRevisionId || data.baseContentHash !== pin.baseContentHash) {
    throw new Error('Shot labels do not match the pinned revision and content hash')
  }
  const known = new Set(videoShotClips(timeline).map(clip => clip.key))
  const labels = new Map<string, ShotLabel>()
  for (const raw of data.shots) {
    const { trackId, clipId, label } = record(raw) ?? {}
    if (typeof trackId !== 'string' || !trackId || typeof clipId !== 'string' || !clipId || !isShotLabel(label)) {
      throw new Error('Each shot label requires a track ID, clip ID and known label')
    }
    const id = shotLabelKey(trackId, clipId)
    if (!known.has(id)) throw new Error('Shot label references a video clip not in the pinned revision: ' + id)
    if (labels.has(id)) throw new Error('Duplicate shot label for ' + id)
    labels.set(id, label)
  }
  return labels
}

export function shotLabelsPacket(pin: ShotLabelsPin, timeline: TimelineProjection, labels: ReadonlyMap<string, ShotLabel>) {
  const ordered = videoShotClips(timeline).sort((a, b) => a.key < b.key ? -1 : a.key > b.key ? 1 : 0)
  const shots = ordered.flatMap(({ trackId, clipId, key }) => {
    const label = labels.get(key)
    return label === undefined ? [] : [{ trackId, clipId, label }]
  })
  return { schemaVersion: SHOT_LABELS_SCHEMA, ...pin, shots }
}

export type ShotLabelValue = ShotLabel | null
export type ShotLabelConflict = { key: string; server: ShotLabelValue; local: ShotLabelValue }

export function mergeShotLabels(base: ReadonlyMap<string, ShotLabel>, draft: ReadonlyMap<string, ShotLabel>,
  server: ReadonlyMap<string, ShotLabel>) {
  const labels = new Map<string, ShotLabel>()
  const conflicts: ShotLabelConflict[] = []
  for (const key of [...new Set([...base.keys(), ...draft.keys(), ...server.keys()])].sort()) {
    // Absence is the Unlabeled value on every side, including an explicit clear.
    const previous = base.get(key) ?? null
    const local = draft.get(key) ?? null
    const remote = server.get(key) ?? null
    if (local !== previous && remote !== previous && local !== remote) {
      conflicts.push({ key, server: remote, local })
      continue
    }
    const value = local === previous ? remote : local
    if (value !== null) labels.set(key, value)
  }
  return { labels, conflicts }
}
