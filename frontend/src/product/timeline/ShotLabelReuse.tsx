import { useLayoutEffect, useRef, useState } from 'react'
import { FormalRenderAPI } from '../../api/formal-render'
import { projectShotLabels, type ShotLabelSource } from '../../api/project-shot-labels'
import { Button } from '../../components/design-system'
import { planShotLabelReuse, reuseReasons, selectShotLabelReuse, type ReuseRow } from './shot-label-reuse'
import { readShotLabels, readShotVocabulary, shotLabelKey, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import { defaultVocabulary, sameVocabulary, type EditorialVocabulary } from './editorial-vocabulary'
import { verifySavedSnapshotContent } from './snapshot-integrity'
import { projectSnapshotJson, type ProjectedClip, type TimelineProjection } from './timeline-projection'
import { formatRational } from './trim'

const sourceKey = (row: ShotLabelSource) => JSON.stringify([row.revisionId, row.version])
const describe = (clip: ProjectedClip) =>
  clip.trackId + ' · ' + clip.clipId + ' · at ' + formatRational(clip.start) + ' s'
const sourceRange = (clip: ProjectedClip) =>
  formatRational(clip.sourceStart) + ' → ' + formatRational(clip.sourceEnd) + ' s'

export function ShotLabelReuse({ pin, timeline, labels, saved, version, vocabulary = defaultVocabulary, disabled, loadingBase, onLoadBase, onStage }: {
  pin: ShotLabelsPin; timeline: TimelineProjection
  vocabulary?: EditorialVocabulary
  labels: ReadonlyMap<string, ShotLabel>; saved: ReadonlyMap<string, ShotLabel>; version?: number
  disabled: boolean; loadingBase: boolean; onLoadBase: () => void
  onStage: (labels: ReadonlyMap<string, ShotLabel>) => void
}) {
  const [expanded, setExpanded] = useState(false)
  const [catalog, setCatalog] = useState<ShotLabelSource[]>([])
  const [more, setMore] = useState(false)
  const [selected, setSelected] = useState('')
  const [rows, setRows] = useState<ReuseRow[] | null>(null)
  const [choices, setChoices] = useState<ReadonlyMap<string, string>>(new Map())
  const [readingCatalog, setReadingCatalog] = useState(false)
  const [previewing, setPreviewing] = useState(false)
  const [message, setMessage] = useState('')
  const catalogRequest = useRef<AbortController | null>(null)
  const previewRequest = useRef<AbortController | null>(null)
  const reviewed = rows && choices.size ? selectShotLabelReuse(rows, choices, saved, labels) : null

  function clearPreview() {
    previewRequest.current?.abort()
    previewRequest.current = null
    setPreviewing(false)
    setRows(null)
    setChoices(new Map())
  }
  useLayoutEffect(() => {
    return () => { catalogRequest.current?.abort(); previewRequest.current?.abort() }
  }, [])
  // The owner keys this panel by destination pin. Also invalidate if a reloaded projection
  // or a new draft arrives under that same pin before the source request completes.
  useLayoutEffect(() => {
    clearPreview()
    setMessage('')
  }, [timeline, labels, saved, disabled])

  async function loadCatalog(before?: ShotLabelSource) {
    catalogRequest.current?.abort()
    const request = new AbortController()
    catalogRequest.current = request
    setReadingCatalog(true)
    setMessage('')
    try {
      const sources = await projectShotLabels.sources(pin, request.signal, before)
      if (request.signal.aborted) return
      setCatalog(old => before ? [...old, ...sources] : sources)
      setMore(sources.length === 50)
    } catch {
      if (!request.signal.aborted) setMessage('Could not read saved label versions.')
    } finally {
      if (!request.signal.aborted) setReadingCatalog(false)
    }
  }

  async function preview() {
    const source = catalog.find(entry => sourceKey(entry) === selected)
    if (!source || source.revisionId === pin.baseRevisionId || disabled || version === undefined || loadingBase) return
    clearPreview()
    setMessage('')
    const request = new AbortController()
    previewRequest.current = request
    setPreviewing(true)
    const sourcePin = { ...pin, baseRevisionId: source.revisionId, baseContentHash: source.contentHash }
    try {
      const [snapshot, data] = await Promise.all([
        FormalRenderAPI.snapshot(pin.projectId, source.revisionId, request.signal),
        projectShotLabels.load(sourcePin, request.signal, source.version),
      ])
      const verified = await verifySavedSnapshotContent(snapshot.canonicalTimelineJson, sourcePin.baseContentHash)
      if (request.signal.aborted) return
      if (!verified || data.version !== source.version) throw new Error('The selected saved source did not verify.')
      if (!sameVocabulary(vocabulary, readShotVocabulary(data.document))) throw new Error('The source uses a different vocabulary version.')
      const sourceTimeline = projectSnapshotJson(snapshot.canonicalTimelineJson)
      setRows(planShotLabelReuse(sourceTimeline, timeline, readShotLabels(data.document, sourcePin, sourceTimeline)))
    } catch (error) {
      if (!request.signal.aborted) setMessage(error instanceof Error
        ? 'Could not preview label reuse. ' + error.message : 'Could not preview label reuse.')
    } finally {
      if (!request.signal.aborted) setPreviewing(false)
    }
  }

  function close() {
    catalogRequest.current?.abort()
    setReadingCatalog(false)
    setExpanded(false)
    setCatalog([])
    setSelected('')
    setMessage('')
    clearPreview()
  }

  return <section aria-label="Reuse shot labels">
    {!expanded ? <Button type="button" disabled={disabled || loadingBase} onClick={() => {
      setExpanded(true)
      if (version === undefined) onLoadBase()
      void loadCatalog()
    }}>Reuse saved shot labels</Button> : <>
      <p>Destination · {pin.baseRevisionId}. Reuse adds labels to this draft only. Save shot labels to store your choices.</p>
      {version === undefined && !loadingBase && <Button type="button" disabled={disabled}
        onClick={onLoadBase}>Load destination labels and keep draft</Button>}
      <label>Saved source revision and label version <select value={selected} disabled={disabled || readingCatalog}
        onChange={e => { clearPreview(); setMessage(''); setSelected(e.target.value) }}>
        <option value="">Choose a saved version</option>
        {catalog.map(row => <option key={sourceKey(row)} value={sourceKey(row)}>
          r{row.revisionNumber} · {row.revisionId} · label version {row.version}
        </option>)}
      </select></label>
      {readingCatalog && <p role="status">Loading earlier saved label versions…</p>}
      {!readingCatalog && !catalog.length && !message && <p>No saved label versions found on earlier revisions.</p>}
      {more && <Button type="button" disabled={disabled || readingCatalog} onClick={() => void loadCatalog(catalog[catalog.length - 1])}>Show older label versions</Button>}
      <Button type="button" disabled={disabled || loadingBase || version === undefined || !selected || previewing}
        onClick={() => void preview()}>Preview label reuse</Button>
      <Button type="button" onClick={close}>Cancel label reuse</Button>
      {previewing && <p role="status">Checking the saved source against this revision…</p>}
      {message && <p role="alert">{message}</p>}
      {rows && <section aria-label="Shot label reuse preview">
        {!rows.length && <p>The selected version has no saved labels to reuse.</p>}
        <ol>{rows.map(row => <li key={row.key} className="ff-nle-cut-detail">
          <p>{describe(row.source)} · {row.label} · source {sourceRange(row.source)}</p>
          <p>{reuseReasons[row.reason]}</p>
          <label>Destination for {row.source.trackId} · {row.source.clipId} <select
            value={choices.get(row.key) ?? ''} disabled={disabled || !row.destinations.length} onChange={event => {
              const value = event.target.value
              setChoices(previous => {
                const next = new Map(previous)
                if (value) next.set(row.key, value)
                else next.delete(row.key)
                return next
              })
            }}>
            <option value="">Skip this shot</option>
            {row.destinations.map(clip => {
              const key = shotLabelKey(clip.trackId, clip.clipId)
              const protectedBy = labels.has(key) ? ' · Keep destination label ' + labels.get(key)
                : saved.has(key) ? ' · Keep draft clear' : ''
              return <option key={key} value={key} disabled={!!protectedBy}>
                {describe(clip)} · source {sourceRange(clip)}{protectedBy}
              </option>
            })}
          </select></label>
        </li>)}</ol>
        {!!choices.size && !reviewed && <p role="alert">Choose at most one label per destination and keep existing destination labels.</p>}
        <Button type="button" disabled={disabled || !reviewed} onClick={() => {
          if (!reviewed) return
          onStage(reviewed)
          close()
        }}>Add selected labels to draft</Button>
      </section>}
    </>}
  </section>
}
