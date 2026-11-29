import { compare, type Rational } from './trim'
import type { ProjectedClip, ProjectedTrack } from './timeline-projection'

export interface SharedTransitionCut {
  key: string
  trackId: string
  trackName: string
  left: ProjectedClip
  right: ProjectedClip
  time: Rational
}

export interface TransitionCutSelection {
  inspectorId: string
  cuts: readonly SharedTransitionCut[]
  selected: string
  locked: boolean
  select: (key: string) => void
}

const unitForward = (clip: ProjectedClip) => clip.direction === 'FORWARD'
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
