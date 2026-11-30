import { useLayoutEffect, useRef, useState } from 'react'
import { projectShotLabels, type ShotLabelSave } from '../../api/project-shot-labels'
import { readShotLabels, shotLabelsPacket, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import type { TimelineProjection } from './timeline-projection'

const empty: ReadonlyMap<string, ShotLabel> = new Map()
type Baseline = { scope: string; version: number; labels: ReadonlyMap<string, ShotLabel> }

export function useProjectShotLabels(pin: ShotLabelsPin | null, scope: string, timeline: TimelineProjection | null,
  draft: ReadonlyMap<string, ShotLabel>, install: (labels: ReadonlyMap<string, ShotLabel>) => void) {
  const [saved, setSaved] = useState<Baseline | null>(null)
  const [message, setMessage] = useState<{ text: string; error?: boolean } | null>(null)
  const [loading, setLoading] = useState(false)
  const [saving, setSaving] = useState(false)
  const [pending, setPending] = useState<ShotLabelSave | null>(null)
  const [conflict, setConflict] = useState(false)
  const reading = useRef<AbortController | null>(null)
  const writing = useRef<AbortController | null>(null)
  const baseline = saved?.scope === scope ? saved : null
  const original = baseline?.labels ?? empty
  const dirty = original.size !== draft.size || [...draft].some(([key, label]) => original.get(key) !== label)

  useLayoutEffect(() => {
    setSaved(null); setMessage(null); setLoading(false); setSaving(false); setPending(null); setConflict(false)
    return () => {
      reading.current?.abort()
      writing.current?.abort()
      reading.current = null
      writing.current = null
    }
  }, [scope])

  function invalidateLoad() {
    reading.current?.abort()
    reading.current = null
    setLoading(false)
  }

  async function load() {
    if (!pin || !timeline || reading.current || writing.current || pending) return
    const request = new AbortController()
    reading.current = request
    setLoading(true); setMessage(null)
    try {
      const data = await projectShotLabels.load(pin, request.signal)
      if (reading.current !== request || request.signal.aborted) return
      const labels = readShotLabels(data.document, pin, timeline)
      setSaved({ scope, version: data.version, labels })
      install(labels)
      setConflict(false)
      setMessage({ text: data.version ? 'Loaded saved shot labels.' : 'No shot labels saved for this revision.' })
    } catch {
      if (reading.current === request && !request.signal.aborted) {
        setMessage({ text: 'Could not load saved shot labels. Your draft was kept.', error: true })
      }
    } finally {
      if (reading.current === request) { reading.current = null; setLoading(false) }
    }
  }

  async function save() {
    if (!pin || !timeline || reading.current || writing.current || conflict || (!pending && !dirty)) return
    const body = pending ?? { saveId: crypto.randomUUID(), expectedVersion: baseline?.version ?? 0,
      document: shotLabelsPacket(pin, timeline, draft) }
    const request = new AbortController()
    writing.current = request
    setPending(body); setSaving(true); setMessage(null)
    try {
      const result = await projectShotLabels.save(body, request.signal)
      if (writing.current !== request || request.signal.aborted) return
      const labels = readShotLabels(result.saved.document, pin, timeline)
      setSaved({ scope, version: result.saved.version, labels })
      setPending(null)
      setConflict(result.conflict)
      setMessage(result.conflict ? { text: 'Another editor saved newer shot labels. Your draft was kept.', error: true }
        : { text: 'Shot labels saved.' })
    } catch (error) {
      if (writing.current !== request || request.signal.aborted) return
      const status = (error as { response?: { status: number } }).response?.status
      const unknown = status === undefined || status === 429 || status >= 500
      if (!unknown) setPending(null)
      setMessage({ error: true, text: unknown ? 'Save outcome unknown. Retry sends the same shot label save.'
        : status === 403 ? 'You do not have permission to save shot labels. Your draft was kept.'
          : 'Could not save shot labels. Your draft was kept.' })
    } finally {
      if (writing.current === request) { writing.current = null; setSaving(false) }
    }
  }

  function discard() {
    if (pending || writing.current) return
    invalidateLoad()
    install(original)
    setConflict(false)
    setMessage({ text: 'Shot label draft discarded.' })
  }

  return { version: baseline?.version, dirty, loading, saving, retry: !!pending, conflict, message,
    load, save, invalidateLoad, discard }
}
