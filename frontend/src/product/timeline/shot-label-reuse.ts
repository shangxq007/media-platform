import { shotLabelKey, type ShotLabel } from './shot-labels'
import type { ProjectedClip, TimelineProjection } from './timeline-projection'
import { compare } from './trim'

const video = (timeline: TimelineProjection) => timeline.tracks
  .filter(track => track.type === 'VIDEO').flatMap(track => track.clips)
const keyOf = (clip: ProjectedClip) => shotLabelKey(clip.trackId, clip.clipId)
const sameAssetVersion = (a: ProjectedClip, b: ProjectedClip) => !!a.mediaAssetId
  && a.mediaAssetId === b.mediaAssetId && a.artifactId === b.artifactId && a.contentDigest === b.contentDigest
const sameStream = (a: ProjectedClip, b: ProjectedClip) =>
  sameAssetVersion(a, b) && a.mediaStreamId === b.mediaStreamId
const sameRange = (a: ProjectedClip, b: ProjectedClip) =>
  compare(a.sourceStart, b.sourceStart) === 0 && compare(a.sourceEnd, b.sourceEnd) === 0

export const reuseReasons = {
  unique: 'Unique match on saved asset version, video stream and exact source interval.',
  duplicate: 'Ambiguous match: this footage and source interval appear in multiple clips.',
  replaced: 'The original clip has a different asset version or selected video stream.',
  trimmed: 'The source interval changed. Select a destination explicitly or skip.',
  missing: 'No matching footage or original clip is available in the destination revision.',
} as const

export type ReuseRow = {
  key: string
  source: ProjectedClip
  label: ShotLabel
  reason: keyof typeof reuseReasons
  destinations: ProjectedClip[]
}

export function planShotLabelReuse(source: TimelineProjection, destination: TimelineProjection,
  labels: ReadonlyMap<string, ShotLabel>): ReuseRow[] {
  const targets = video(destination)
  const byId = new Map(targets.map(clip => [keyOf(clip), clip]))
  return video(source).flatMap<ReuseRow>(shot => {
    const key = keyOf(shot)
    const label = labels.get(key)
    if (label === undefined) return []
    const original = byId.get(key)
    const matchingStream = targets.filter(clip => sameStream(shot, clip))
    const exact = matchingStream.filter(clip => sameRange(shot, clip))
    const candidates = (extra: ProjectedClip) => [extra, ...exact.filter(clip => clip !== extra)]
    if (original && !sameStream(shot, original)) {
      return [{ key, source: shot, label, reason: 'replaced', destinations: candidates(original) }]
    }
    if (original && !sameRange(shot, original)) {
      return [{ key, source: shot, label, reason: 'trimmed', destinations: candidates(original) }]
    }
    const [reason, destinations] = exact.length > 1 ? ['duplicate', exact] as const
      : exact.length ? ['unique', exact] as const
        : matchingStream.length ? ['trimmed', matchingStream] as const : ['missing', []] as const
    return [{ key, source: shot, label, reason, destinations: [...destinations] }]
  })
}

// Even a draft clear protects the original destination label. Reuse never displaces an
// existing value or turns a deliberate clear back into a label.
export function selectShotLabelReuse(rows: readonly ReuseRow[], choices: ReadonlyMap<string, string>,
  saved: ReadonlyMap<string, ShotLabel>, draft: ReadonlyMap<string, ShotLabel>) {
  const next = new Map(draft)
  for (const row of rows) {
    const destination = choices.get(row.key)
    if (!destination) continue
    if (!row.destinations.some(clip => keyOf(clip) === destination)
      || saved.has(destination) || next.has(destination)) return null
    next.set(destination, row.label)
  }
  return next
}
