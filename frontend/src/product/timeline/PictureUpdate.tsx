import { useState } from 'react'
import { PicturePair } from './ShotRenditionEdit'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { AssetSourcePin } from './gateways'
import type { ProjectedTrack } from './timeline-projection'
import { formatRational as time } from './trim'

export type PictureReview = ConfirmedEditProps & { tracks: readonly ProjectedTrack[] }

/** Pick one occurrence, independently of the audio track. A new head invalidates the comparison. */
export function PictureUpdate({ sources, selected, tracks, ...props }: PictureReview & {
  sources: readonly AssetSourcePin[]; selected: AssetSourcePin
}) {
  const [id, choose] = useState('')
  const [candidate, select] = useState('')
  const [ready, show] = useState(false)
  const occurrences = tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const uses = occurrences.filter(c => c.artifactId === selected.artifactId && c.contentDigest === selected.contentDigest)
  const next = sources.find(r => candidate === r.artifactId)
  const clip = uses.find(c => c.clipId === id)
  const stream = next?.streams.find(s => s.kind === 'VIDEO' && !s.stillImageAspect)
  const scope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, id, selected.contentDigest, candidate, next?.contentDigest])
  const [review, mark] = useState(scope)
  const enabled = clip && clip.rate.numerator === clip.rate.denominator && clip.direction === 'FORWARD' && !clip.freezePosition
  if (!uses.length) return <p>No picture placements use this version.</p>
  return <ConfirmedClipEdit {...props} edit="picture update" inputIdentity={scope} keepRejectedDraft
    onConflict={() => { show(false); mark('') }}
    draft={enabled && next && stream && ready && review === scope ? () => ({
      step: { definitionId: 'timeline.clip.picture-source.replace', target: { clipId: clip.clipId }, parameters: {
        fromArtifactId: selected.artifactId, fromContentDigest: selected.contentDigest, fromStreamId: clip.mediaStreamId,
        artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: stream.streamId, sourceStart: time(clip.sourceStart),
      } },
      ranges: [clip.clipId + ' only · [' + time(clip.sourceStart) + ', ' + time(clip.sourceEnd) + ') s',
        selected.name + ' · ' + selected.contentDigest, next.name + ' · ' + next.contentDigest, 'Independent audio and all other placements stay pinned.'],
    }) : null}>
    <p>{uses.length} picture placements · {selected.name} · {selected.contentDigest.slice(0,12)}</p>
    <label>Occurrence to update <select value={clip?.clipId ?? ''} onChange={e => { show(false); choose(e.target.value) }}>
      <option value="">Choose one placement</option>
      {uses.map(c => <option key={c.clipId} value={c.clipId}>{time(c.start)} s · {c.clipId}</option>)}
    </select></label>
    <label>Compare version <select value={next?.artifactId ?? ''} onChange={e => { show(false); select(e.target.value) }}>
      <option value="">Choose a picture</option>
      {sources.filter(r => r.artifactId !== selected.artifactId && r.streams.some(s => s.kind === 'VIDEO' && !s.stillImageAspect))
        .map(r => <option key={r.artifactId} value={r.artifactId}>{r.name} · {r.contentDigest.slice(0,12)} · {occurrences.filter(c => c.artifactId === r.artifactId).length} uses</option>)}
    </select></label>
    {clip && !enabled && <p>Choose a forward, normal-speed picture.</p>}
    {enabled && next && props.tenant && props.head && <PicturePair key={scope} tenant={props.tenant} project={props.head.projectId}
      clip={clip} a={selected} b={next} availability={show} />}
    {ready && scope !== review && <button type="button" onClick={() => mark(scope)}>Review this pair</button>}
  </ConfirmedClipEdit>
}
