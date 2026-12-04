import { useEffect, useState } from 'react'
import { ShotDeliveryPanel } from './ShotDeliveryPanel'
import { listShotRenditions } from '../../api/app/asset.gateway'
import { ConfirmedClipEdit, type ConfirmedEditProps } from './ConfirmedClipEdit'
import type { AssetSourcePin } from './gateways'
import type { ProjectedTrack } from './timeline-projection'
import { formatRational as time } from './trim'

export function ShotRenditionEdit({ project, tracks, ...props }: ConfirmedEditProps & {
  project: string; refId?: string; tracks: readonly ProjectedTrack[]
}) {
  const [placement, choosePlacement] = useState('')
  const [replacementId, chooseReplacement] = useState('')
  const [catalog, setCatalog] = useState<{ scope: string; rows: readonly AssetSourcePin[]; failed: boolean }>()
  const clips = tracks.filter(track => track.type === 'VIDEO').flatMap(track => track.clips)
  const clip = clips.find(item => item.clipId === placement)
  const { tenant } = props
  const artifact = clip?.artifactId, digest = clip?.contentDigest
  const scope = JSON.stringify([tenant, project, props.head?.revisionId, placement, artifact, digest])
  useEffect(() => {
    if (!tenant || !artifact || !digest) return
    const request = new AbortController()
    void listShotRenditions(tenant, project, artifact, digest, request.signal).then(result => {
      if (!request.signal.aborted) setCatalog({ scope, rows: result.ok ? result.value : [], failed: !result.ok })
    })
    return () => request.abort()
  }, [tenant, project, artifact, digest, scope])
  const rows = catalog?.scope === scope ? catalog.rows : []
  const current = rows.find(row => row.artifactId === artifact && row.contentDigest === digest)
  const shot = current?.shotRendition
  const alternatives = rows.filter(row => row.artifactId !== artifact && shot && row.shotRendition?.shotVersion === shot.shotVersion)
  const next = alternatives.find(row => row.artifactId === replacementId)
  return <><ShotDeliveryPanel {...props} project={project} placement={shot ? placement : undefined} enhancementPlacement={clip} tracks={tracks} />
    <ConfirmedClipEdit {...props} edit="shot rendition" inputIdentity={JSON.stringify([scope, next?.artifactId, next?.contentDigest])}
    draft={clip && current && shot && next ? () => ({
      step: { definitionId: 'timeline.clip.shot-rendition.replace', target: { clipId: clip.clipId },
        parameters: { shotVersion: shot.shotVersion, fromArtifactId: current.artifactId, fromContentDigest: current.contentDigest,
          fromStreamId: clip.mediaStreamId, artifactId: next.artifactId, contentDigest: next.contentDigest, mediaStreamId: next.mediaStreamId } },
      ranges: [`Placement ${clip.clipId} · timeline [${time(clip.start)}, ${time(clip.end)}) · source [${time(clip.sourceStart)}, ${time(clip.sourceEnd)}) s`,
        `Previous picture: ${current.artifactId} · ${clip.mediaStreamId} · ${current.contentDigest}`,
        `New picture: ${next.artifactId} · ${next.mediaStreamId} · ${next.contentDigest}`],
    }) : null}>
    <label>Shot placement <select value={clip?.clipId ?? ''} onChange={e => { choosePlacement(e.target.value); chooseReplacement('') }}>
      <option value="">Choose a picture placement</option>
      {clips.map(row => <option key={row.clipId} value={row.clipId}>{row.clipId} · {row.trackId} · {time(row.start)} s</option>)}
    </select></label>
    {clip && catalog?.scope === scope && (shot ? <>
      <p>{shot.intent?.shotId ?? shot.cameraSource?.shotId} · {shot.pass} · shot version <code>{shot.shotVersion}</code></p>
      <label>Picture rendition <select value={next?.artifactId ?? ''} onChange={e => chooseReplacement(e.target.value)}>
        <option value="">Choose a replacement picture</option>
        {alternatives.map(row => <option key={row.artifactId} value={row.artifactId}>{row.name} · {row.shotRendition?.pass}</option>)}
      </select></label>
    </> : <p role="status">{catalog.failed ? 'Could not load shot renditions.' : 'This source has no recorded camera shot.'}</p>)}
  </ConfirmedClipEdit></>
}
