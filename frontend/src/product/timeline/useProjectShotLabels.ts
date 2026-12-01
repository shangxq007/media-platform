import { useLayoutEffect, useRef, useState } from 'react'
import { projectShotLabels, type ShotLabelSave } from '../../api/project-shot-labels'
import { mergeShotLabels, readShotLabels, readShotVocabulary, shotLabelsPacket, type ShotLabel, type ShotLabelsPin } from './shot-labels'
import { defaultVocabulary, sameVocabulary, type EditorialVocabulary } from './editorial-vocabulary'
import type { TimelineProjection } from './timeline-projection'

const empty: ReadonlyMap<string, ShotLabel> = new Map()
type Baseline = { scope: string; version: number; labels: ReadonlyMap<string, ShotLabel>; vocabulary: EditorialVocabulary }
type Side = 'server' | 'local'
type Resolution = ReturnType<typeof mergeShotLabels> & { scope: string; choices: ReadonlyMap<string, Side> }
type Attempt = {
  body: ShotLabelSave
  base: ReadonlyMap<string, ShotLabel>
  submitted: ReadonlyMap<string, ShotLabel>
  resolved: boolean
}

export function useProjectShotLabels(pin: ShotLabelsPin | null, scope: string, timeline: TimelineProjection | null,
  draft: ReadonlyMap<string, ShotLabel>, install: (labels: ReadonlyMap<string, ShotLabel>, vocabulary: EditorialVocabulary) => void,
  vocabulary: EditorialVocabulary = defaultVocabulary) {
  const [saved, setSaved] = useState<Baseline | null>(null)
  const [message, setMessage] = useState<{ text: string; error?: boolean } | null>(null)
  const [loading, setLoading] = useState(false)
  const [saving, setSaving] = useState(false)
  const [pending, setPending] = useState<Attempt | null>(null)
  const [vocabularyConflict, setVocabularyConflict] = useState(false)
  const [review, setReview] = useState<Resolution | null>(null)
  const reading = useRef<AbortController | null>(null)
  const writing = useRef<AbortController | null>(null)
  const baseline = saved?.scope === scope ? saved : null
  const original = baseline?.labels ?? empty
  const resolution = review?.scope === scope ? review : null
  const ready = resolution?.conflicts.every(row => resolution.choices.has(row.key)) ?? false
  const dirty = (baseline ? !sameVocabulary(baseline.vocabulary, vocabulary) : !sameVocabulary(defaultVocabulary, vocabulary)) || original.size !== draft.size || [...draft].some(([key, label]) => original.get(key) !== label)

  useLayoutEffect(() => {
    setSaved(null); setMessage(null); setLoading(false); setSaving(false); setPending(null); setReview(null); setVocabularyConflict(false)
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

  async function load(preserveDraft?: { cleared: ReadonlySet<string> }) {
    if (!pin || !timeline || reading.current || writing.current || pending) return
    const request = new AbortController()
    reading.current = request
    setLoading(true); setMessage(null)
    try {
      const data = await projectShotLabels.load(pin, request.signal)
      if (reading.current !== request || request.signal.aborted) return
      const labels = readShotLabels(data.document, pin, timeline)
      const incoming = data.version ? readShotVocabulary(data.document) : vocabulary
      if (preserveDraft && draft.size && !sameVocabulary(incoming, vocabulary)) {
        throw new Error('The saved version uses a different vocabulary.')
      }
      setSaved({ scope, version: data.version, labels, vocabulary: incoming })
      if (preserveDraft) {
        const merged = new Map(labels)
        for (const key of preserveDraft.cleared) merged.delete(key)
        for (const [key, label] of draft) merged.set(key, label)
        install(merged, incoming)
      } else {
        install(labels, incoming)
      }
      setReview(null)
      setMessage({ text: data.version ? 'Loaded saved shot labels.' : 'No shot labels saved for this revision.' })
    } catch {
      if (reading.current === request && !request.signal.aborted) {
        setMessage({ text: 'Could not load saved shot labels. Your draft was kept.', error: true })
      }
    } finally {
      if (reading.current === request) { reading.current = null; setLoading(false) }
    }
  }

  function choose(key: string, side: Side) {
    if (pending || writing.current) return
    setReview(current => current?.scope === scope && current.conflicts.some(row => row.key === key)
      ? { ...current, choices: new Map(current.choices).set(key, side) } : current)
  }

  async function save() {
    if (!pin || !timeline || vocabularyConflict || reading.current || writing.current || (!pending && (resolution ? !ready : !dirty))) return
    let attempt = pending
    if (!attempt) {
      const submitted = new Map(resolution?.labels ?? draft)
      for (const row of resolution?.conflicts ?? []) {
        const side = resolution?.choices.get(row.key)
        if (!side) return
        const value = row[side]
        if (value === null) submitted.delete(row.key)
        else submitted.set(row.key, value)
      }
      attempt = { body: { saveId: crypto.randomUUID(), expectedVersion: baseline?.version ?? 0,
        document: shotLabelsPacket(pin, timeline, submitted, vocabulary) }, base: original, submitted, resolved: !!resolution }
    }
    const request = new AbortController()
    writing.current = request
    setPending(attempt); setSaving(true); setMessage(null)
    try {
      const result = await projectShotLabels.save(attempt.body, request.signal)
      if (writing.current !== request || request.signal.aborted) return
      const labels = readShotLabels(result.saved.document, pin, timeline)
      const incoming = readShotVocabulary(result.saved.document)
      setSaved({ scope, version: result.saved.version, labels, vocabulary: incoming })
      setPending(null)
      if (result.conflict && !sameVocabulary(incoming, attempt.body.document.vocabulary)) {
        setVocabularyConflict(true)
        setMessage({ text: 'A different vocabulary was saved. Discard this draft to load the saved vocabulary.', error: true })
      } else if (result.conflict) {
        // Rebase the exact proposed choices, not the stale draft before the last resolution.
        setReview({ ...mergeShotLabels(attempt.base, attempt.submitted, labels), scope, choices: new Map() })
        setMessage({ text: 'Another editor saved newer shot labels. Your draft was kept.', error: true })
      } else {
        setReview(null)
        if (attempt.resolved) install(labels, incoming)
        setMessage({ text: 'Shot labels saved.' })
      }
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
    install(original, baseline?.vocabulary ?? defaultVocabulary)
    setVocabularyConflict(false)
    setReview(null)
    setMessage({ text: 'Shot label draft discarded.' })
  }

  return { version: baseline?.version, original, dirty, loading, saving, retry: !!pending, conflict: !!resolution || vocabularyConflict, message,
    resolution, ready, draftLocked: saving || !!pending || !!resolution || vocabularyConflict, load, save, choose, invalidateLoad, discard }
}
