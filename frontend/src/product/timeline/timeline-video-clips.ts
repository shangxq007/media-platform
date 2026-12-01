import type { TimelineProjection } from './timeline-projection'

export interface TimelineRevisionPin {
  projectId: string
  baseRevisionId: string
  baseContentHash: string
}

export const timelineClipKey = (trackId: string, clipId: string) => JSON.stringify([trackId, clipId])

export function videoTimelineClips(timeline: TimelineProjection) {
  return timeline.tracks.filter(track => track.type === 'VIDEO').flatMap(track => track.clips.map(clip => ({
    trackId: track.trackId, clipId: clip.clipId, time: clip.start,
    sourceStart: clip.sourceStart, sourceEnd: clip.sourceEnd,
    key: timelineClipKey(track.trackId, clip.clipId),
  })))
}
