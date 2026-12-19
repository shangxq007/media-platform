import { RevisionPanel } from '../RevisionPanel'
import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { articleApi, type Entry, type ImagePin, type Pin, type Results, type Source, type Use } from '../../api/articles'
import { assetGateway } from '../../api/app/asset.gateway'
import { useTranslation } from '../../localization'
import { articleCopy } from '../../localization/articleCopy'
import { projectId } from '../timeline/types'
import './articles.css'

type StringsProps = {
  items: string[]; name: string; add: string; remove: string; limit: number; rows: number; length: number
  change: (items: string[]) => void
}

function Strings({ items, name, add, remove, limit, rows, length, change }: StringsProps) {
  return <div className="article-items">
    {items.map((item, i) => <div key={i}>
      <label>{name} {i + 1}
        <textarea rows={rows} maxLength={length} value={item} aria-invalid={!item.trim()}
          onChange={e => change(items.map((text, at) => at === i ? e.target.value : text))} />
      </label>
      <button type="button" aria-label={remove + ' ' + name + ' ' + (i + 1)}
        onClick={() => change(items.filter((_, at) => at !== i))}>{remove}</button>
    </div>)}
    <button type="button" disabled={items.length >= limit} onClick={() => change([...items, ''])}>＋ {add}</button>
  </div>
}

// Each view owns its last successful value. Late reads cannot replace a newer answer.
function useView<T>() {
  const [data, setData] = useState<T>()
  const [failed, setFailed] = useState(false)
  const generation = useRef(0)
  const read = useCallback(async (load: () => Promise<T>, reset = false) => {
    const ticket = ++generation.current
    if (reset) { setData(undefined); setFailed(false) }
    try {
      const result = await load()
      if (ticket === generation.current) { setData(result); setFailed(false) }
    } catch {
      if (ticket === generation.current) setFailed(true)
    }
  }, [])
  useEffect(() => () => { generation.current++ }, [])
  return { data, failed, read }
}

type Scope = { tenant: string; project: string }

