import { PictureUpdate, type PictureReview } from './PictureUpdate'
import { useEffect, useRef, useState } from 'react'
import { subscribeOidcSessionRetirement } from '../../auth/oidcClient'
import { mediaActor } from '../../api/source-representations'
import { assetGateway } from '../../api/app/asset.gateway'
import { SourceQuality } from './SourceQuality'
import type { AssetSourcePin } from './gateways'
import { projectId } from './types'

interface Props { workspace?: string; tenantId: string | null; project: string; onSelect: (source: AssetSourcePin, streamId?: string) => void; existingAudioOnly?: boolean; review?: PictureReview }

export function SourceBrowser(props: Props) {
  return <Library key={JSON.stringify([props.tenantId, props.workspace, props.project])} {...props} />
}

function Library({ workspace, tenantId, project, onSelect, review, existingAudioOnly = false }: Props) {
  const [actor, identify] = useState('')
  const [sources, setSources] = useState<readonly AssetSourcePin[]>([])
  const [file, setFile] = useState<File | null>(null)
  const [busy, setBusy] = useState(false)
  const [progress, setProgress] = useState(0)
  const [message, setMessage] = useState('')
  const [uploadFailed, setUploadFailed] = useState(false)
  const [pictureDirty,setPictureDirty] = useState(false)
  const [selected, setSelected] = useState('')
  const key = useRef<string | null>(null)
  const generation = useRef(0)
  const interaction=useRef(0)
  const choice=useRef({pictureDirty,selected})
  choice.current={pictureDirty,selected}
  const selection = useRef(onSelect)
  selection.current = onSelect
  async function refresh(afterVerifiedCopy = false) {
    if (!tenantId || !project) return
    const owned = ++generation.current
    const result = await assetGateway.listSourcePins(tenantId, projectId(project))
    if (owned !== generation.current) return
    if (result.ok) { setSources(result.value); setMessage(''); setUploadFailed(false) }
    else {
      if (['UNAUTHENTICATED','AUTHORIZATION_DENIED','NOT_FOUND'].includes(result.code)) setSources([])
      setMessage((afterVerifiedCopy ? 'Library version verified. ' : '') + 'List unavailable. Use Refresh sources to read again. ' + result.code)
      setUploadFailed(false)
    }
  }
  const session = useRef(new AbortController())
  useEffect(() => {
    const controller = new AbortController()
    session.current = controller
    const retire = () => {
      controller.abort()
      generation.current++
      identify('')
      setSources([])
      setMessage('')
      setSelected('')
    }
    const unsubscribe = subscribeOidcSessionRetirement(retire)
    if (tenantId && !existingAudioOnly) {
      void mediaActor(tenantId, controller.signal).then(id => {
        if (!controller.signal.aborted) identify(id)
      }).catch(() => { if (!controller.signal.aborted) setMessage('Reopen this project to verify your session.') })
    }
    void refresh()
    return () => { unsubscribe(); controller.abort(); generation.current++ }
  }, [tenantId, project, existingAudioOnly])
  async function upload(previous?: AssetSourcePin) {
    if (!tenantId || !project || !file || busy) return
    const signal = session.current.signal
    const started=interaction.current
    const intent = previous?.artifactId ?? 'original'
    const commandId = key.current?.startsWith(intent + '.') ? key.current.slice(intent.length+1) : `source-${crypto.randomUUID()}`
    key.current = intent + "." + commandId
    setBusy(true); setMessage(''); setUploadFailed(false); setProgress(0)
    try {
      const result = await assetGateway.uploadSource(tenantId, projectId(project), file, commandId, setProgress, previous && { artifactId: previous.artifactId, contentDigest: previous.contentDigest })
      if (signal.aborted) return
      if (!result.ok) { setMessage(`${result.code}: ${result.message}`); setUploadFailed(true); return }
      setMessage(`Accepted ${result.value.name} as Source Artifact ${result.value.artifactId}.`)
      if (started===interaction.current && !choice.current.pictureDirty && selected===choice.current.selected) {
        setSelected(result.value.artifactId)
        selection.current(result.value)
      }
      const listed = await assetGateway.listSourcePins(tenantId, projectId(project))
      if (!signal.aborted && listed.ok) setSources(listed.value)
    } catch (error) { if (signal.aborted) return; setMessage(error instanceof Error ? error.message : 'Source upload failed.'); setUploadFailed(true) }
    finally { setBusy(false) }
  }
  function selectSource(row:AssetSourcePin){
    if (pictureDirty && selected!==row.artifactId && !window.confirm('Discard the unconfirmed picture choice? / 放弃未确认的画面选择？')) return
    interaction.current++
    setSelected(row.artifactId)
    onSelect(row)
  }
  const choices = existingAudioOnly ? sources.filter(source => source.streams.some(stream => stream.kind === 'AUDIO')) : sources
  const chosen = choices.find(s => s.artifactId === selected)
  const picture = chosen?.streams.find(s => s.kind === 'VIDEO' && !s.stillImageAspect)
  return <section aria-label="Source media">
    <h3>Source media</h3>
    {!existingAudioOnly && <><label>Upload video, audio or JPEG (64 MiB maximum) <input type="file" accept="video/mp4,video/webm,video/quicktime,audio/wav,audio/mpeg,audio/flac,image/jpeg"
      onChange={event => { setFile(event.target.files?.[0] ?? null); key.current = null; setProgress(0); setMessage('') }} /></label>
    <button type="button" disabled={!file || !tenantId || busy} onClick={() => void upload()}>{busy ? 'Uploading…' : 'Upload source'}</button>
    {busy && <progress aria-label="Upload progress" max={100} value={progress}>{progress}%</progress>}</>}
    {review && chosen && <button type="button" disabled={!file || busy} onClick={() => void upload(chosen)}>
      Upload version of {chosen.name}</button>}
    <button type="button" disabled={!tenantId || busy} onClick={() => void refresh()}>Refresh sources</button>
    {message && <p role={uploadFailed ? 'alert' : 'status'}>{message}</p>}
    {choices.length === 0 ? <p>No accepted source media in this project.</p> : <ul>{choices.map(source =>
      <li key={source.artifactId}><button type="button" aria-pressed={selected === source.artifactId} onClick={() => { selectSource(source) }}>
        {source.name}{source.shotRendition && ` · ${source.shotRendition.intent?.shotId ?? source.shotRendition.cameraSource?.shotId} · ${source.shotRendition.pass}`} · {source.streams.map(stream => stream.stillImageAspect ? "Still JPEG" : stream.kind).join(', ')} · {source.duration} · {source.byteLength} bytes
      </button><small> Artifact {source.artifactId}
        {source.previous && <span> · based on {source.previous.artifactId} · {source.previous.contentDigest.slice(0,12)}</span>}
        {sources.some(r => r.previous?.artifactId === source.artifactId && r.previous.contentDigest === source.contentDigest)
          && <strong> · Related versions: {sources.filter(r => r.previous?.artifactId === source.artifactId && r.previous.contentDigest === source.contentDigest).map(r => <button key={r.artifactId} type="button" onClick={() => { selectSource(r) }}>Review {r.name} · {r.artifactId}</button>)}</strong>}</small></li>)}</ul>}
    {review && chosen && chosen.streams.map(s => <button key={s.streamId} type="button"
      onClick={() => onSelect(chosen, s.streamId)}>Use {s.kind.toLowerCase()} stream · {s.streamId.split(':').pop()}</button>)}
    {tenantId && actor && chosen && picture && <SourceQuality actor={actor} workspace={workspace} onImported={() => refresh(true)} key={JSON.stringify([tenantId,workspace,actor,project,chosen.artifactId,chosen.contentDigest,picture.streamId])}
      pin={{ tenant: tenantId, project, artifactId: chosen.artifactId, contentDigest: chosen.contentDigest, streamId: picture.streamId }} />}
    {actor && review && <PictureUpdate key={JSON.stringify([actor,workspace,project])}
      onSourceDirty={setPictureDirty} actorScope={JSON.stringify([actor,workspace,project])} {...review} sources={sources} selected={chosen?.streams.some(s=>s.kind==='VIDEO')?chosen:undefined} />}
  </section>
}
