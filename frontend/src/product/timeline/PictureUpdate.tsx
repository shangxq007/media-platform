import { useState } from 'react'
import { PicturePair } from './ShotRenditionEdit'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { AssetSourcePin } from './gateways'
import type { ProjectedTrack } from './timeline-projection'
import { formatRational as time } from './trim'

export type PictureReview = ConfirmedEditProps & { tracks: readonly ProjectedTrack[] }

type Pin = NonNullable<AssetSourcePin['previous']>
function same(a: Pin | undefined, b: Pin | undefined) {
  return !!a && !!b && a.artifactId === b.artifactId && a.contentDigest === b.contentDigest
}

// Only visible, exact one-hop relationships. Never substitute the sibling's processing.
export function pictureFamily(sources: readonly AssetSourcePin[], selected: AssetSourcePin, tracks: readonly ProjectedTrack[]) {
  const parent = sources.find(r => same(r, selected.previous))
  return tracks.filter(t => t.type === 'VIDEO').flatMap(track => track.clips.flatMap(clip => {
    const source = sources.find(r => r.artifactId === clip.artifactId && r.contentDigest === clip.contentDigest)
    if (!source) return []
    const relation = same(source,selected) ? 'Direct' : same(source,parent) ? 'Parent'
      : same(source.previous,selected) ? 'Derived' : parent && same(parent,source.previous) ? 'Sibling' : undefined
    return relation ? [{source, clip, relation, track:track.name || track.trackId}] : []
  }))
}

/** Pick one occurrence, independently of the audio track. A new head invalidates the comparison. */
export function PictureUpdate({ sources, selected, tracks, ...props }: PictureReview & {
  sources: readonly AssetSourcePin[]; selected: AssetSourcePin
}) {
  const [id, choose] = useState('')
  const [candidate, select] = useState('')
  const [ready, show] = useState(false)
  const occurrences = tracks.filter(t => t.type === 'VIDEO').flatMap(t => t.clips)
  const family = pictureFamily(sources, selected, tracks)
  const uses = family.filter(row => row.relation === 'Direct')
  const current = family.find(row => row.clip.clipId === id)
  const clip = current?.clip
  const original = current?.source ?? selected
  const next = sources.find(r => candidate === r.artifactId && !same(r,original))
  const stream = next?.streams.find(s => s.kind === 'VIDEO' && !s.stillImageAspect)
  const scope = JSON.stringify([props.head?.revisionId, props.head?.contentHash, id, original.artifactId, original.contentDigest, candidate, next?.contentDigest])
  const [review, mark] = useState(scope)
  const enabled = clip && clip.rate.numerator === clip.rate.denominator && clip.direction === 'FORWARD' && !clip.freezePosition

  return <ConfirmedClipEdit {...props} edit="picture update" inputIdentity={scope} keepRejectedDraft
    onConflict={() => { show(false); mark('') }}
    draft={enabled && next && stream && ready && review === scope ? () => ({
      step: { definitionId: 'timeline.clip.picture-source.replace', target: { clipId: clip.clipId }, parameters: {
        fromArtifactId: original.artifactId, fromContentDigest: original.contentDigest, fromStreamId: clip.mediaStreamId,
        artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: stream.streamId, sourceStart: time(clip.sourceStart),
      } },
      ranges: [clip.clipId + ' only · [' + time(clip.sourceStart) + ', ' + time(clip.sourceEnd) + ') s',
        original.name + ' · ' + original.contentDigest, next.name + ' · ' + next.contentDigest, 'Independent audio and all other placements stay pinned.'],
    }) : null}>
    <p>{uses.length} direct picture placements · {selected.name} · {selected.artifactId} · {selected.contentDigest.slice(0,12)}</p>
    <p>Showing visible versions and tracks only. Missing or older sources may have other uses.</p>
    {selected.previous && !sources.some(r => same(r,selected.previous)) && <p>Parent unavailable. Family impact unknown.</p>}
    {family.map(({clip:c, relation, source, track}) => <div key={c.clipId}>
      {relation} · {source.name} · {source.artifactId} · {track} [{time(c.start)}, {time(c.end)}) s
      {relation === 'Sibling' && <span> · Shared parent only. This does not carry over the sibling’s processing.</span>}
      {relation !== 'Direct' && <button type="button" onClick={() => {
        if (id !== c.clipId || candidate !== selected.artifactId) show(false)
        choose(c.clipId); select(selected.artifactId); mark('')
      }}>Compare {selected.name} at {time(c.start)} s · {track}</button>}
    </div>)}
    <label>Occurrence to update <select value={clip?.clipId ?? ''} onChange={e => { show(false); choose(e.target.value); select('') }}>
      <option value="">Choose one placement</option>
      {family.map(({clip:c, track, source}) => <option key={c.clipId} value={c.clipId}>{time(c.start)} s · {track} · {source.name} · {c.clipId}</option>)}
    </select></label>
    <label>Compare version <select value={next?.artifactId ?? ''} onChange={e => { show(false); select(e.target.value) }}>
      <option value="">Choose a picture</option>
      {sources.filter(r => !same(r, original) && r.streams.some(s => s.kind === 'VIDEO' && !s.stillImageAspect))
        .map(r => <option key={r.artifactId} value={r.artifactId}>{r.name} · {r.contentDigest.slice(0,12)} · {occurrences.filter(c => c.artifactId === r.artifactId && c.contentDigest === r.contentDigest).length} uses</option>)}
    </select></label>
    {clip && !enabled && <p>Choose a forward, normal-speed picture.</p>}
    {enabled && next && props.tenant && props.head && <PicturePair key={scope} tenant={props.tenant} project={props.head.projectId}
      clip={clip} a={original} b={next} availability={show} />}
    {ready && scope !== review && <button type="button" onClick={() => mark(scope)}>Review this pair</button>}
  </ConfirmedClipEdit>
}
