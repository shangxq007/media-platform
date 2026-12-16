import { useEffect, useMemo, useRef, useState } from 'react'
import { articleApi, type Entry, type ImagePin, type Pin, type Results, type Source, type Use } from '../../api/articles'
import { assetGateway } from '../../api/app/asset.gateway'
import { useTranslation } from '../../localization'
import { articleCopy } from '../../localization/articleCopy'
import { projectId } from '../timeline/types'
import './articles.css'

const lines = (value: string) => value.split('\n').filter(line => line.trim().length > 0)
type Scope = { tenant: string; project: string }

function Picture({ tenant, project, image, alt }: Scope & { image: ImagePin; alt: string }) {
  const [url, setUrl] = useState('')
  useEffect(() => {
    const request = new AbortController()
    let object = ''
    void assetGateway.readSourceContent(tenant, projectId(project), image.artifactId, request.signal).then(result => {
      if (!request.signal.aborted && result.ok) {
        object = URL.createObjectURL(result.value)
        setUrl(object)
      }
    })
    return () => { request.abort(); if (object) URL.revokeObjectURL(object) }
  }, [tenant, project, image.artifactId])
  return url ? <img src={url} alt={alt} /> : null
}

export function ArticleStudio({ tenant, project }: Scope) {
  const copy = articleCopy[useTranslation().locale.startsWith('zh') ? 'zh' : 'en']
  const api = useMemo(() => articleApi(tenant, project), [tenant, project])
  const [history, setHistory] = useState<Entry[]>([])
  const [results, setResults] = useState<Results>()
  const [query, setQuery] = useState('')
  const [type, setType] = useState('')
  const [source, setSource] = useState<Source>()
  const [labels, setLabels] = useState('')
  const [uses, setUses] = useState<Use[]>([])
  const [id, setId] = useState<string>(() => crypto.randomUUID())
  const [saved, setSaved] = useState<Pin>()
  const [dirty, setDirty] = useState(false)
  const [title, setTitle] = useState('')
  const [body, setBody] = useState('')
  const [image, setImage] = useState<ImagePin>()
  const [caption, setCaption] = useState<string[]>([])
  const [busy, setBusy] = useState(true)
  const [error, setError] = useState('')
  const [receipt, setReceipt] = useState('')
  const pending = useRef({ intent: '', key: '' })
  const upload = useRef({ file: null as File | null, key: '' })
  const [file, setFile] = useState<File>()

  useEffect(() => {
    let active = true
    void Promise.all([api.history(), api.search('', '')]).then(([versions, catalog]) => {
      if (active) { setHistory(versions); setResults(catalog) }
    }).catch(() => { if (active) setError(copy.failure) }).finally(() => { if (active) setBusy(false) })
    return () => { active = false }
  }, [api, copy])

  useEffect(() => {
    if (!dirty) return
    function protect(event: BeforeUnloadEvent) { event.preventDefault(); event.returnValue = true }
    window.addEventListener('beforeunload', protect)
    return () => window.removeEventListener('beforeunload', protect)
  }, [dirty])

  async function run(action: () => Promise<void>) {
    if (busy) return
    setBusy(true); setError('')
    try { await action() }
    catch (err) {
      setError((err as { response?: { status: number } })?.response?.status === 409 ? copy.conflict : copy.failure)
    } finally { setBusy(false) }
  }

  function operation(intent: string) {
    if (intent !== pending.current.intent) pending.current = { intent, key: crypto.randomUUID() }
    return pending.current.key
  }

  async function search(text = query, filter = type) {
    try { setResults(await api.search(text, filter)) }
    catch { setResults(undefined); setError(copy.failedSearch) }
  }

  async function select(item: Source) {
    setSource(item); setLabels(item.labels.join('\n')); setUses([])
    setUses(await api.uses(item))
  }

  async function add() {
    if (!file) return
    if (upload.current.file !== file) upload.current = { file, key: crypto.randomUUID() }
    const result = await assetGateway.uploadSource(tenant, projectId(project), file, upload.current.key, () => {})
    if (!result.ok) { setError(result.message); return }
    setQuery(''); setType(''); setFile(undefined)
    await search('', '')
  }

  async function open(pin?: Pin) {
    if (dirty && !window.confirm(copy.discard)) return
    const version = pin && await api.open(pin)
    setId(pin?.assetId ?? crypto.randomUUID()); setSaved(pin)
    setTitle(version?.document.title ?? ''); setBody(version?.document.paragraphs.join('\n') ?? '')
    setImage(version?.document.image); setCaption(version?.labels ?? [])
    setReceipt(''); setDirty(false)
    if (version && version.currentLabelVersion > version.document.image.labelVersion) setReceipt(copy.updated)
  }

  async function save() {
    if (!image) return
    const draft = { title, paragraphs: lines(body), image }
    const prior = saved?.version ?? 0
    const response = await api.save(operation(JSON.stringify([id, prior, draft])), id, prior, draft)
    setSaved(response.revision); setDirty(false); setReceipt('')
    setHistory(await api.history())
    if (source) setUses(await api.uses(source))
  }

  async function download(pin: Pin) {
    const key = operation(JSON.stringify(['export', pin]))
    const { delivery } = await api.export(key, pin)
    if (!delivery) throw Error()
    const blob = await api.download(key)
    if (blob.size !== delivery.byteLength) throw Error()
    const digest = new Uint8Array(await crypto.subtle.digest('SHA-256', await blob.arrayBuffer()))
    if (Array.from(digest, b => b.toString(16).padStart(2, '0')).join('') !== delivery.digest) throw Error()
    const link = document.createElement('a')
    link.href = URL.createObjectURL(blob)
    link.download = 'article-' + pin.assetId + '-v' + pin.version + '.html'
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(link.href), 30000)
    setReceipt(delivery.artifactId + ' · SHA-256 ' + delivery.digest)
  }

  return <section className="article-studio" aria-label={copy.articles}>
    <header><h1>{copy.articles}</h1>{busy && <span role="status">{copy.busy}</span>}
      {error && <strong role="alert">{error}</strong>}</header>
    <fieldset disabled={busy}>
      <legend>{copy.media}</legend>
      <input key={file ? 'picked' : 'empty'} type="file" aria-label={copy.select} accept="image/jpeg,video/mp4,audio/wav"
        onChange={e => setFile(e.target.files?.[0])} />
      {file && <button onClick={() => void run(add)}>{copy.upload} · {file.name}</button>}
      <form onSubmit={e => { e.preventDefault(); void run(() => search()) }}>
        <input aria-label={copy.search} type="search" value={query} onChange={e => setQuery(e.target.value)} />
        <select aria-label={copy.all} value={type} onChange={e => setType(e.target.value)}>
          <option value="">{copy.all}</option>{['IMAGE','VIDEO','AUDIO'].map(k => <option key={k}>{k}</option>)}
        </select>
        <button>{copy.search}</button>
      </form>
      {results?.coverage === 'MISSING_PROJECTION' && <p role="status">{copy.fallback}
        <button onClick={() => void run(async () => { await api.rebuild(); await search() })}>{copy.rebuild}</button></p>}
      {results?.matches.length === 0 && <p>{copy.none}</p>}
      <div className="article-results">{results?.matches.map(({ source: s, rank }) =>
        <button key={s.id} aria-pressed={s.id === source?.id} onClick={() => void run(() => select(s))}>
          {s.name} · v{s.version} <small>{rank || ''}</small>
          {s.labels.map((label, i) => <span key={i}>{label}</span>)}
        </button>)}</div>
      {source && <>
        <h3>{source.name} · v{source.version}</h3>
        <label>{copy.labels}<textarea value={labels} onChange={e => setLabels(e.target.value)} /></label>
        <button onClick={() => void run(async () => { await select(await api.label(source, lines(labels))); await search() })}>{copy.apply}</button>
        {source.type === 'IMAGE' && <button disabled={labels !== source.labels.join('\n')} onClick={() => {
          setImage({ artifactId: source.id, digest: source.digest, labelVersion: source.version })
          setCaption(source.labels); setDirty(true); setReceipt('')
        }}>{copy.use}</button>}
        {!!uses.length && <h3>{copy.used}</h3>}
        {uses.map(u => <p key={u.article.assetId}>{u.title} · v{u.article.version} {u.reason === 'IMAGE_LABELS_CHANGED' &&
          <strong>{copy.changed} · v{u.labelVersion} → v{u.latest}</strong>}</p>)}
      </>}
    </fieldset>
    <fieldset disabled={busy}>
      <legend>{saved ? 'v' + saved.version : copy.fresh}</legend>
      <label>{copy.title}<input maxLength={120} value={title} onChange={e => { setTitle(e.target.value); setDirty(true) }} /></label>
      {image ? <figure><Picture key={image.artifactId} tenant={tenant} project={project} image={image} alt={caption.join(' · ')} />
        <figcaption>{caption.join(' · ')} · v{image.labelVersion} · {image.digest.slice(0, 12)}</figcaption></figure> : <p>{copy.select}</p>}
      <label>{copy.body}<textarea rows={9} value={body} onChange={e => { setBody(e.target.value); setDirty(true) }} /></label>
      <button disabled={!dirty || !image || !title.trim() || !body.trim()} onClick={() => void run(save)}>{copy.save}</button>
      {saved && <button disabled={dirty} onClick={() => void run(() => download(saved))}>{copy.download} · v{saved.version}</button>}
      <output>{receipt}</output>
    </fieldset>
    <fieldset disabled={busy}>
      <legend>{copy.history}</legend>
      <button onClick={() => void run(() => open())}>＋ {copy.fresh}</button>
      {history.map(h => <button key={h.pin.contentDigest + h.pin.assetId + h.pin.version} title={h.pin.contentDigest}
        aria-pressed={saved?.assetId === h.pin.assetId && saved.version === h.pin.version}
        onClick={() => void run(() => open(h.pin))}>{copy.open} · v{h.pin.version} · {h.title}</button>)}
    </fieldset>
  </section>
}