export function Picture({ tenant, project, image, alt }: Scope & { image: ImagePin; alt: string }) {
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

export function ArticleStudio(scope: Scope) {
  return <ArticleSession key={JSON.stringify([scope.tenant, scope.project])} {...scope} />
}

type LabelHead = { version: number; loaded?: Source }

function sourceKey(source: Pick<Source, 'id' | 'digest'>) {
  return JSON.stringify([source.id, source.digest])
}

function observedSource(item: Source) {
  return { key: sourceKey(item), version: item.version, loaded: item }
}

function isBehind(item: Source, heads: ReadonlyMap<string, LabelHead>) {
  return (heads.get(sourceKey(item))?.version ?? item.version) > item.version
}

function ArticleSession({ tenant, project }: Scope) {
  const copy = articleCopy[useTranslation().locale.startsWith('zh') ? 'zh' : 'en']
  const api = useMemo(() => articleApi(tenant, project), [tenant, project])
  const { data: history = [], failed: historyFailed, read: readHistory } = useView<Entry[]>()
  const { data: results, failed: searchFailed, read: readSearch } = useView<Results>()
  const [query, setQuery] = useState('')
  const [type, setType] = useState('')
  const [source, setSource] = useState<Source>()
  const [acknowledged, setAcknowledged] = useState<number>()
  const [unresolved, setUnresolved] = useState(new Set<string>())
  // A version hint never supplies a caption. Only a complete source can advance loaded.
  const [known, setKnown] = useState(new Map<string, LabelHead>())
  const observed = useRef(known)
  const remember = useCallback((items: (LabelHead & { key: string })[]) => {
    const previous = observed.current
    let next = previous
    for (const { key, version, loaded } of items) {
      const old = next.get(key)
      const full = loaded && (!old?.loaded || loaded.version > old.loaded.version) ? loaded : old?.loaded
      if (old && old.version >= version && full === old.loaded) continue
      if (next === previous) next = new Map(previous)
      next.set(key, { version: Math.max(old?.version ?? 0, version), loaded: full })
    }
    if (next !== previous) {
      // Pending reloads must see hints received after their render, even before React commits.
      observed.current = next
      setKnown(next)
    }
  }, [])
  const loadSources = useCallback(async (text: string, filter: string) => {
    const result = await api.search(text, filter)
    remember(result.matches.map(match => observedSource(match.source)))
    return result
  }, [api, remember])
  function latest(item: Source) {
    const head = known.get(sourceKey(item))?.loaded
    return head && head.version > item.version ? head : item
  }
  const [labels, setLabels] = useState<string[]>([])
  const { data: uses = [], failed: usesFailed, read: readUses } = useView<Use[]>()
  const [id, setId] = useState<string>(() => crypto.randomUUID())
  const [saved, setSaved] = useState<Pin>()
  const [dirty, setDirty] = useState(false)
  const [title, setTitle] = useState('')
  const [body, setBody] = useState([''])
  const [image, setImage] = useState<ImagePin>()
  const [caption, setCaption] = useState<string[]>([])
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [receipt, setReceipt] = useState('')
  const [uncertain, setUncertain] = useState(false)
  const pending = useRef<{ key: string; prior: number; draft: { title: string; paragraphs: string[]; image: ImagePin } } | undefined>(undefined)
  const exports = useRef(new Map<string, string>())
  const labelsChanged = source && JSON.stringify(labels) !== JSON.stringify(source.labels)
  const currentVersion = source && (known.get(sourceKey(source))?.version ?? source.version)
  const newer = source && isBehind(source, known)
  const needsRefresh = source && (newer || unresolved.has(sourceKey(source)))
  const upload = useRef({ file: null as File | null, key: '' })
  const [file, setFile] = useState<File>()

  useEffect(() => {
    void readHistory(api.history)
    void readSearch(() => loadSources('', ''))
  }, [api, loadSources, readHistory, readSearch])

  useEffect(() => {
    if (!dirty && !labelsChanged) return
    function protect(event: BeforeUnloadEvent) { event.preventDefault(); event.returnValue = true }
    window.addEventListener('beforeunload', protect)
    return () => window.removeEventListener('beforeunload', protect)
  }, [dirty, labelsChanged])

  async function run(action: () => Promise<void>) {
    if (busy) return
    setBusy(true); setError('')
    try { await action() }
    catch (err) {
      setError((err as { response?: { status: number } })?.response?.status === 409 ? copy.conflict : copy.failure)
    } finally { setBusy(false) }
  }

  function search(text = query, filter = type) {
    return readSearch(() => loadSources(text, filter))
  }

  function refreshUses(item: Source, reset = false) {
    return readUses(async () => {
      const links = await api.uses(item)
      if (links.length) {
        const version = links.reduce((max, link) => Math.max(max, link.latest), item.version)
        remember([{ key: sourceKey(item), version }])
      }
      return links
    }, reset)
  }

  function select(item: Source, confirmed = false) {
    if (!confirmed && labelsChanged && !window.confirm(copy.discard)) return
    setAcknowledged(undefined)
    setSource(item); setLabels(item.labels)
    void refreshUses(item, item.id !== source?.id || item.digest !== source?.digest)
  }

  function resolve(item: Source) {
    setUnresolved(previous => {
      const next = new Set(previous)
      next.delete(sourceKey(item))
      return next
    })
    select(latest(item), true)
    void search()
  }

  async function saveLabels() {
    if (!source) return
    const expected = source.version + 1
    try {
      const current = await api.label(source, labels)
      if (sourceKey(current) !== sourceKey(source) || !Number.isInteger(current.version) || current.version < expected ||
        (current.version === expected && JSON.stringify(current.labels) !== JSON.stringify(labels))) throw Error()
      remember([observedSource(current)])
      resolve(current)
      setAcknowledged(expected)
    } catch (err) {
      setAcknowledged(undefined)
      setUnresolved(previous => new Set(previous).add(sourceKey(source)))
      throw err
    }
  }

  async function refreshLabels() {
    if (!source) return
    const result = await loadSources('', '')
    const current = result.matches.find(m => sourceKey(m.source) === sourceKey(source))?.source
    if (!current || current.version < source.version || isBehind(current, observed.current)) throw Error()
    if (labelsChanged && !window.confirm(copy.discard)) return
    resolve(current)
  }

  async function add() {
    if (!file) return
    if (upload.current.file !== file) upload.current = { file, key: crypto.randomUUID() }
    const result = await assetGateway.uploadSource(tenant, projectId(project), file, upload.current.key, () => {})
    if (!result.ok) { setError(result.message); return }
    setQuery(''); setType(''); setFile(undefined)
    await search('', '')
  }

  const followed = useRef(false)
  useEffect(() => {
    if (followed.current || !history.length || busy || dirty) return
    followed.current = true
    const args = new URLSearchParams(location.hash.slice(1))
    const item = history.find(({ pin }) => pin.assetId === args.get('article') && pin.version === Number(args.get('version')))
    if (item) void run(() => open(item.pin))
  }, [history, busy, dirty])

  async function open(pin?: Pin) {
    if (dirty && !window.confirm(copy.discard)) return
    const version = pin && await api.open(pin)
    if (version) {
      const { artifactId, digest, labelVersion } = version.document.image
      remember([{ key: sourceKey({ id: artifactId, digest }), version: Math.max(labelVersion, version.currentLabelVersion) }])
    }
    pending.current = undefined; setUncertain(false)
    setId(pin?.assetId ?? crypto.randomUUID()); setSaved(pin)
    setTitle(version?.document.title ?? ''); setBody(version?.document.paragraphs ?? [''])
    setImage(version?.document.image); setCaption(version?.labels ?? [])
    setReceipt(''); setDirty(false)
    if (version && version.currentLabelVersion > version.document.image.labelVersion) setReceipt(copy.updated)
  }

  async function save() {
    if (!image) return
    const command = pending.current ?? {
      key: crypto.randomUUID(), prior: saved?.version ?? 0, draft: { title, paragraphs: body, image },
    }
    pending.current = command
    try {
      const response = await api.save(command.key, id, command.prior, command.draft)
      if (response.revision.assetId !== id || response.revision.version !== command.prior + 1) throw Error()
      pending.current = undefined
      setSaved(response.revision); setDirty(false); setUncertain(false)
      setReceipt(copy.confirmed + ' v' + response.revision.version)
    } catch (err) {
      const status = (err as { response?: { status?: number } })?.response?.status
      if (status && status >= 400 && status < 500) {
        pending.current = undefined; setUncertain(false)
        throw err
      }
      setUncertain(true)
      return
    }
    void readHistory(api.history)
    if (source) void refreshUses(source)
  }

  async function download(pin: Pin) {
    const intent = JSON.stringify(pin)
    const key = exports.current.get(intent) ?? crypto.randomUUID()
    exports.current.set(intent, key)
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
      {searchFailed && <p role="alert">{copy.failedSearch}
        <button onClick={() => void search()}>{copy.retrySearch}</button></p>}
      {!searchFailed && results?.coverage === 'MISSING_PROJECTION' && <p role="status">{copy.fallback}
        <button onClick={() => void run(async () => { await api.rebuild(); await search() })}>{copy.rebuild}</button></p>}
      {!searchFailed && results?.matches.length === 0 && <p>{copy.none}</p>}
      <div className="article-results">{results?.matches.map(({ source: match, rank }) => {
        const s = latest(match)
        return <button key={sourceKey(s)} aria-pressed={!!source && sourceKey(s) === sourceKey(source)} onClick={() => select(s)}>
          {s.name} · v{s.version} <small>{rank || ''}</small>
          {s.labels.map((label, i) => <span key={i}>{label}</span>)}
        </button>
      })}</div>
      {source && <>
        <h3>{source.name} · v{source.version}</h3>
        <Strings items={labels} change={setLabels} name={copy.labels} rows={2} length={120}
          remove={copy.remove} add={copy.addLabel} limit={100} />
        <button disabled={labels.some(label => !label.trim())} onClick={() => void run(saveLabels)}>{copy.apply}</button>
        {(acknowledged || newer) && <p role="status">
          {acknowledged && <>{copy.labelSaved} v{acknowledged} · </>}{copy.current} v{currentVersion}
        </p>}
        {needsRefresh && <p role="alert">{newer ? copy.reviewLabels + ' v' + currentVersion : copy.checkLabels}
          <button onClick={() => void run(refreshLabels)}>{copy.refreshLabels}</button></p>}
        {usesFailed && <p role="alert">{copy.failedUses}
          <button onClick={() => void refreshUses(source)}>{copy.retryUses}</button></p>}
        {source.type === 'IMAGE' && <button disabled={labelsChanged || uncertain || needsRefresh} onClick={() => {
          if (isBehind(source, observed.current)) return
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
      <label>{copy.title}<input disabled={uncertain} maxLength={120} value={title} onChange={e => { setTitle(e.target.value); setDirty(true) }} /></label>
      {image ? <figure><Picture key={image.artifactId} tenant={tenant} project={project} image={image} alt={caption.join(' · ')} />
        <figcaption>{caption.join(' · ')} · v{image.labelVersion} · {image.digest.slice(0, 12)}</figcaption></figure> : <p>{copy.select}</p>}
      {uncertain && <p role="alert">{copy.unknown}</p>}
      <fieldset className="article-body" disabled={uncertain}>
        <legend>{copy.body}</legend>
        <Strings items={body} change={items => { setBody(items); setDirty(true) }} name={copy.paragraph}
          remove={copy.remove} add={copy.addParagraph} limit={100} rows={4} length={4000} />
      </fieldset>
      <button disabled={!dirty || !image || !title.trim() || !body.length || body.some(p => !p.trim())}
        onClick={() => void run(save)}>{uncertain ? copy.reconcile : copy.save}</button>
      {saved && <button disabled={dirty} onClick={() => void run(() => download(saved))}>{copy.download} · v{saved.version}</button>}
      <output>{receipt}</output>
    </fieldset>
    <fieldset disabled={busy}>
      <legend>{copy.history}</legend>
      {saved && <RevisionPanel tenant={tenant} project={project} disabled={dirty||uncertain} target={{domain:"ARTICLE",id:saved.assetId}} onSave={()=>void readHistory(api.history)}/>}
      {historyFailed && <p role="alert">{copy.failedHistory}
        <button onClick={() => void readHistory(api.history)}>{copy.retryHistory}</button></p>}
      <button onClick={() => void run(() => open())}>＋ {copy.fresh}</button>
      {history.map(h => <button key={h.pin.contentDigest + h.pin.assetId + h.pin.version} title={h.pin.contentDigest}
        aria-pressed={saved?.assetId === h.pin.assetId && saved.version === h.pin.version}
        onClick={() => void run(() => open(h.pin))}>{copy.open} · v{h.pin.version} · {h.title}</button>)}
    </fieldset>
  </section>
}
